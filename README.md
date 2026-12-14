<p align="center">
  <img src="design/icon.png" width="120" alt="Fourier Watch">
</p>

<h1 align="center">Fourier Watch - 傅里叶时钟</h1>

<p align="center">用 97 个旋转的圆, 写出此刻.</p>

<p align="center">
  <sub>An Android clock drawn with Fourier epicycles - with a ColorOS always-on-display takeover.</sub>
</p>

<p align="center">
  <a href="https://github.com/yzhao-iop/Fourier-Watch/actions/workflows/build.yml"><img src="https://github.com/yzhao-iop/Fourier-Watch/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/yzhao-iop/Fourier-Watch/releases"><img src="https://img.shields.io/github/v/release/yzhao-iop/Fourier-Watch" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="License"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
</p>

Fourier Watch 是一个把时间画出来的 Android 时钟. 每个数字被拆成 97 个旋转的圆, 笔尖沿它们的合成轨迹每分钟把分钟数字重描一遍 - 没有秒针, 画面每分钟只变一次. 它可以是全屏床头钟, 桌面小组件, 也可以通过 LSPosed 模块直接接管 ColorOS 的息屏显示.

## 特性

- **画出来的时间**: 97 个旋转的圆重建数字轮廓, 笔尖每分钟重描一遍, 旁边是这一分钟的真实谐波频谱.
- **两套纸面**: 暖白制图纸与纯黑息屏; 墨, 钴, 朱, 青四色, 深浅各一套色阶.
- **息屏接管**: Root + LSPosed 把表盘放进系统息屏画面, 不创建窗口; 系统关闭息屏显示时不会出现, 唤醒与指纹解锁前先移除.
- **桌面小组件**: 随明暗模式换纸, 按分钟刷新.
- **番茄钟**: 25 / 5 / 15 分钟循环, 倒计时收在频谱右上方的留白里.
- **锁屏歌词**: 读取播放器的媒体会话, 自动匹配并同步显示歌词.

## 截图

<p align="center">
  <img src="design/shot-face-dark.png" width="600" alt="息屏表盘 - 横屏">
  <br>
  <sub>息屏表盘 - 横屏</sub>
</p>

<p align="center">
  <img src="design/shot-app-preview.png" width="420" alt="应用设置与横屏版式">
  <br>
  <sub>应用设置与横屏版式</sub>
</p>

## 下载与安装

从 [Releases](https://github.com/yzhao-iop/Fourier-Watch/releases) 下载最新 APK, 或从 [Actions](https://github.com/yzhao-iop/Fourier-Watch/actions) 最近一次成功构建的 `fourier-watch-debug` 产物获取. 支持 Android 8.0 及以上.

**接管息屏**还需要 Root (KernelSU / Magisk) 与 LSPosed:

1. 在 LSPosed 中启用 Fourier Watch, 作用域勾选 "系统界面" 与 "息屏显示".
2. 回到应用点 "重启息屏", 或重启手机.
3. 在系统设置中开启息屏显示.

系统里关闭息屏显示后, 覆盖层不会挂载; 应用里的 "在息屏显示中启用" 可随时关闭.

## 使用

- **表盘**: 明暗跟随系统或固定, 墨色与笔尖光晕可调.
- **显示**: 时 / 分数字的描画, 本轮链, 24 小时制与防烧屏漂移分别开关.
- **全屏时钟**: 轻触退出, 适合当床头钟.
- **番茄钟**: 在应用里开始专注, 表盘上显示阶段与倒计时.
- **锁屏歌词**: 授予通知使用权后自动读取正在播放的歌.

## 原理

字形轮廓经 `PathMeasure` 等距采样 256 点, 做 DFT 后保留振幅最大的 97 个谐波, `z(t) = sum c_k * e^(i*2*pi*k*t)`. 绘制时每个谐波是一个旋转的圆, 笔尖沿它们的和走完整个轮廓 - 就是表盘上那串本轮链. 设计细节见 [DESIGN.md](DESIGN.md).

## 构建

需要 JDK 17 与 Android SDK Platform 36:

```bash
./gradlew :app:assembleDebug
```

产物在 `app/build/outputs/apk/debug/`. CI 在每次推送时构建 APK; 打 `v*` 标签会创建 Release 并附上 APK.

## 依赖

- AndroidX Core KTX 1.16.0, Activity Compose 1.10.1, Lifecycle Runtime KTX / Compose 2.9.0
- Jetpack Compose BOM 2025.05.00: UI, UI Graphics, Foundation, Material 3
- KotlinX Coroutines Android 1.10.2
- libxposed API 101.0.1 (compileOnly) 与 Service 101.0.0
- Tinos Bold (SIL Open Font License 1.1)
- 构建: AGP 8.11.1, Kotlin 2.1.21, Gradle 8.13, JDK 17

## 常见问题

<details>
<summary>息屏没有出现覆盖层</summary>

先看应用 "息屏" 分区的模块状态, 确认 LSPosed 已启用模块并勾选本机全部宿主 (ColorOS 16/17 为 "系统界面" 与 "息屏显示"), 再点 "重启息屏" 或重启手机. 仍无覆盖时, 用 `adb logcat -s LSPosedFramework` 查看 `ColorOS AOD hooks installed` 与 `Attached overlay` 日志.
</details>

<details>
<summary>息屏刷新率很低</summary>

ColorOS 的息屏面板常态是 1 Hz, 由系统的 LTPO / 省电策略决定, 社区模块也无法强制提高. 表盘按 10 fps 请求描画, 面板可能自行节流.
</details>

<details>
<summary>歌词不显示</summary>

确认已授予通知使用权, 且播放器发布了媒体会话. 冷门曲目可能在四个歌词源都没有同步歌词, 此时显示 "暂无同步歌词".
</details>

## 已知限制

- 息屏注入针对 ColorOS 16/17 (注入点取自社区模块 AodNotify), 其他 ROM 为实验性适配; AOSP / Pixel 的无窗口 doze 暂不支持.
- 歌词依赖播放器发布媒体会话与各歌词源的匹配结果, 四个源都是公开但非官方接口, 可能被限流或改动.

## 致谢

- [AodNotify](https://github.com/Makish003/AodNotify) 与 [coloros-aod](https://github.com/Flyfish233/coloros-aod): ColorOS 息屏注入点
- [libxposed](https://github.com/libxposed) 与 [LSPosed](https://github.com/LSPosed/LSPosed): 模块框架
- Tinos: SIL Open Font License 1.1

## 许可

[MIT](LICENSE)
