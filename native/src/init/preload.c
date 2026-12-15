#include <stdlib.h>
#include <fcntl.h>
#include <unistd.h>
#include <dlfcn.h>

__attribute__((constructor))
static void preload_init() {
    // Make sure our next exec won't get bugged
    unsetenv("LD_PRELOAD");
    unlink("/dev/preload.so");
}

int security_load_policy(void *data, size_t len) {
    // v28.1 implementation (reverted from v29+):
    // Call through to the real security_load_policy via dlsym(RTLD_NEXT).
    //
    // v29+ changed this to dump the policy to /dev/sepolicy and wait on
    // /dev/ack, which requires LD_PRELOAD to actually intercept the symbol.
    // On Huawei / Kirin devices security_load_policy is statically compiled
    // into init, so LD_PRELOAD cannot hook it and sepolicy is never patched
    // (upstream issue #9950: root denied, app reports not installed).
    //
    // Restoring v28.1 behavior means the real function writes the policy into
    // the selinuxfs "load" node, which magiskinit bind-mounts to a file; the
    // following read of the "enforce" node (bind-mounted to a FIFO) blocks
    // init until magiskinit has patched and loaded the policy. This works
    // regardless of whether the LD_PRELOAD hook actually took effect.
    int (*load_policy)(void *, size_t) = dlsym(RTLD_NEXT, "security_load_policy");
    // Skip checking errors, because if we cannot find the symbol, there
    // isn't much we can do other than crashing anyways.
    int result = load_policy(data, len);

    // Wait for ack
    int fd = open("/sys/fs/selinux/enforce", O_RDONLY);
    char c;
    read(fd, &c, 1);
    close(fd);

    return result;
}
