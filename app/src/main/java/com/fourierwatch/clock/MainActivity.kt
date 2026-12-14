package com.fourierwatch.clock

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.fourierwatch.clock.lyrics.LyricKind
import com.fourierwatch.clock.lyrics.LyricState
import com.fourierwatch.clock.lyrics.LyricsService
import com.fourierwatch.clock.pomodoro.PomodoroController
import com.fourierwatch.clock.pomodoro.PomodoroPhase
import com.fourierwatch.clock.pomodoro.PomodoroPlan
import com.fourierwatch.clock.pomodoro.PomodoroState
import com.fourierwatch.clock.pomodoro.PomodoroStore
import com.fourierwatch.clock.settings.ClockSettings
import com.fourierwatch.clock.ui.AodPanel
import com.fourierwatch.clock.ui.FormulaFooter
import com.fourierwatch.clock.ui.FourierTheme
import com.fourierwatch.clock.ui.LocalFourierColors
import com.fourierwatch.clock.ui.LogoMark
import com.fourierwatch.clock.ui.PaletteSwatches
import com.fourierwatch.clock.ui.PlotSection
import com.fourierwatch.clock.ui.RowRule
import com.fourierwatch.clock.ui.ThemeModeControl
import com.fourierwatch.clock.ui.ToggleRow
import com.fourierwatch.clock.widget.FourierWidgetProvider
import com.fourierwatch.clock.widget.WidgetRenderer
import com.fourierwatch.clock.widget.WidgetService
import com.fourierwatch.clock.xposed.AodPrefsBridge
import java.util.Locale
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The framework may have bound the bridge before the user unlocked;
        // opening the app is the reliable moment to mirror the settings file.
        AodPrefsBridge.push()
        setContent { FourierApp() }
    }
}

/**
 * The home sheet is the face's control panel. Each instrument — pomodoro,
 * lyrics, the AOD hand-off — keeps its own page instead of being stacked into
 * the same scroll, so every screen holds one feature's settings.
 */
private enum class Panel(val title: String, val subtitle: String) {
    HOME("", ""),
    POMODORO("番茄钟", "专注与休息交替计时，运行中在表盘上留下倒计时。"),
    LYRICS("歌词", "读取正在播放的歌曲，把同步歌词写到表盘上。"),
    AOD("息屏", "把表盘接进系统息屏显示，替代默认时钟。"),
}

@Composable
private fun FourierApp() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(ClockSettings.load(context)) }
    var panel by rememberSaveable { mutableStateOf(Panel.HOME) }
    BackHandler(enabled = panel != Panel.HOME) { panel = Panel.HOME }
    val dark = settings.themeMode.resolve(isSystemInDarkTheme())
    val update: (ClockSettings) -> Unit = { next ->
        settings = next
        next.save(context)
    }
    val status by produceState(initialValue = SystemStatus(), context) {
        value = SystemStatus.detect(context)
    }

    val pomodoroPrefs = remember { PomodoroStore.prefs(context) }
    // One preview instance and one page-state holder live above the panel
    // switch: closing an instrument page returns to the same preview, and
    // scroll positions survive a rotation as well as a page change.
    val clockView = rememberPreviewClock(settings, dark, pomodoroPrefs)
    val pages = rememberSaveableStateHolder()
    val plan = settings.toPomodoroPlan()
    var pomodoro by remember { mutableStateOf(PomodoroStore.read(pomodoroPrefs)) }
    var lyricState by remember { mutableStateOf(LyricState.read(pomodoroPrefs)) }
    var pomodoroNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(plan) {
        PomodoroController.restore(context, plan)
        pomodoro = PomodoroStore.read(pomodoroPrefs)
        while (true) {
            delay(1_000)
            val next = PomodoroController.tick(context, plan)
            // Only a running phase's countdown moves; an idle or paused timer
            // needs no per-second state change, so the visible screen is left
            // alone.
            if (next.running) pomodoroNow = System.currentTimeMillis()
            pomodoro = next
            lyricState = LyricState.read(pomodoroPrefs)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(Unit) {
        val ids = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, FourierWidgetProvider::class.java))
        if (ids.isNotEmpty()) {
            WidgetService.start(context)
        }
    }
    LaunchedEffect(settings) {
        if (WidgetService.hasWidgets(context)) {
            delay(300)
            WidgetRenderer.updateAll(context)
        }
    }

    FourierTheme(dark) {
        val colors = LocalFourierColors.current
        val activity = context as? Activity
        SideEffect {
            val window = activity?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            window.decorView.setBackgroundColor(colors.background.toArgb())
        }

        val fullscreen = { context.startActivity(Intent(context, ClockActivity::class.java)) }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .safeDrawingPadding(),
        ) {
            val landscape = maxWidth > maxHeight
            val onPomodoro: (PomodoroState) -> Unit = { next ->
                pomodoro = next
                pomodoroNow = System.currentTimeMillis()
            }
            val onPanel: (Panel) -> Unit = { panel = it }
            val onBack = { panel = Panel.HOME }
            if (landscape) {
                LandscapeApp(
                    settings = settings,
                    update = update,
                    dark = dark,
                    status = status,
                    clockView = clockView,
                    pages = pages,
                    pomodoro = pomodoro,
                    pomodoroNow = pomodoroNow,
                    lyricState = lyricState,
                    plan = plan,
                    onPomodoro = onPomodoro,
                    onFullscreen = fullscreen,
                    panel = panel,
                    onPanel = onPanel,
                    onBack = onBack,
                )
            } else {
                PortraitApp(
                    settings = settings,
                    update = update,
                    dark = dark,
                    status = status,
                    clockView = clockView,
                    pages = pages,
                    pomodoro = pomodoro,
                    pomodoroNow = pomodoroNow,
                    lyricState = lyricState,
                    plan = plan,
                    onPomodoro = onPomodoro,
                    onFullscreen = fullscreen,
                    panel = panel,
                    onPanel = onPanel,
                    onBack = onBack,
                )
            }
        }
    }
}

@Composable
private fun PortraitApp(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    dark: Boolean,
    status: SystemStatus,
    clockView: FourierClockView,
    pages: SaveableStateHolder,
    pomodoro: PomodoroState,
    pomodoroNow: Long,
    lyricState: LyricState?,
    plan: PomodoroPlan,
    onPomodoro: (PomodoroState) -> Unit,
    onFullscreen: () -> Unit,
    panel: Panel,
    onPanel: (Panel) -> Unit,
    onBack: () -> Unit,
) {
    pages.SaveableStateProvider(panel.name) {
        if (panel == Panel.HOME) {
            HomeSheet(
                settings = settings,
                update = update,
                dark = dark,
                status = status,
                clockView = clockView,
                pomodoro = pomodoro,
                pomodoroNow = pomodoroNow,
                lyricState = lyricState,
                onPanel = onPanel,
                onFullscreen = onFullscreen,
            )
        } else {
            PanelSheet(
                panel = panel,
                settings = settings,
                update = update,
                status = status,
                pomodoro = pomodoro,
                pomodoroNow = pomodoroNow,
                lyricState = lyricState,
                plan = plan,
                onPomodoro = onPomodoro,
                onBack = onBack,
            )
        }
    }
}

/** The face's control panel: the preview, its settings, and the doors to the instruments. */
@Composable
private fun HomeSheet(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    dark: Boolean,
    status: SystemStatus,
    clockView: FourierClockView,
    pomodoro: PomodoroState,
    pomodoroNow: Long,
    lyricState: LyricState?,
    onPanel: (Panel) -> Unit,
    onFullscreen: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
    ) {
        item { Masthead() }
        item {
            PreviewPlate(
                clockView = clockView,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp)
                    .aspectRatio(4f / 5f),
                onClick = onFullscreen,
            )
        }
        item {
            PreviewCaption(
                onRestart = { clockView.restartTrace() },
                onFullscreen = onFullscreen,
            )
        }
        item { FaceSection(settings, update, dark) }
        item { DisplaySection(settings, update) }
        item { PanelIndex(settings, status, pomodoro, pomodoroNow, lyricState, onPanel) }
        item { ActionsRow(onFullscreen = onFullscreen) }
        item { FormulaFooter() }
    }
}

/** A single instrument's page: a back control, its title, then its settings. */
@Composable
private fun PanelSheet(
    panel: Panel,
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    status: SystemStatus,
    pomodoro: PomodoroState,
    pomodoroNow: Long,
    lyricState: LyricState?,
    plan: PomodoroPlan,
    onPomodoro: (PomodoroState) -> Unit,
    onBack: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
    ) {
        item { PanelHeader(panel, onBack) }
        item {
            PanelBody(
                panel = panel,
                settings = settings,
                update = update,
                status = status,
                pomodoro = pomodoro,
                now = pomodoroNow,
                lyricState = lyricState,
                plan = plan,
                onPomodoro = onPomodoro,
            )
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
}

/**
 * Landscape puts the plate on the left at its natural 4:5 and the controls in
 * a scrolling column on the right. The preview keeps the portrait face — the
 * full-screen clock is where the landscape face lives — and the settings stay
 * at a readable column width instead of stretching across the whole window.
 */
@Composable
private fun LandscapeApp(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    dark: Boolean,
    status: SystemStatus,
    clockView: FourierClockView,
    pages: SaveableStateHolder,
    pomodoro: PomodoroState,
    pomodoroNow: Long,
    lyricState: LyricState?,
    plan: PomodoroPlan,
    onPomodoro: (PomodoroState) -> Unit,
    onFullscreen: () -> Unit,
    panel: Panel,
    onPanel: (Panel) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalFourierColors.current
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(0.44f)
                .fillMaxHeight(),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                PreviewPlate(
                    clockView = clockView,
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(4f / 5f),
                    onClick = onFullscreen,
                )
            }
            PreviewCaption(
                onRestart = { clockView.restartTrace() },
                onFullscreen = onFullscreen,
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(colors.rule),
        )
        Box(
            modifier = Modifier
                .weight(0.56f)
                .fillMaxHeight(),
        ) {
            pages.SaveableStateProvider(panel.name) {
                if (panel == Panel.HOME) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        item { Masthead(compact = true) }
                        item { FaceSection(settings, update, dark) }
                        item { DisplaySection(settings, update) }
                        item { PanelIndex(settings, status, pomodoro, pomodoroNow, lyricState, onPanel) }
                        item { ActionsRow(onFullscreen = onFullscreen) }
                        item { FormulaFooter() }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        item { PanelHeader(panel, onBack) }
                        item {
                            PanelBody(
                                panel = panel,
                                settings = settings,
                                update = update,
                                status = status,
                                pomodoro = pomodoro,
                                now = pomodoroNow,
                                lyricState = lyricState,
                                plan = plan,
                                onPomodoro = onPomodoro,
                            )
                        }
                        item { Spacer(Modifier.height(12.dp)) }
                    }
                }
            }
        }
    }
}

/**
 * The preview view lives above the panel switch. A plain AndroidView detaches
 * cleanly while an instrument page is open, and coming back finds the same
 * view rather than building a new one.
 */
@Composable
private fun rememberPreviewClock(
    settings: ClockSettings,
    dark: Boolean,
    statePrefs: SharedPreferences,
): FourierClockView {
    val context = LocalContext.current
    val clockView = remember {
        FourierClockView(context).apply {
            animateTrace = true
            this.statePrefs = statePrefs
            clockStyle = settings.toStyle()
            this.dark = dark
        }
    }
    LaunchedEffect(clockView, settings, dark) {
        clockView.clockStyle = settings.toStyle()
        clockView.dark = dark
    }
    return clockView
}

@Composable
private fun Masthead(compact: Boolean = false) {
    val colors = LocalFourierColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "傅里叶时钟",
                style = if (compact) {
                    MaterialTheme.typography.displayLarge.copy(fontSize = 32.sp, lineHeight = 38.sp)
                } else {
                    MaterialTheme.typography.displayLarge
                },
                color = colors.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "用 97 个旋转的圆，写出此刻。",
                style = if (compact) {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = colors.inkMuted,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            LogoMark(Modifier.size(if (compact) 28.dp else 34.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "v1.0.0",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
        }
    }
}

/** The page header for an instrument: back, title, one line on what it does. */
@Composable
private fun PanelHeader(panel: Panel, onBack: () -> Unit) {
    val colors = LocalFourierColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onBack)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "‹",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 20.sp),
                color = colors.signal,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "返回",
                style = MaterialTheme.typography.bodySmall,
                color = colors.signal,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = panel.title,
            style = MaterialTheme.typography.displayLarge.copy(fontSize = 32.sp, lineHeight = 38.sp),
            color = colors.ink,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = panel.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkMuted,
        )
        Spacer(Modifier.height(22.dp))
        HorizontalDivider(color = colors.rule, thickness = 1.dp)
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun PanelBody(
    panel: Panel,
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    status: SystemStatus,
    pomodoro: PomodoroState,
    now: Long,
    lyricState: LyricState?,
    plan: PomodoroPlan,
    onPomodoro: (PomodoroState) -> Unit,
) {
    when (panel) {
        Panel.POMODORO -> PomodoroPanel(settings, update, pomodoro, now, plan, onPomodoro)
        Panel.LYRICS -> LyricsPanel(settings, update, lyricState)
        Panel.AOD -> AodPanel(settings, update, status)
        Panel.HOME -> Unit
    }
}

/** The doors to the instrument pages, each carrying its live state. */
@Composable
private fun PanelIndex(
    settings: ClockSettings,
    status: SystemStatus,
    pomodoro: PomodoroState,
    now: Long,
    lyricState: LyricState?,
    onPanel: (Panel) -> Unit,
) {
    val context = LocalContext.current
    val granted = isListenerEnabled(context)
    PlotSection("功能") {
        PanelRow(
            title = Panel.POMODORO.title,
            summary = pomodoroSummary(settings, pomodoro, now),
        ) { onPanel(Panel.POMODORO) }
        RowRule()
        PanelRow(
            title = Panel.LYRICS.title,
            summary = lyricsSummary(settings, granted, lyricState),
        ) { onPanel(Panel.LYRICS) }
        RowRule()
        PanelRow(
            title = Panel.AOD.title,
            summary = aodSummary(settings, status),
        ) { onPanel(Panel.AOD) }
    }
}

@Composable
private fun PanelRow(title: String, summary: String, onClick: () -> Unit) {
    val colors = LocalFourierColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(16.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 18.sp),
            color = colors.inkMuted,
        )
    }
}

private fun pomodoroSummary(
    settings: ClockSettings,
    pomodoro: PomodoroState,
    now: Long,
): String {
    if (pomodoro.phase == PomodoroPhase.IDLE) {
        return "专注 ${settings.pomodoroFocus} 分，短休 ${settings.pomodoroShort} 分，长休 ${settings.pomodoroLong} 分"
    }
    val phase = when (pomodoro.phase) {
        PomodoroPhase.FOCUS -> "专注"
        PomodoroPhase.SHORT_BREAK -> "短休"
        PomodoroPhase.LONG_BREAK -> "长休"
        PomodoroPhase.IDLE -> ""
    }
    val remaining = formatCountdown(pomodoro.remainingAt(now))
    return if (pomodoro.running) "${phase}中，还剩 $remaining" else "${phase}已暂停，还剩 $remaining"
}

private fun lyricsSummary(
    settings: ClockSettings,
    granted: Boolean,
    lyricState: LyricState?,
): String {
    if (!settings.lyricsEnabled) return "已关闭"
    if (!granted) return "已开启，通知使用权未授予"
    val frame = lyricState?.frameAt(System.currentTimeMillis()) ?: return "已开启，暂无播放"
    val track = if (frame.artist.isBlank()) frame.title else "${frame.title} — ${frame.artist}"
    return "正在播放 $track"
}

private fun aodSummary(settings: ClockSettings, status: SystemStatus): String = when {
    !settings.aodEnabled -> "已关闭"
    !status.detected -> "正在检测系统状态"
    !status.root -> "未检测到 Root"
    !status.lsposed -> "Root 就绪，LSPosed 未检测"
    else -> "Root 与 LSPosed 就绪"
}

@Composable
private fun PreviewPlate(
    clockView: FourierClockView,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalFourierColors.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.rule, shape)
            .clickable(onClick = onClick),
    ) {
        AndroidView(
            factory = { clockView },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun PreviewCaption(onRestart: () -> Unit, onFullscreen: () -> Unit) {
    val colors = LocalFourierColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "实时预览",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "重绘",
            modifier = Modifier
                .clickable(onClick = onRestart)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.signal,
        )
        Text(
            text = "轻触全屏",
            modifier = Modifier
                .clickable(onClick = onFullscreen)
                .padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.ink,
        )
    }
}

@Composable
private fun FaceSection(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    dark: Boolean,
) {
    val colors = LocalFourierColors.current
    PlotSection("表盘") {
        Text(
            text = "明暗",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.ink,
        )
        Spacer(Modifier.height(10.dp))
        ThemeModeControl(settings.themeMode) { update(settings.copy(themeMode = it)) }

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "墨色",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            Spacer(Modifier.width(24.dp))
            PaletteSwatches(settings.palette, dark) { update(settings.copy(palette = it)) }
        }

        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "笔尖光晕",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${(settings.glow * 10).toInt() / 10f}×",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
        }
        Slider(
            value = settings.glow,
            onValueChange = { update(settings.copy(glow = it)) },
            valueRange = 0f..1.6f,
            colors = SliderDefaults.colors(
                thumbColor = colors.signal,
                activeTrackColor = colors.signal,
                inactiveTrackColor = colors.rule,
            ),
        )
        Spacer(Modifier.height(6.dp))
        RowRule()
        ToggleRow(
            label = "光晕随封面取色",
            hint = "播放时，时、分笔尖的光晕取自专辑封面",
            checked = settings.coverGlow,
        ) { update(settings.copy(coverGlow = it)) }
    }
}

@Composable
private fun DisplaySection(settings: ClockSettings, update: (ClockSettings) -> Unit) {
    PlotSection("显示") {
        ToggleRow(
            label = "时数字用傅里叶",
            hint = "左上角的时由笔尖逐分钟重描",
            checked = settings.fourierHour,
        ) { update(settings.copy(fourierHour = it)) }
        RowRule()
        ToggleRow(
            label = "分数字用傅里叶",
            hint = "右下角的分由笔尖逐分钟重描",
            checked = settings.fourierMinute,
        ) { update(settings.copy(fourierMinute = it)) }
        RowRule()
        ToggleRow(
            label = "显示本轮",
            hint = "笔尖旁旋转的九个圆",
            checked = settings.showEpicycles,
        ) { update(settings.copy(showEpicycles = it)) }
        RowRule()
        ToggleRow(
            label = "24 小时制",
            hint = null,
            checked = settings.use24Hour,
        ) { update(settings.copy(use24Hour = it)) }
        RowRule()
        ToggleRow(
            label = "防烧屏漂移",
            hint = "画面每分钟缓慢移动",
            checked = settings.burnInDrift,
        ) { update(settings.copy(burnInDrift = it)) }
    }
}

@Composable
private fun PomodoroPanel(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    pomodoro: PomodoroState,
    now: Long,
    plan: PomodoroPlan,
    onAction: (PomodoroState) -> Unit,
) {
    val colors = LocalFourierColors.current
    val context = LocalContext.current
    val totalMs = if (pomodoro.totalMs > 0L) {
        pomodoro.totalMs
    } else {
        plan.durationMs(PomodoroPhase.FOCUS)
    }
    val remaining = if (pomodoro.phase == PomodoroPhase.IDLE) {
        totalMs
    } else {
        pomodoro.remainingAt(now)
    }
    val progress = if (totalMs > 0L) {
        (1f - remaining.toFloat() / totalMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    val phaseLabel = when (pomodoro.phase) {
        PomodoroPhase.IDLE -> "未开始"
        PomodoroPhase.FOCUS -> "专注 · 第 ${pomodoro.completedFocus + 1} / ${plan.sessionsPerSet} 轮"
        PomodoroPhase.SHORT_BREAK -> "短休 · 已完成 ${pomodoro.completedFocus} / ${plan.sessionsPerSet}"
        PomodoroPhase.LONG_BREAK -> "长休 · 一组完成"
    }
    val paused = pomodoro.phase != PomodoroPhase.IDLE && !pomodoro.running

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = formatCountdown(remaining),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    letterSpacing = 0.5.sp,
                ),
                color = colors.ink,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (paused) "$phaseLabel · 已暂停" else phaseLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
                textAlign = TextAlign.End,
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(colors.rule),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(2.dp)
                    .background(colors.ink),
            )
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    onAction(
                        if (pomodoro.running) {
                            PomodoroController.pause(context, plan)
                        } else {
                            PomodoroController.start(context, plan)
                        },
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.ink,
                    contentColor = colors.background,
                ),
            ) {
                Text(
                    text = when {
                        pomodoro.running -> "暂停"
                        pomodoro.phase == PomodoroPhase.IDLE -> "开始专注"
                        else -> "继续"
                    },
                    fontSize = 13.sp,
                )
            }
            OutlinedButton(
                onClick = { onAction(PomodoroController.skip(context, plan)) },
                enabled = pomodoro.phase != PomodoroPhase.IDLE,
                modifier = Modifier.height(44.dp),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colors.rule),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
            ) {
                Text(text = "跳过", fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = { onAction(PomodoroController.reset(context)) },
                enabled = pomodoro.phase != PomodoroPhase.IDLE,
                modifier = Modifier.height(44.dp),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colors.rule),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
            ) {
                Text(text = "重置", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            DurationStepper("专注", settings.pomodoroFocus, 5, 5..90) {
                update(settings.copy(pomodoroFocus = it))
            }
            DurationStepper("短休", settings.pomodoroShort, 1, 1..30) {
                update(settings.copy(pomodoroShort = it))
            }
            DurationStepper("长休", settings.pomodoroLong, 5, 5..60) {
                update(settings.copy(pomodoroLong = it))
            }
        }
        RowRule()
        ToggleRow(
            label = "自动开始下一段",
            hint = "专注与休息之间自动衔接",
            checked = settings.pomodoroAutoStart,
        ) { update(settings.copy(pomodoroAutoStart = it)) }
        Text(
            text = "运行中时，表盘在频谱右上方的留白里显示倒计时。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun LyricsPanel(
    settings: ClockSettings,
    update: (ClockSettings) -> Unit,
    lyricState: LyricState?,
) {
    val colors = LocalFourierColors.current
    val context = LocalContext.current
    val granted = isListenerEnabled(context)
    val frame = lyricState?.frameAt(System.currentTimeMillis())
    val track = when {
        frame == null -> "暂无播放"
        frame.artist.isBlank() -> frame.title
        else -> "${frame.title} — ${frame.artist}"
    }
    val detail = when {
        frame == null -> "授予通知使用权后，播放音乐时这里会显示曲目。"
        !frame.playing -> "已暂停"
        frame.kind == LyricKind.SYNCED -> frame.line ?: "同步歌词已就绪"
        frame.kind == LyricKind.LOADING -> "正在匹配歌词…"
        frame.kind == LyricKind.INSTRUMENTAL -> "纯音乐"
        else -> "暂无同步歌词"
    }

    Column(Modifier.fillMaxWidth()) {
        ToggleRow(
            label = "锁屏歌词",
            hint = "读取正在播放的歌曲，依次从 LRCLIB、网易云、QQ 音乐、Apple Music 取同步歌词",
            checked = settings.lyricsEnabled,
        ) { update(settings.copy(lyricsEnabled = it)) }
        RowRule()
        ToggleRow(
            label = "歌词翻译",
            hint = "从网易云或 QQ 音乐匹配译文，逐行对到原词的时间上",
            checked = settings.lyricsTranslation,
        ) { update(settings.copy(lyricsTranslation = it)) }
        RowRule()
        ToggleRow(
            label = "歌词淡光晕",
            hint = "当前行从专辑封面取一层很淡的光晕",
            checked = settings.lyricGlow,
        ) { update(settings.copy(lyricGlow = it)) }
        RowRule()
        Row(
            modifier = Modifier.padding(vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "通知使用权",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink,
                )
                Text(
                    text = if (granted) "已授权" else "未授权，无法读取播放状态",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                },
                modifier = Modifier.height(38.dp),
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(1.dp, colors.rule),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
            ) {
                Text(text = if (granted) "管理" else "去授权", fontSize = 13.sp)
            }
        }
        RowRule()
        Text(
            text = "正在播放",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
            modifier = Modifier.padding(top = 11.dp),
        )
        Text(
            text = track,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.ink,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
            modifier = Modifier.padding(top = 3.dp),
        )
        Text(
            text = "歌词只在本机查询 LRCLIB、网易云、QQ 音乐与 Apple Music，不上传任何内容。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** True when the user has granted this app notification access. */
private fun isListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners",
    ).orEmpty()
    val component = ComponentName(context, LyricsService::class.java)
    return flat.split(':').any {
        ComponentName.unflattenFromString(it) == component
    }
}

@Composable
private fun DurationStepper(
    label: String,
    value: Int,
    step: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    val colors = LocalFourierColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", enabled = value > range.first) {
                onChange((value - step).coerceIn(range))
            }
            Text(
                text = "$value",
                modifier = Modifier.width(34.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 14.sp),
                color = colors.ink,
            )
            StepButton("+", enabled = value < range.last) {
                onChange((value + step).coerceIn(range))
            }
        }
    }
}

@Composable
private fun StepButton(glyph: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalFourierColors.current
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(shape)
            .border(1.dp, colors.rule, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp),
            color = if (enabled) colors.ink else colors.inkMuted.copy(alpha = 0.5f),
        )
    }
}

private fun formatCountdown(remainingMs: Long): String {
    val seconds = ((remainingMs + 999L) / 1_000L).coerceAtLeast(0L)
    return "%02d:%02d".format(Locale.US, seconds / 60L, seconds % 60L)
}

@Composable
private fun ActionsRow(onFullscreen: () -> Unit) {
    val colors = LocalFourierColors.current
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onFullscreen,
            modifier = Modifier
                .weight(1f)
                .height(50.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.ink,
                contentColor = colors.background,
            ),
        ) {
            Text(
                text = "全屏时钟",
                fontSize = 14.sp,
            )
        }
        OutlinedButton(
            onClick = { pinWidget(context) },
            modifier = Modifier
                .weight(1f)
                .height(50.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.rule),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
        ) {
            Text(
                text = "添加小组件",
                fontSize = 14.sp,
            )
        }
    }
}

private fun pinWidget(context: Context) {
    val activity = context as? Activity
    val manager = AppWidgetManager.getInstance(context)
    if (activity != null && manager.isRequestPinAppWidgetSupported) {
        val provider = ComponentName(context, FourierWidgetProvider::class.java)
        val requested = manager.requestPinAppWidget(provider, null, null)
        if (requested) {
            WidgetService.start(context)
            Toast.makeText(context, "已请求添加小组件", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "启动器未接受请求，请长按桌面添加", Toast.LENGTH_LONG).show()
        }
    } else {
        Toast.makeText(context, "请长按桌面空白处 → 小组件 → 傅里叶时钟", Toast.LENGTH_LONG).show()
    }
}
