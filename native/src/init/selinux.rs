use crate::consts::{PREINITMIRR, SELINUXMOCK};
use crate::ffi::{MagiskInit, preload_lib, split_plat_cil};
use base::const_format::concatcp;
use base::nix::fcntl::OFlag;
use base::{
    BytesExt, LibcReturn, LoggedResult, MappedFile, ResultExt, Utf8CStr, cstr, debug, error, info,
    libc, raw_cstr,
};
use magiskpolicy::ffi::SePolicy;
use std::io::{Read, Write};
use std::ptr;
use std::thread::sleep;
use std::time::Duration;

const MOCK_VERSION: &Utf8CStr = cstr!(concatcp!(SELINUXMOCK, "/version"));
const MOCK_LOAD: &Utf8CStr = cstr!(concatcp!(SELINUXMOCK, "/load"));
const MOCK_ENFORCE: &Utf8CStr = cstr!(concatcp!(SELINUXMOCK, "/enforce"));

const SELINUX_MNT: &str = "/sys/fs/selinux";
const SELINUX_ENFORCE: &Utf8CStr = cstr!(concatcp!(SELINUX_MNT, "/enforce"));
const SELINUX_LOAD: &Utf8CStr = cstr!(concatcp!(SELINUX_MNT, "/load"));

enum SePatchStrategy {
    // 2SI, Android 10+
    // On 2SI devices, the 2nd stage init is always a dynamic executable.
    // This meant that instead of going through convoluted hacks, we can just
    // LD_PRELOAD and replace security_load_policy with our own implementation.
    LdPreload,
    // Treble enabled, Android 8.0+
    // selinuxfs is mounted in init.cpp. Errors when mounting selinuxfs is ignored,
    // which means that we can directly mount selinuxfs ourselves and hijack nodes in it.
    SelinuxFs,
    // Dynamic patching, Android 7.0 - 7.1
    // selinuxfs is mounted in libselinux's selinux_android_load_policy(). Errors when
    // mounting selinuxfs is fatal, which means we need to block init's control flow after
    // it mounted selinuxfs for us, then we can hijack nodes in it.
    Legacy,
}

// Note for non-LD_PRELOAD strategy:
//
// We need to make sure the actual init process is blocked until sepolicy is loaded,
// or else restorecon will fail and re-exec won't change context, causing boot failure.
// We (ab)use the fact that init reads the enforce node, and because it has been replaced
// with our FIFO file, init will block until we write something into the pipe, effectively
// hijacking its control flow until the patched sepolicy is loaded.

fn mock_fifo(target: &Utf8CStr, mock: &Utf8CStr) -> LoggedResult<()> {
    debug!("Hijack [{}]", target);
    mock.mkfifo(0o666)?;
    mock.bind_mount_to(target, false).log()
}

fn mock_file(target: &Utf8CStr, mock: &Utf8CStr) -> LoggedResult<()> {
    debug!("Hijack [{}]", target);
    drop(mock.create(OFlag::O_RDONLY, 0o666)?);
    mock.bind_mount_to(target, false).log()
}

impl MagiskInit {
    pub(crate) fn handle_sepolicy(&mut self) {
        self.handle_sepolicy_impl().ok();
    }

    fn cleanup_and_load(&self, rules: &str) {
        // Cleanup the hijacks
        cstr!("/init").unmount().ok();
        SELINUX_LOAD.unmount().log_ok();
        SELINUX_ENFORCE.unmount().ok();

        let mut sepol = SePolicy::from_file(MOCK_LOAD);
        // PATCHSELINUX switch: when disabled, skip Magisk's own sepolicy rules
        // (custom sepolicy.rule from modules is still honored below).
        if self.patch_selinux {
            info!("Injecting Magisk sepolicy rules");
            sepol.magisk_rules();
        } else {
            info!("PATCHSELINUX=false: skipping Magisk sepolicy rules");
        }

        // SELINUX_MODE: 1 = permissive (宽容) makes every domain permissive in
        // the patched policy; 0 = enforcing (强制) keeps stock enforcement.
        if self.selinux_mode == 1 {
            info!("SELINUX_MODE=permissive: marking all domains permissive");
            sepol.permissive(vec![]);
        } else {
            info!("SELINUX_MODE=enforcing: keeping strict enforcement");
        }

        sepol.load_rules(rules);
        sepol.to_file(SELINUX_LOAD);

        // For some reason, restorecon on /init won't work in some cases
        cstr!("/init")
            .follow_link()
            .set_secontext(cstr!("u:object_r:init_exec:s0"))
            .ok();

        // restore mounted files' context after sepolicy loaded
        self.restore_overlay_contexts();
    }

    fn handle_sepolicy_impl(&mut self) -> LoggedResult<()> {
        cstr!(SELINUXMOCK).mkdir(0o711)?;

        let mut rules = String::new();
        let mut policy_ver = cstr!("/selinux_version");
        let rule_file = cstr!(concatcp!("/data/", PREINITMIRR, "/sepolicy.rule"));
        if rule_file.exists() {
            debug!("Loading custom sepolicy patch: [{}]", rule_file);
            rule_file
                .open(OFlag::O_RDONLY)?
                .read_to_string(&mut rules)?;
        }

        // Step 0: determine strategy

        let strat: SePatchStrategy;

        if cstr!("/system/bin/init").exists() {
            strat = SePatchStrategy::LdPreload;
        } else {
            let init = MappedFile::open(cstr!("/init"))?;
            if init.contains(split_plat_cil().as_str().as_bytes()) {
                // Supports split policy
                strat = SePatchStrategy::SelinuxFs;
            } else if init.contains(policy_ver.as_bytes()) {
                // Does not support split policy, hijack /selinux_version
                strat = SePatchStrategy::Legacy;
            } else if init.contains(cstr!("/sepolicy_version").as_bytes()) {
                // Samsung custom path
                policy_ver = cstr!("/sepolicy_version");
                strat = SePatchStrategy::Legacy;
            } else {
                error!("Unknown sepolicy setup, abort...");
                return Ok(());
            }
        }

        // Step 1: setup for intercepting init boot control flow

        match strat {
            // v28.1 implementation (restored): 2SI devices set LD_PRELOAD with the
            // v28.1 preload.c (which calls the real security_load_policy and blocks
            // on the enforce node) AND hijack the selinuxfs load/enforce nodes.
            //
            // v29+ removed the selinuxfs hijack for 2SI and relied only on LD_PRELOAD
            // intercepting the symbol to dump the policy into /dev/sepolicy. On
            // Huawei / Kirin devices security_load_policy is statically compiled into
            // init, so LD_PRELOAD cannot hook it and sepolicy was never patched
            // (upstream issue #9950: root denied, app reports not installed). With
            // the selinuxfs node hijack restored, the policy is captured from the
            // bind-mounted "load" node no matter who calls the real function, so
            // root and manager detection work again on those devices.
            SePatchStrategy::LdPreload | SePatchStrategy::SelinuxFs => {
                let ld_preload = matches!(strat, SePatchStrategy::LdPreload);
                if ld_preload {
                    info!("SePatchStrategy: LD_PRELOAD (v28.1 selinuxfs hijack)");
                    cstr!("init-ld").copy_to(preload_lib())?;
                    unsafe {
                        libc::setenv(raw_cstr!("LD_PRELOAD"), preload_lib().as_ptr(), 1);
                    }
                } else {
                    info!("SePatchStrategy: SELINUXFS");
                }

                if !SELINUX_ENFORCE.exists() {
                    // selinuxfs was not already mounted, mount it ourselves

                    // Remount procfs with proper options
                    cstr!("/proc").remount_with_data(cstr!("hidepid=2,gid=3009"))?;

                    // Preserve sysfs and procfs
                    self.mount_list.retain(|s| s != "/proc" && s != "/sys");

                    // Mount selinuxfs
                    unsafe {
                        libc::mount(
                            raw_cstr!("selinuxfs"),
                            raw_cstr!(SELINUX_MNT),
                            raw_cstr!("selinuxfs"),
                            0,
                            ptr::null(),
                        )
                        .check_err()?;
                    }
                }

                mock_file(SELINUX_LOAD, MOCK_LOAD)?;
                mock_fifo(SELINUX_ENFORCE, MOCK_ENFORCE)?;
            }
            SePatchStrategy::Legacy => {
                info!("SePatchStrategy: LEGACY");

                if !policy_ver.exists() {
                    // The file does not exist, create one
                    drop(policy_ver.create(OFlag::O_RDONLY, 0o666)?);
                }

                // The only purpose of this is to block init's control flow after it mounts
                // selinuxfs and before it calls security_load_policy().
                // selinux_android_load_policy() -> set_policy_index() -> open(policy_ver)
                mock_fifo(policy_ver, MOCK_VERSION)?;
            }
        }

        // Create a new process waiting for init operations
        let pid = unsafe { libc::fork() };
        if pid != 0 {
            return Ok(());
        }

        // Step 2: wait for selinuxfs to be mounted (only for LEGACY)

        if matches!(strat, SePatchStrategy::Legacy) {
            let wait = Duration::from_millis(100);
            // Busy wait until selinuxfs is mounted
            while !SELINUX_ENFORCE.exists() {
                // Retry every 100ms
                sleep(wait);
            }

            mock_file(SELINUX_LOAD, MOCK_LOAD)?;
            mock_fifo(SELINUX_ENFORCE, MOCK_ENFORCE)?;

            // This will unblock init at selinux_android_load_policy() -> set_policy_index().
            drop(MOCK_VERSION.open(OFlag::O_WRONLY)?);

            policy_ver.unmount()?;

            // libselinux does not read /selinux_version after open; instead it mmap the file,
            // which can never succeed on FIFO files. This is fine as set_policy_index() will just
            // fallback to the default index 0.
        }

        // Step 3: obtain sepolicy, patch, and load the patched sepolicy

        // v28.1 strategy: for LdPreload the real security_load_policy writes the
        // policy into the selinuxfs "load" node (which we bind-mounted to MOCK_LOAD)
        // and then blocks reading the "enforce" node (bind-mounted to MOCK_ENFORCE).
        // For SelinuxFs / Legacy, init is blocked reading the hijacked enforce node
        // directly. Either way the policy ends up in MOCK_LOAD and init is waiting
        // on MOCK_ENFORCE, so the exact same patch-and-unblock flow applies.
        {
            // This open will block until init (or the LD_PRELOAD wrapper) reads
            // the hijacked enforce node.
            let mut mock_enforce = MOCK_ENFORCE.open(OFlag::O_WRONLY)?;

            self.cleanup_and_load(&rules);

            // security_getenforce was called, read from real and redirect to mock
            let mut data = vec![];
            SELINUX_ENFORCE
                .open(OFlag::O_RDONLY)?
                .read_to_end(&mut data)?;
            mock_enforce.write_all(&data)?;
        }

        // At this point, the init process will be unblocked
        // and continue on with restorecon + re-exec.

        // Terminate process
        std::process::exit(0);
    }
}
