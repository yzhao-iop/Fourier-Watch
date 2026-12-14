# Fourier Watch · 傅里叶时钟

[![Build](https://github.com/yzhao-iop/Fourier-Watch/actions/workflows/build.yml/badge.svg)](https://github.com/yzhao-iop/Fourier-Watch/actions/workflows/build.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

用旋转的圆（傅里叶级数 / 本轮）把当前分钟画在一张坐标纸上的 Android 应用。它为 ColorOS 17 的息屏显示提供覆盖层，同时提供全屏时钟、每分钟刷新的桌面小组件、一个番茄钟，以及从系统媒体会话读取、按 LRCLIB / 网易云 / QQ 音乐 / Apple Music 同步歌词的锁屏歌词读数。

## 表盘：分钟绘图仪

表盘是一张制图纸，不是一块传统表。

- 绘图区**左上角**是墨水写的小时 `18`，冒号是两个空心墨环，与时数字留出一点距离；**右上角**是日期 `12月01日 周一`。
- 中间是方形**绘图区**：8×8 网格、穿过中心的 `Re` / `Im` 坐标轴、刻度与四角定位标记。
- 分钟数字（`00`–`59`）是绘图区**右下角**唯一的着色对象。两个数字各自是独立的闭合图形；先有淡淡的完整轮廓，再由笔尖一笔连续重描两个数字——笔画之间提笔移动、不着墨，每分钟一遍，收笔处正好是下一分钟的起笔处。
- 小时也用同一支傅里叶笔尖描画，但保持墨色，节奏以小时为单位：一笔从整点画到下一个整点；时、分两处描画可以在设置里分别开关，关掉时显示静态轮廓。
- 笔尖旁是**本轮链**：前九个旋转的圆，可开关；分钟的本轮链用信号色，小时的用墨色。
- 绘图区下方是实际使用的公式 `z(t) = Σ cₖ e^{i2πkt}`（`|k| ≤ 48`）和这一分钟**真实的谐波频谱**——最高的一根用信号色标出。
- 频谱右上方那片留白是番茄钟读数（阶段、等宽倒计时、随倒计时填充的细线），右对齐、和 `|k| ≤ 48` 共用右边缘，进度线正好落在频谱的基线上。
- 频谱下方是锁屏歌词的纸面：方形封面、曲名与歌手、当前行及其进度线、下一行。当前行比画面里除分钟数字外的任何读数都大，是这块纸面的主角。番茄钟与歌词都只用墨色，只在有内容时占位，笔尖仍是画面唯一的暖色。
- 横屏时版面是一张居中的跨页：绘图区在左，右栏自上而下是公式与谐波范围、频谱（番茄钟收在它右上方的留白里）、歌词纸面。绘图区、空隙、右栏作为一个整体在画面上居中，左右纸边相等。

没有秒数。不运行番茄钟时，画面每分钟只变一次。

## 特性

- **傅里叶字形**：`Paint.getTextPath` 取轮廓，`PathMeasure` 等距采样 256 点，做 DFT，按振幅保留 `k ∈ [-48, 48]` 共 97 个系数重建。每个连通轮廓（数字的外框、内孔）都有独立的系数与本轮链。
- **数字字形**：分钟的两个数字按 Times New Roman Bold 取轮廓，各自保持独立的闭合轮廓。App 内嵌 Tinos Bold（SIL OFL，与 Times New Roman 度量兼容的开放替代），保证每台设备上的数字形状一致。
- **每分钟绘制**：分钟变化时重放描画动画，笔尖依次走过两个数字，整条路径不留断点；小时按小时推进，一笔贯穿整点。息屏覆盖按 10 fps 推进描画（面板可自行节流），小组件使用静态终态。
- **明暗两套纸**：浅色「制图纸」是暖白纸面与墨绿灰网格；深色「纯黑息屏」是纯黑纸面与冷灰网格，OLED 只点亮网格、墨与笔尖。另有墨、钴、朱、青四种渐变用于分钟数字，深浅两套各有对应色阶。
- **全屏时钟**：沉浸式、隐藏系统栏、压低亮度，轻触退出，适合当床头钟；随设备方向自动横竖屏。
- **横竖屏自适应**：竖屏自上而下堆叠绘图区、公式、频谱与歌词纸面，番茄钟收在频谱右上方的留白里；横屏是一张居中的跨页——绘图区在左，右栏是仪器栏，栏题是公式与谐波范围，下面是这一分钟的真实频谱（番茄钟在它右上方），再下面是带封面的歌词纸面。系统方向锁不影响表盘。
- **番茄钟**：25 / 5 / 15 分钟的专注—短休循环，每四轮进入一次长休；时长与「自动开始下一段」可在应用里调整。状态存在共享设置里，应用与全屏时钟直接读取，息屏覆盖经 libxposed 服务镜像读取同一份数据。阶段结束用 `AlarmManager.setAlarmClock` 准时唤醒并发通知，重启后自动恢复；表盘在频谱右上方的留白里显示阶段与倒计时。
- **锁屏歌词**：读取当前媒体会话（Spotify、网易云音乐、QQ 音乐等任何发布 `MediaSession` 的播放器）的曲名、歌手、专辑、时长、封面、播放位置与状态，依次到 LRCLIB、网易云、QQ 音乐、Apple Music 取同步歌词：LRCLIB 命中即刻上屏；网易云补上它没有的原词与 `tlyric` 译文；QQ 音乐以 `qrc=0, crypt=0, trans=1` 取回纯文本 LRC 与 `trans` 译文，在两者都缺时补位；Apple Music 用 iTunes 检索定位曲目（中文曲名先查台湾区），再从无密钥端点取 LRC，作为最后的原词兜底。中文播放器常见的「歌名（电视剧…片尾曲）」「歌名 - Remastered」和「A/B」「A feat. B」署名会被拆成变体重试，四个源共用同一套匹配评分；译文按时间窗口逐行对到原词上，只保留能对齐至少两行的译文。封面从播放器元数据的位图或封面 URI 取得，缩成 320 像素的 JPEG 随锚点一起镜像。应用只把一条播放锚点写进共享设置，息屏进程按墙上时间自行推进当前行与进度，播放中每 20 秒重新锚定。歌词纸面显示封面、曲名与歌手、当前行（最多两行）及进度线、下一行；暂停时标注「暂停」，没有同步歌词时显示「纯音乐」或「暂无同步歌词」。需要「通知使用权」，在应用的「锁屏歌词」分区授权并开启。
- **桌面小组件**：可缩放；Android 12 起把桌面给出的每个可用尺寸都渲染好交给桌面，由系统按实际格位挑选，旋转或改尺寸时自动换用对应画布，旧版本退回最小 / 最大尺寸。卡片随明暗模式换纸；前台服务按分钟对齐刷新，屏幕熄灭后暂停。
- **息屏覆盖**：Root + LSPosed 模块，把全屏时钟直接放进系统自己的息屏画面。ColorOS 16/17 的息屏不是独立窗口，而是系统界面（`com.android.systemui`）在锁屏窗口里拉起的 `AodRootLayout`；模块挂在它的显示回调上，把表盘作为该布局的子 View 插入（节能息屏时插入盖住表盘的黑色遮罩层内），随息屏画面一同显示与消失，不创建任何窗口。专用息屏应用（`com.oplus.aod`）与旧版 OxygenOS 仍走 Activity 路径，MagicOS / HyperOS / One UI 走 DreamService 路径。固定纯黑纸面，按 10 fps 推进描画，自带加速度计跟随设备方向，并带防烧屏漂移。覆盖层只在面板真正处于息屏状态时挂载：系统里关闭息屏显示、或应用里关闭「在息屏显示中启用」时都不会出现，唤醒与指纹解锁时先于动画移除，不参与锁屏的转场。

## 下载

推送与打标签都会在 GitHub Actions 中构建 APK：

- 最新构建：在 [Actions](https://github.com/yzhao-iop/Fourier-Watch/actions) 里打开最近一次成功的运行，下载 `fourier-watch-debug` 产物。
- 正式下载：打 `v*` 标签（如 `git tag v1.0.0 && git push origin v1.0.0`）时，APK 会自动附到对应的 [Releases](https://github.com/yzhao-iop/Fourier-Watch/releases)。

APK 使用本地 debug 签名，可直接覆盖安装到已装有本项目的设备。

## 构建

需要 JDK 17、Android SDK Platform 36、Build-Tools 36.0.0。

```bash
./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

本地已验证 `:app:assembleDebug` 与 `:app:lintDebug` 均通过（0 error）。首次运行 `./gradlew` 会自动下载 Gradle 8.13。

CI 工作流 [.github/workflows/build.yml](.github/workflows/build.yml) 在 Ubuntu 上使用 JDK 17 与 Android SDK Platform 36 执行同一条 `./gradlew :app:assembleDebug`，把 APK 作为构建产物上传；打 `v*` 标签时再附到 Release。

也可以在 Android Studio 中直接打开本目录构建。项目使用 AGP 8.11.1、Kotlin 2.1.21、Compose BOM 2025.05.00。

没有设备时，可以用 `design/face-preview.html` 在浏览器里核对表盘的排版与配色：它是按渲染器同一套比例写的静态 SVG 草图，包含浅色、深色、横屏息屏、应用内方形预览和小组件五块；横屏一块画的是居中的跨页——左绘图区、右仪器栏。`design/face-test.html` 则是浏览器里运行的完整渲染镜像：同一套傅里叶管线、同一个内嵌字体文件，用来核对字形、描画时序与番茄钟 / 歌词读数；画幅可切到 20:9 横屏。`design/app-preview.html` 按 Compose 的版式给出应用整页与横屏双栏的静态核对图。

## 安装与使用

1. 安装 APK 并打开应用。
2. 在「表盘」里选择明暗（跟随系统 / 浅色 / 深色）、墨色与笔尖光晕；在「显示」里分别开关时数字与分数字的傅里叶描画、本轮、24 小时制与防烧屏漂移。
3. 在「番茄钟」里设定专注 / 短休 / 长休的分钟数，点「开始专注」。阶段结束时系统通知会提示下一段；「跳过」提前结束当前阶段（跳过的专注不计入一组），「重置」回到未开始。开启「自动开始下一段」后专注与休息自动衔接。
4. 在「锁屏歌词」里打开开关，点「去授权」在系统设置中授予通知使用权；播放 Spotify、网易云音乐、QQ 音乐等播放器的歌曲后，应用会显示正在播放的曲目、封面与当前歌词。歌词只在本机查询 LRCLIB、网易云、QQ 音乐与 Apple Music，不上传任何内容。
5. 点预览或「全屏时钟」进入沉浸预览，轻触屏幕退出；转动手机可查看横屏版式。番茄钟运行时，表盘在频谱右上方的留白里显示倒计时；有歌曲时，频谱下方是带封面的歌词纸面（横屏时整摞仪器在右栏里居中）。
6. 点「添加小组件」，或长按桌面空白处 → 小组件 → 傅里叶时钟。
7. 使用息屏覆盖：
   - 在 LSPosed 管理器中启用 **Fourier Watch** 模块。
   - 确认作用域包含本机的息屏宿主：ColorOS 16/17 为「系统界面」（`com.android.systemui`）与「息屏显示」（`com.oplus.aod`），旧版 OxygenOS 为 `com.oneplus.aod`，MagicOS 为 `com.hihonor.aod`，HyperOS 为 `com.miui.aod`，One UI 为 `com.samsung.android.app.aodservice`。应用会在「息屏」分区列出本机检测到的全部宿主。
   - 回到应用点「重启息屏」（需要 Root；ColorOS 16/17 会同时重启系统界面进程），或重启手机。
   - 在系统设置中开启息屏显示（常亮 / 全天）。
   - 锁定屏幕并等待息屏，覆盖层会接管画面。

## 工作原理

`FourierGlyphFactory` 使用 `Paint.getTextPath` 取得字形轮廓，`PathMeasure` 等距采样 256 个点，再对复数序列做 DFT：

```
c_k = (1/N) * Σ p_n * e^(-i 2π k n / N)
```

按振幅从大到小保留 97 个谐波（`k = -48 … 48`）。绘制时每个谐波是一个旋转的圆，轮廓重建为：

```
p(t) = Σ c_k * e^(i 2π k t)
```

`FourierGlyphFactory.build` 按字体取文本轮廓，每个连通轮廓（数字的外框、内孔）各自采样、各自成链。`FourierClockRenderer` 负责排版、坐标系、公式、频谱、渐变、光晕与描画节奏（分钟每分钟一遍，小时每整点一遍）；`FaceChrome` 画网格、坐标轴、公式与频谱；`FaceFonts` 加载内嵌的 Tinos Bold；`FaceTheme` 把每种墨色解析成浅色或深色的一套纸面颜色。`FourierClockView` 是纯 `View`，不依赖 Compose 或 AndroidX，因此可以被注入到息屏进程。

番茄钟的状态与时钟设置存在同一个 `fourier_settings` 里（`pomodoro_*`）。应用进程里的 `AodPrefsBridge` 监听这个文件，每次设置保存或阶段切换后把整份内容经 libxposed service 写进框架的 remote preferences，息屏进程再用 `getRemotePreferences` 读取，因此两边看到的是同一份状态。`PomodoroStore` 用 `endsAt` 表示运行中的阶段、用 `remainingMs` 表示暂停点，所有转换都加锁；应用内每 0.5 秒、闹钟接收器与开机接收器各调用一次 `tick`，过期只会推进一次。`PomodoroScheduler` 在精确闹钟可用时使用 `AlarmManager.setAlarmClock`（Doze 下也能准时；Android 12/12L 由 `SCHEDULE_EXACT_ALARM` 授予，Android 13+ 由 `USE_EXACT_ALARM` 自动授予），不可用时退回 `setAndAllowWhileIdle`，提醒可能被 Doze 延迟。`PomodoroNotifier` 在阶段切换时发通知：关闭「自动开始下一段」时，跳过的下一段会留下可点按开始的提醒；普通暂停会撤掉运行阶段的提醒，若暂停时阶段刚好到期，则改为显示并暂停下一段；重启或应用更新后，等待中的下一段会重新发出提醒。表盘读数由 `FourierClockRenderer.drawPomodoroBlock` 画在频谱右上方的留白里，右对齐、进度线落在频谱基线上，息屏覆盖同样显示。

歌词由 `LyricsService`（`NotificationListenerService`）提供：它向 `MediaSessionManager` 注册当前活动的媒体会话，从 `MediaMetadata` / `PlaybackState` 取曲名、歌手、专辑、时长、封面、播放位置与状态，再按优先级向四个源查询同步歌词。`LrclibClient` 先答，命中就立即写进锚点；`NetEaseClient` 补上 LRCLIB 没有的原词和 `tlyric` 译文；`QQMusicClient` 用 `musicu.fcg` 搜索，并以 `qrc=0, crypt=0, trans=1` 取回 base64 的纯文本 LRC 与 `trans` 译文，在两者都缺时补位；`AppleMusicClient` 用 iTunes Search 定位曲目（中文曲名先查台湾区），再从无密钥的 paxsenix 端点取 LRC，作为最后的原词兜底。四个源共用 `LyricMatch` 的曲名 / 歌手 / 时长评分：先做精确匹配，再把播放器加在歌名上的「（Live）」「（电视剧…片尾曲）」「 - Remastered」等后缀去掉、把「A/B」「A feat. B」拆成首位歌手重试，最后用歌名单独搜索并只接受时长吻合的结果；`LyricMatch.align` 把译文按时间窗口逐行重盖到原词的时间戳上——同一时间戳有多行时取最后一行、窗口取到最近的一行、重复时间戳按顺序各消费一条译文；当原词来自 LRCLIB 而译文来自另一家时，`LyricMatch.alignAcross` 先用 100 ms 分桶的偏移投票找出两个源之间的整段错位（±20 秒内，至少三分之一的译文行同向才算数），把译文整体平移后再对齐，因此逐句偏移不同、或整首歌晚几秒的译文也能贴上。然后经 `LyricsKeys` 把一条紧凑的锚点写进 `fourier_settings`（曲名、歌手、歌词类型、LRC、译文、锚点位置、锚点墙上时间、是否播放中、封面）。封面由 `CoverArt` 从元数据位图或封面 URI 读出，缩到 320 像素、JPEG q82、base64 编码后随锚点写入；息屏进程里 `CoverCache` 每首歌只解码一次。播放器上报的位置过旧时，`positionOf` 用 `lastPositionUpdateTime`、`elapsedRealtime` 与播放速度把锚点推到「现在」。息屏进程不联网，`LyricState.frameAt(now)` 用墙上时间与锚点自行算出当前行、下一行与行内进度；播放中每 20 秒重新锚定一次以纠正漂移。`FourierClockRenderer.drawLyricsBlock` 画这张纸面：方形封面（居中裁切、发丝边）、曲名与歌手、最多两行且底对齐的当前行、进度线、下一行；没有同步歌词时显示占位文本并保持同样高度。

LSPosed 模块 `FourierAodModule` 使用 libxposed API 101，作用域覆盖 `aod/AodHosts.kt` 列出的各家息屏宿主：

- ColorOS 16/17（`com.android.systemui`）：息屏画面由系统界面在锁屏窗口内绘制，不是独立窗口。模块按社区 ColorOS 17 息屏模块（AodNotify）的注入点，在 `onPackageReady` 拿到系统界面的类加载器后 hook 息屏场景自己的回调：`com.oplus.systemui.aod.aodclock.off.BaseRootLayout.setVisibility`（场景显示 / 隐藏，主触发）、`BaseAodController` 与 `BaseAodClockLayoutController` 的 `startShow`（节能、重初始化等不经过根布局的重显）与 `onDreamingStopped`（场景结束）。场景显示时把 `FourierClockView` 作为 `AodRootLayout` 的子 View 插入——若 `workshop_aod_black_container` 这层黑色遮罩正在显示，则插入遮罩内、盖在它上面——并置于子 View 最前；场景结束或 `ACTION_SCREEN_ON` 时移除。是否挂载还以系统息屏时钟自己的显示标志 `AodData.mAodIsInShow`（社区模块 AodNotify 同款）为准：系统设置里关闭息屏显示时该标志为 false，场景虽在熄屏转场中被拉起，覆盖层也不会挂载；挂上后每 2 秒复查一次，标志转 false 即移除。不创建窗口，表盘与系统息屏画面同生共死，也不会和系统 Surface 争层序。这条路径只在 OPPO / OnePlus / realme 设备上启用，且只在系统界面的主进程加载；找不到这些类时退回 DreamService 路径。
- 模块每加载进一个宿主都会向应用广播一次「已注入」，设置页的「息屏」分区据此显示「已注入系统进程」；覆盖层挂上后还会广播接管事件，页面打开期间记录为「上次息屏已接管 · HH:mm」。不需要 adb 就能确认模块是否真的进了宿主进程。
- ColorOS / OxygenOS / realme UI（`com.oplus.aod`）与旧版 OxygenOS（`com.oneplus.aod`）：息屏是一个 Activity，模块 hook `Instrumentation.callActivityOnResume` / `callActivityOnPause`。当屏幕已不可交互且当前 Activity 不是设置、引导或预览页时，向 `decorView` 添加全屏 `FourierClockView`，暂停时移除；AOD Activity 常在屏幕真正熄灭前就 resume，因此有一个 500 ms × 20 次的重试链等屏幕进入非交互状态。
- MagicOS（`com.hihonor.aod`）、HyperOS（`com.miui.aod`）、One UI（`com.samsung.android.app.aodservice`）与旧版 OxygenOS（`com.oneplus.aod`）：息屏通常是 `DreamService`。模块 hook 框架私有的 `attach`，读取 `canDoze` 启动标志，只接管以 doze 模式启动的息屏梦境——屏保、桌面时钟与设置里的预览不是 doze 梦境，不会被接管；随后从 `getWindow` / `setContentView` / `onWindowCreated` / `onAttachedToWindow` / `onDreamingStarted` 中最早拿到窗口的回调把覆盖层加到梦境窗口的 decor 上，并保持在最前。读不到启动标志的框架退回 Keyguard 判断并持续重试（锁屏可能在熄屏数秒后才发生）；这几个宿主的 Activity 路径也同时保留，作为版本差异的兜底。
- AOSP / Pixel 的息屏由 SystemUI 的无窗口 doze 驱动（`DozeService` 调用 `setWindowless(true)`），没有可挂载的梦境窗口；模块的 SystemUI 息屏路径又只在 OPPO / OnePlus / realme 上启用，因此暂不支持。
- 覆盖层固定 `dark = true`、`followOrientation = true`，`animateTrace = true` 并按 10 fps 推进描画。
- 设置由主应用经 libxposed service 写入框架的 remote preferences（`AodPrefsBridge`），息屏进程用 `getRemotePreferences("fourier_settings")` 读取。该接口在 hook 进程里是只读快照，`RemotePrefsView` 每 2 秒重读一次，因此阶段切换与歌词换行最多延迟 2 秒反映到息屏表盘；设置项在下次息屏 pause/resume 时生效。
- 数字字体由模块从自己的 APK 读出（息屏进程看不到模块的 assets），解压到宿主缓存后再交给 `Typeface.Builder`；读取失败时退回系统衬线，`adb logcat -s LSPosedFramework FaceFonts` 可以看到用的是哪一种（libxposed 把模块日志统一记在 `LSPosedFramework` 标签下，`FaceFonts` 是直接写 logcat 的）。

## 目录结构

```
app/src/main/java/com/fourierwatch/clock/
├── fourier/FourierMath.kt          字形采样、DFT、谐波模型
├── render/FourierClockRenderer.kt  排版、描画、笔尖与本轮链
├── render/FaceChrome.kt            网格、坐标轴、公式、频谱
├── render/FaceFonts.kt             内嵌数字字体（Tinos Bold）
├── render/ClockStyle.kt            墨色、明暗纸面与样式
├── settings/ClockSettings.kt       共享设置与明暗解析
├── pomodoro/                       番茄钟状态、闹钟、通知与开机恢复
├── lyrics/                         媒体会话监听、四源歌词查询与歌词锚点
├── FourierClockView.kt             可注入的纯 View 时钟
├── MainActivity.kt                 Compose 设置界面
├── ui/                             设计令牌、控件与各分区
├── ClockActivity.kt                全屏时钟
├── widget/                         桌面小组件、前台刷新服务
├── xposed/FourierAodModule.kt      息屏注入模块（AOD 场景、Activity 与 DreamService）
├── xposed/AodPrefsBridge.kt        应用进程到框架的设置镜像桥
├── aod/AodHosts.kt                 各 ROM 息屏宿主清单与检测
├── RootUtils.kt / SystemStatus.kt  Root、LSPosed 与息屏宿主状态检测
app/src/main/resources/META-INF/xposed/
├── module.prop                     minApiVersion/targetApiVersion=101
├── java_init.list                  模块入口类
└── scope.list                      各 ROM 息屏宿主包名
design/face-preview.html            无设备时的静态视觉核对草图
DESIGN.md                           概念、色板、字体与版式说明
```

## 排错

- **息屏没有出现覆盖层**：先看应用「息屏」分区的「息屏模块」一行——「尚未收到模块报告」说明模块没有进任何宿主进程，确认已在 LSPosed 中启用 Fourier Watch 并勾选本机全部宿主（ColorOS 16/17 为 `com.android.systemui` 与 `com.oplus.aod`，旧版 OxygenOS 为 `com.oneplus.aod`，MagicOS 为 `com.hihonor.aod`，HyperOS 为 `com.miui.aod`，One UI 为 `com.samsung.android.app.aodservice`），然后点「重启息屏」或重启手机；「已注入系统进程」但锁屏后仍无覆盖，再查日志。libxposed 把模块日志统一记在 `LSPosedFramework` 标签下，用 `adb logcat -s LSPosedFramework FaceFonts` 可以看到每个被注入的进程打印 `Loading into <包名>`，系统界面随后打印 `ColorOS AOD hooks installed (N)` 和 `AodData flag: mAodIsInShow, getInstance=true`——后一行说明「系统息屏时钟是否在显示」的标志已经找到，关闭系统息屏显示时覆盖层据此不挂载；若显示 `not found`，模块只能退回按面板状态判断。息屏画面出现时打印 `Attached overlay to com.oplus.systemui.aod.aodclock.off.AodRootLayout (display=…, aodShowing=…, stock=…)`，点亮屏幕时打印 `Removed overlay from …`。若只打印 `AOD root class not found`，说明这台机器的系统界面版本没有社区模块所用的那套息屏类，模块会退回 DreamService 路径。不同 ROM 版本的息屏进程结构可能不同；AOSP / Pixel 的无窗口 doze 不在支持范围内。
- **小组件不刷新**：确认已授予通知权限；前台服务需要保持运行；屏幕熄灭时小组件会暂停刷新以省电。ColorOS 可能在电池设置中限制后台活动，请为 Fourier Watch 允许自启动与后台运行。
- **番茄钟没有提醒**：确认已授予通知权限（Android 13+）。阶段切换本身由闹钟驱动，不依赖应用在前台；如果系统仍然延迟提醒，请关闭对 Fourier Watch 的电池优化。Android 12/12L 上若关闭了「闹钟和提醒」特殊权限，会退回非精确闹钟。
- **歌词不显示或停在「暂无同步歌词」**：确认已在「锁屏歌词」里授予通知使用权；确认播放器正在播放并发布了媒体会话（部分应用只在后台 / 锁屏时发布）。四个歌词源按 LRCLIB → 网易云 → QQ 音乐 → Apple Music 依次查询，冷门曲目可能都没有同步歌词，此时表盘显示「纯音乐」或「暂无同步歌词」。可用 `adb logcat -s FourierLyrics` 查看会话与查询日志。
- **歌词没有封面**：封面来自播放器发布的元数据（`METADATA_KEY_ALBUM_ART` / `ART`，或封面 URI）。部分播放器或本地文件不带封面，此时歌词纸面只排词句，不会留空框。
- **息屏表盘不显示番茄钟读数**：remote preferences 由应用进程推送，安装或更新后先打开一次应用，让 `AodPrefsBridge` 把设置镜像过去；用 `adb logcat -s AodPrefsBridge LSPosedFramework` 查看桥接与模块日志。
- **想临时关闭息屏覆盖**：在应用中关闭「在息屏显示中启用」即可，覆盖层会在 2 秒内自行移除，无需重启息屏进程；系统设置里关闭息屏显示后，覆盖层也不会再挂载。
- **卸载**：先在 LSPosed 中停用模块，再卸载应用，避免息屏进程加载不到模块。

## 已知限制

- 息屏注入针对 ColorOS 16/17 的息屏场景（`AodRootLayout`）与 Activity 结构实现，注入点取自社区 AOD 模块 AodNotify（在 OnePlus 15T / ColorOS 17 上验证过同一套 hook）；另按公开实现实验性适配 MagicOS、HyperOS、One UI 与旧版 OxygenOS；这些路径需要对应 ROM 的 root + LSPosed 才能验证，尚未全部实机确认；AOSP / Pixel 的 doze 是无窗口的 DreamService，暂不支持。
- 息屏面板的实际刷新率由系统的 LTPO / 省电策略决定：ColorOS 的息屏常态是 1 Hz，社区模块（AodNotify 等）也没有强制提高息屏刷新率的接口。覆盖层按 10 fps 请求描画，面板可能自行节流；可用 `settings put global fourier_aod_frame_ms 33` 提高请求节奏（更费电），用 `adb logcat -s FourierAodDraw` 查看实际帧间隔与面板状态。
- 小组件与全屏时钟的分钟刷新由前台服务 / View 定时器驱动，会有少量额外耗电。
- 番茄钟使用 `setAlarmClock`，部分系统会在状态栏显示闹钟图标；这是为了在 Doze 下仍能准时结束阶段。若精确闹钟权限不可用（Android 12/12L 的「闹钟和提醒」被关闭），会退回 `setAndAllowWhileIdle`，提醒可能被 Doze 延迟。
- 分钟与小时的数字使用内嵌的 Tinos Bold（Times New Roman 的开放同度量替代，SIL OFL），各设备字形一致；日期与小组件的「时」字仍用系统衬线，中文日期在不同 ROM 上可能略有差异。
- 时间使用设备本地时区。
- 歌词依赖播放器发布媒体会话、封面与各歌词源的匹配结果：LRCLIB、网易云、QQ 音乐与 Apple Music 都是公开但非官方的接口，可能被限流或改动；没有同步歌词的曲目只显示占位文本，没有封面的曲目只排词句；息屏进程不联网，联网查询只发生在应用进程。

## 许可

代码以 [MIT 许可证](LICENSE) 发布。内嵌的数字字体 Tinos Bold 以 SIL Open Font License 1.1 授权，见 `app/src/main/assets/fonts/OFL.txt`。
