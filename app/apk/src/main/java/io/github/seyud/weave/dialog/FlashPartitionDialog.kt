package io.github.seyud.weave.dialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.seyud.weave.core.R as CoreR
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 直接安装/安装到未使用槽位时弹出的「请刷入分区」选择对话框。
 *
 * 华为等设备的内核与 ramdisk 分离，boot 分区可能并不承载 ramdisk，
 * 因此让用户从设备上实际存在的分区中自行选择（ramdisk 推荐）。
 * 传入的分区列表由 shell 快速探测；ramdisk/recovery_ramdisk/boot 等核心
 * 候选无条件保留，保证承载 ramdisk 的分区始终可选。
 */
object FlashPartitionDialog {
    data class State(
        val visible: Boolean = false,
        val partitions: List<String> = emptyList()
    )
}

@Composable
private fun partitionLabel(part: String): String = when (part) {
    "ramdisk" -> stringResource(CoreR.string.flash_partition_ramdisk)
    "recovery_ramdisk" -> stringResource(CoreR.string.flash_partition_recovery_ramdisk)
    "boot" -> stringResource(CoreR.string.flash_partition_boot)
    "init_boot" -> stringResource(CoreR.string.flash_partition_init_boot)
    "vendor_boot" -> stringResource(CoreR.string.flash_partition_vendor_boot)
    "recovery" -> stringResource(CoreR.string.flash_partition_recovery)
    else -> part
}

@Composable
fun FlashPartitionDialog(
    state: FlashPartitionDialog.State,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    if (!state.visible) return

    // ramdisk 优先；默认选中列表第一项。即使列表异常为空也回退到 ramdisk，
    // 保证"安装"按钮永远生效，不会出现"点了没反应、要返回一下才能装"。
    var selectedPartition by remember(state.partitions) {
        mutableStateOf(state.partitions.firstOrNull() ?: "ramdisk")
    }

    OverlayDialog(
        show = state.visible,
        title = stringResource(CoreR.string.flash_partition_title),
        summary = stringResource(CoreR.string.flash_partition_msg),
        onDismissRequest = onDismiss
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (state.partitions.isEmpty()) {
                Text(
                    text = stringResource(CoreR.string.flash_partition_none),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface
                )
            } else {
                state.partitions.forEach { part ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedPartition = part }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            state = if (selectedPartition == part) ToggleableState.On else ToggleableState.Off,
                            onClick = { selectedPartition = part }
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = partitionLabel(part),
                            style = MiuixTheme.textStyles.body1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
            ) {
                TextButton(
                    text = stringResource(android.R.string.cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(20.dp))
                TextButton(
                    text = stringResource(CoreR.string.install),
                    onClick = { if (selectedPartition.isNotEmpty()) onConfirm(selectedPartition) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary()
                )
            }
        }
    }
}
