package io.github.seyud.weave.ui.install

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Observer
import io.github.seyud.weave.core.Info
import io.github.seyud.weave.core.R as CoreR
import io.github.seyud.weave.core.tasks.MagiskInstaller
import io.github.seyud.weave.dialog.FlashPartitionDialog
import io.github.seyud.weave.ui.component.MarkdownText
import io.github.seyud.weave.ui.component.MiuixTextInputDialog
import io.github.seyud.weave.ui.flash.FlashViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 安装方法枚举
 * 定义不同的安装方式
 */
enum class InstallMethod {
    PATCH,
    DIRECT,
    INACTIVE_SLOT,
    DOWNLOAD
}

// 统一的展开/收起过渡动画：淡入淡出 + 高度渐变，避免子选项出现/消失时一卡一卡。
private val optionsEnter = fadeIn(tween(260, easing = FastOutSlowInEasing)) +
        expandVertically(tween(260, easing = FastOutSlowInEasing))
private val optionsExit = fadeOut(tween(200, easing = FastOutSlowInEasing)) +
        shrinkVertically(tween(200, easing = FastOutSlowInEasing))

/**
 * 安装页面屏幕
 * 显示安装选项和方法选择
 */
@Composable
fun InstallScreen(
    viewModel: InstallViewModel,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {},
    onNavigateToFlash: (String, Uri?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failureText = stringResource(CoreR.string.failure)

    // 选项卡片已移除：开机必需的 vbmeta / sepolicy 修补已固化在刷入层，
    // 进入安装页直接展示「方式」卡片，选好镜像即可开始安装。
    val step = viewModel.step

    val isRooted = viewModel.isRooted
    val noSecondSlot = viewModel.noSecondSlot

    val notes = viewModel.notes
    val hasNotes = notes.isNotEmpty()

    var selectedMethod by remember(viewModel.method) {
        mutableStateOf(
            when (viewModel.method) {
                InstallViewModel.METHOD_PATCH -> InstallMethod.PATCH
                InstallViewModel.METHOD_DIRECT -> InstallMethod.DIRECT
                InstallViewModel.METHOD_INACTIVE_SLOT -> InstallMethod.INACTIVE_SLOT
                InstallViewModel.METHOD_DOWNLOAD -> InstallMethod.DOWNLOAD
                else -> null
            }
        )
    }

    var showDownloadDialog by rememberSaveable { mutableStateOf(false) }

    // 直接安装/安装到未使用槽位的「请刷入分区」弹窗状态。
    // 用兜底候选初始化：弹窗一打开就永远有可选项（ramdisk 优先），"安装"按钮立即可用，
    // 彻底消除"弹窗空列表 / 卡一下才显示 / 要点一下或返回一下才能装"的体验。
    var showPartitionDialog by rememberSaveable { mutableStateOf(false) }
    var flashPartitions by remember {
        mutableStateOf<List<String>>(MagiskInstaller.fallbackFlashPartitions)
    }

    // 进入安装页即异步预加载真实分区列表覆盖兜底值。shell 探测已是零 fork 微秒级
    // 且带进程内缓存；缓存预热后这里纯命中、零等待，弹窗列表始终即时可用。
    LaunchedEffect(Unit) {
        flashPartitions = withContext(Dispatchers.IO) {
            runCatching { MagiskInstaller.listFlashPartitions() }
                .getOrDefault(MagiskInstaller.fallbackFlashPartitions)
        }
    }

    // 标记下载对话框是否由"选择安装方式"触发（而非编辑已有 URL），
    // 用于在未确认关闭时回退方式选择（移植自上游 a5bca883）
    var selectingDownloadMethod by rememberSaveable { mutableStateOf(false) }
    var downloadInput by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(viewModel.downloadUrl))
    }

    val openDownloadDialog = {
        downloadInput = TextFieldValue(viewModel.downloadUrl)
        showDownloadDialog = true
    }

    // 观察 viewModel.data (uri) 的变化
    var dataUri by remember { mutableStateOf(viewModel.data.value) }
    var deferredPatch by remember { mutableStateOf(viewModel.pendingPatch.value) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel) {
        val uriObserver = Observer<Uri?> { dataUri = it }
        val patchObserver = Observer<Pair<Uri, String>?> { deferredPatch = it }
        viewModel.data.observe(lifecycleOwner, uriObserver)
        viewModel.pendingPatch.observe(lifecycleOwner, patchObserver)
        onDispose {
            viewModel.data.removeObserver(uriObserver)
            viewModel.pendingPatch.removeObserver(patchObserver)
        }
    }

    // 文件选择器 - 选择后立即记录 URI，延迟复制到点击"开始"时
    val patchFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) {
            // 上游 a5bca883：选择器被取消且尚未持有有效文件时，重置安装方式
            if (dataUri == null && deferredPatch == null) {
                viewModel.resetMethod()
            }
        } else {
            val fileName = context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(
                        cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                    )
                } else null
            } ?: "boot.img"
            viewModel.setDeferredPatch(uri, fileName)
        }
    }

    val trimmed = downloadInput.text.trim()
    val isValid = isValidDownloadUrl(trimmed)
    MiuixTextInputDialog(
        show = showDownloadDialog,
        title = stringResource(CoreR.string.download_dialog_title),
        value = downloadInput,
        onValueChange = { downloadInput = it },
        label = stringResource(CoreR.string.download_dialog_msg),
        helperText = if (downloadInput.text.isNotBlank() && !isValid) {
            stringResource(CoreR.string.module_repo_source_invalid)
        } else null,
        confirmText = stringResource(android.R.string.ok),
        dismissText = stringResource(android.R.string.cancel),
        onDismissRequest = {
            showDownloadDialog = false
            // 上游 a5bca883：对话框未经确认关闭时，回退方式选择
            if (selectingDownloadMethod) {
                selectingDownloadMethod = false
                viewModel.resetMethod()
            }
        },
        onConfirm = {
            if (isValid) {
                viewModel.downloadUrl = trimmed
                showDownloadDialog = false
                selectingDownloadMethod = false
            }
        },
        confirmEnabled = isValid,
        useOverlay = true,
    )

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = stringResource(CoreR.string.install),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Back,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onBackground
                        )
                    }
                }
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
        content = { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                // 「选项」卡片已移除：修补项在刷入层恒定开启，无需用户设置。
                // 直接进入「方式」卡片，选择镜像即可安装。
                MethodCard(
                    step = step,
                    selectedMethod = selectedMethod,
                    isRooted = isRooted,
                    noSecondSlot = noSecondSlot,
                    dataUri = dataUri,
                    deferredPatch = deferredPatch,
                    downloadUrl = viewModel.downloadUrl,
                    isDownloadUrlValid = isValidDownloadUrl(viewModel.downloadUrl),
                    onRequestDownloadUrl = openDownloadDialog,
                    onMethodChange = { newMethod ->
                        selectedMethod = newMethod
                        viewModel.method = when (newMethod) {
                            InstallMethod.PATCH -> InstallViewModel.METHOD_PATCH
                            InstallMethod.DIRECT -> InstallViewModel.METHOD_DIRECT
                            InstallMethod.INACTIVE_SLOT -> InstallViewModel.METHOD_INACTIVE_SLOT
                            InstallMethod.DOWNLOAD -> InstallViewModel.METHOD_DOWNLOAD
                            null -> -1
                        }
                        // 如果选择了修补文件方法，立即触发文件选择器
                        if (newMethod == InstallMethod.PATCH) {
                            patchFilePicker.launch(arrayOf("*/*"))
                        }
                        if (newMethod == InstallMethod.DOWNLOAD) {
                            selectingDownloadMethod = true
                            openDownloadDialog()
                        }
                    },
                    onInstallClick = {
                        scope.launch {
                            if (deferredPatch != null && dataUri == null) {
                                runCatching { viewModel.copyDeferredPatch(context) }
                                    .onFailure { error ->
                                        Toast.makeText(
                                            context,
                                            error.message ?: failureText,
                                            Toast.LENGTH_LONG
                                        ).show()
                                        return@launch
                                    }
                            }
                            // 直接安装 / 安装到未使用槽位：直接弹出「请刷入分区」对话框。
                            // 列表已用兜底候选初始化并在进页时异步刷新，点"开始"立即弹窗、
                            // 无 shell 阻塞；"安装"按钮始终可用，无需返回或二次点击。
                            if (selectedMethod == InstallMethod.DIRECT ||
                                selectedMethod == InstallMethod.INACTIVE_SLOT) {
                                showPartitionDialog = true
                            } else {
                                viewModel.composeFlashRequest()?.let {
                                    onNavigateToFlash(it.request.action, it.request.dataUri)
                                }
                            }
                        }
                    }
                )

                if (hasNotes) {
                    Spacer(modifier = Modifier.height(8.dp))
                    NotesCard(notes = viewModel.notesText)
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    )

    FlashPartitionDialog(
        state = FlashPartitionDialog.State(
            visible = showPartitionDialog,
            partitions = flashPartitions
        ),
        onDismiss = { showPartitionDialog = false },
        onConfirm = { partition ->
            showPartitionDialog = false
            // 把用户选择的分区传给刷写代码后再导航
            FlashViewModel.setBootPartition(partition)
            viewModel.composeFlashRequest()?.let {
                onNavigateToFlash(it.request.action, it.request.dataUri)
            }
        }
    )
}

/**
 * 安装方法卡片
 * 显示安装方法选择和开始安装按钮
 */
@Composable
private fun MethodCard(
    step: Int,
    selectedMethod: InstallMethod?,
    isRooted: Boolean,
    noSecondSlot: Boolean,
    dataUri: Uri?,
    deferredPatch: Pair<Uri, String>?,
    downloadUrl: String,
    isDownloadUrlValid: Boolean,
    onRequestDownloadUrl: () -> Unit,
    onMethodChange: (InstallMethod?) -> Unit,
    onInstallClick: () -> Unit
) {
    val isMethodPatch = selectedMethod == InstallMethod.PATCH
    val isMethodDownload = selectedMethod == InstallMethod.DOWNLOAD
    val isMethodSelected = if (isMethodPatch) (dataUri != null || deferredPatch != null)
                           else if (isMethodDownload) isDownloadUrlValid
                           else selectedMethod != null
    val startContentColor = if (isMethodSelected) {
        MiuixTheme.colorScheme.onPrimary
    } else {
        MiuixTheme.colorScheme.disabledOnPrimaryButton
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = MiuixIcons.Ok,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )

                Spacer(modifier = Modifier.width(16.dp))

                Text(
                    text = stringResource(CoreR.string.install_method_title),
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                if (step == 1) {
                    Button(
                        onClick = onInstallClick,
                        enabled = isMethodSelected,
                        colors = ButtonDefaults.buttonColorsPrimary()
                    ) {
                        Text(
                            text = stringResource(CoreR.string.install_start),
                            color = startContentColor
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = MiuixIcons.ChevronForward,
                            contentDescription = null,
                            tint = startContentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (step == 1) {
                Spacer(modifier = Modifier.height(16.dp))

                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onMethodChange(InstallMethod.PATCH) }
                            )
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            state = if (selectedMethod == InstallMethod.PATCH) ToggleableState.On else ToggleableState.Off,
                            onClick = { onMethodChange(InstallMethod.PATCH) }
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(CoreR.string.select_patch_file),
                            style = MiuixTheme.textStyles.body1
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onMethodChange(InstallMethod.DOWNLOAD) }
                            )
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            state = if (selectedMethod == InstallMethod.DOWNLOAD) ToggleableState.On else ToggleableState.Off,
                            onClick = { onMethodChange(InstallMethod.DOWNLOAD) }
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(CoreR.string.download_patch_file),
                            style = MiuixTheme.textStyles.body1
                        )
                    }

                    AnimatedVisibility(
                        visible = isMethodDownload && downloadUrl.isNotBlank(),
                        enter = optionsEnter,
                        exit = optionsExit
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onRequestDownloadUrl
                                )
                                .padding(start = 36.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Text(
                                text = downloadUrl,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            if (!isDownloadUrlValid) {
                                Text(
                                    text = stringResource(CoreR.string.module_repo_source_invalid),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    if (isRooted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onMethodChange(InstallMethod.DIRECT) }
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                state = if (selectedMethod == InstallMethod.DIRECT) ToggleableState.On else ToggleableState.Off,
                                onClick = { onMethodChange(InstallMethod.DIRECT) }
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(CoreR.string.direct_install),
                                style = MiuixTheme.textStyles.body1
                            )
                        }
                    }

                    if (!noSecondSlot) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onMethodChange(InstallMethod.INACTIVE_SLOT) }
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                state = if (selectedMethod == InstallMethod.INACTIVE_SLOT) ToggleableState.On else ToggleableState.Off,
                                onClick = { onMethodChange(InstallMethod.INACTIVE_SLOT) }
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(CoreR.string.install_inactive_slot),
                                style = MiuixTheme.textStyles.body1
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 发布说明卡片
 * 显示版本更新说明，使用Markdown渲染
 */
@Composable
private fun NotesCard(notes: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        MarkdownText(
            content = notes,
            modifier = Modifier.padding(16.dp)
        )
    }
}

private fun isValidDownloadUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val uri = url.trim().toUri()
    return uri.scheme.equals("https", ignoreCase = true) &&
        !uri.host.isNullOrEmpty() &&
        !uri.path.isNullOrEmpty()
}
