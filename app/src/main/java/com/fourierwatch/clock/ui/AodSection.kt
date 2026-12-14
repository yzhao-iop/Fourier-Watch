package com.fourierwatch.clock.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.fourierwatch.clock.RootUtils
import com.fourierwatch.clock.SystemStatus
import com.fourierwatch.clock.aod.AodHosts
import com.fourierwatch.clock.aod.AodStatus
import com.fourierwatch.clock.aod.AodStatusStore
import com.fourierwatch.clock.settings.ClockSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The 息屏 page body: how the face is handed to the system AOD process. */
@Composable
fun AodPanel(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    status: SystemStatus,
) {
    val colors = LocalFourierColors.current
    val context = LocalContext.current
    // ColorOS 16/17 can draw the AOD from SystemUI instead of the dedicated
    // AOD app, so every installed host is scoped and restarted. On other
    // brands installedAll() returns the single dedicated host.
    val hosts = remember { AodHosts.installedAll(context) }
    val host = hosts.firstOrNull()

    // The module runs inside the AOD host and cannot write this app's
    // preferences from there; it reports over a broadcast instead. "Loaded"
    // is durable (a manifest receiver records it at boot), while the last
    // attach time is recorded whenever this page is alive to hear it.
    // Together they answer "did the module load, did it attach?" without adb.
    var moduleLoaded by remember { mutableStateOf(AodStatusStore.loaded(context)) }
    var lastAttachWall by remember { mutableStateOf(AodStatusStore.lastAttachWall(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                when (intent?.action) {
                    AodStatus.ACTION_LOADED -> moduleLoaded = true
                    AodStatus.ACTION_EVENT -> {
                        val event = intent.getStringExtra(AodStatus.EXTRA_EVENT)
                        if (event != AodStatus.EVENT_ATTACHED) return
                        val wall = intent.getLongExtra(
                            AodStatus.EXTRA_WALL,
                            System.currentTimeMillis(),
                        )
                        lastAttachWall = wall
                        if (receiverContext != null) {
                            AodStatusStore.recordAttached(receiverContext, wall)
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AodStatus.ACTION_LOADED)
            addAction(AodStatus.ACTION_EVENT)
        }
        // The module runs in another process (the AOD host), so the receiver
        // must accept broadcasts from outside this app.
        val registered = runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        }.isSuccess
        onDispose {
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusReadout("Root", if (status.detected) status.root else null)
            Spacer(Modifier.width(18.dp))
            StatusReadout("LSPosed", if (status.detected) status.lsposed else null)
            Spacer(Modifier.weight(1f))
            Text(
                text = when {
                    !status.detected -> "检测中"
                    host != null && hosts.size > 1 -> "${host.packageName} +${hosts.size - 1}"
                    host != null -> host.packageName
                    else -> "未检测到息屏宿主"
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
        }

        if (status.detected) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "息屏模块",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = moduleStatusText(moduleLoaded, lastAttachWall),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (moduleLoaded || lastAttachWall > 0L) {
                        colors.success
                    } else {
                        colors.inkMuted
                    },
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        ToggleRow(
            label = "在息屏显示中启用",
            hint = when {
                !status.detected -> "正在检测系统状态…"
                hosts.isNotEmpty() -> "需要 LSPosed 作用域 ${hosts.joinToString("、") { it.packageName }}"
                else -> "未检测到系统息屏进程"
            },
            checked = settings.aodEnabled,
        ) { update(settings.copy(aodEnabled = it)) }

        Spacer(Modifier.height(10.dp))
        when {
            !status.detected -> Text(
                text = "正在检测系统状态…",
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
            )
            hosts.isEmpty() -> Text(
                text = "未检测到受支持的息屏应用，当前系统的息屏暂不支持覆盖。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.warning,
            )
            else -> {
                listOf(
                    "在 LSPosed 中启用 Fourier Watch",
                    "勾选作用域：${hosts.joinToString("、") { it.packageName }}",
                    if (hosts.any { it.packageName == SYSTEMUI_PACKAGE }) {
                        "重启息屏与系统界面进程"
                    } else {
                        "重启息屏进程"
                    },
                    "系统设置中开启息屏显示",
                ).forEachIndexed { index, step ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Text(
                            text = "%02d".format(index + 1),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signal,
                            modifier = Modifier.width(30.dp),
                        )
                        Text(
                            text = step,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { openLsposed(context) },
                enabled = status.detected && status.lsposed,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.rule),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
            ) {
                Text(text = "打开 LSPosed", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = {
                    moduleLoaded = false
                    lastAttachWall = 0L
                    AodStatusStore.clear(context)
                    restartAod(context, hosts.map { it.packageName })
                },
                enabled = status.detected && status.root && hosts.isNotEmpty(),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.rule),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
            ) {
                Text(text = "重启息屏", fontSize = 12.sp)
            }
        }

        if (status.detected && !status.root) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "未检测到 Root。全屏时钟与小组件仍可使用，息屏覆盖需要 LSPosed。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.warning,
            )
        }
    }
}

@Composable
private fun StatusReadout(label: String, ready: Boolean?) {
    val colors = LocalFourierColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = when (ready) {
                true -> "就绪"
                false -> "未检测"
                null -> "检测中"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (ready == true) colors.success else colors.inkMuted,
        )
    }
}

private fun openLsposed(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage("org.lsposed.manager")
    if (intent != null) {
        runCatching { context.startActivity(intent) }
            .onFailure {
                Toast.makeText(context, "请从 LSPosed 通知进入管理器", Toast.LENGTH_LONG).show()
            }
    } else {
        Toast.makeText(context, "请从 LSPosed 通知进入管理器", Toast.LENGTH_LONG).show()
    }
}

private fun restartAod(context: Context, packageNames: List<String>) {
    if (packageNames.isEmpty()) {
        Toast.makeText(context, "未检测到息屏进程", Toast.LENGTH_SHORT).show()
        return
    }
    val systemUi = packageNames.any { it == SYSTEMUI_PACKAGE }
    Toast.makeText(
        context,
        if (systemUi) "正在重启息屏与系统界面进程…" else "正在重启息屏进程…",
        Toast.LENGTH_SHORT,
    ).show()
    Thread {
        packageNames.forEach { packageName ->
            // SystemUI is a persistent process: killing it makes the framework
            // start it again at once. force-stop would leave the package in the
            // stopped state, which on ColorOS can blank the status bar and the
            // lock screen until the next reboot.
            val command = if (packageName == SYSTEMUI_PACKAGE) {
                "killall -9 $packageName"
            } else {
                "am force-stop $packageName"
            }
            RootUtils.exec(command)
        }
    }.start()
}

private const val SYSTEMUI_PACKAGE = "com.android.systemui"

private fun moduleStatusText(loaded: Boolean, lastAttachWall: Long): String = when {
    lastAttachWall > 0L -> "上次息屏已接管 · ${timeOf(lastAttachWall)}"
    loaded -> "已注入系统进程"
    else -> "尚未收到模块报告"
}

private fun timeOf(wall: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(wall))
