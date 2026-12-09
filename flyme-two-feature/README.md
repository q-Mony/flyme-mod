# Flyme 双功能模块

独立应用包名为 `dev.flyme.twowindows`。模块设置提供两个独立开关，可启用最多六个 Flyme 小窗，以及小米风格的堆叠多任务。1.1.6 将全部 Hook 迁移到 Kotlin，保留 Rust 几何计算，并修复了从桌面进入多任务时重复播放卡片入场动画的问题。

## 安装与启用

适配设备为魅族 20 Pro，系统版本为 Android 16、Flyme 12.7.0.0.A，使用 KernelSU 与 Vector 2.2（3080）。

1. 在 KernelSU 管理器中安装模块 ZIP，然后重启。模块会在开机后安装设置 APK。
2. 在 Vector 中启用「Flyme 双功能模块」，选中 `system`、`com.meizu.flyme.launcher` 和 `com.flyme.systemuitools` 三个作用域，再重启一次。
3. 打开「Flyme 双功能模块」，分别开启所需功能。

如重新构建的调试 APK 使用了不同的签名，Android 会拒绝覆盖安装。需要保留设置时，请沿用当前安装包的签名。

## 构建与打包

使用 macOS 或 Linux、JDK 21、Python 3、Android SDK 37、NDK `24.0.8215888`、CMake `3.22.1` 和 Rust。APK 架构为 `arm64-v8a`。将 SDK 路径配置为 `ANDROID_HOME`，或写入本目录 `local.properties` 的 `sdk.dir`。

从仓库根目录运行：

```sh
cd flyme-two-feature
rustup target add aarch64-linux-android
./gradlew :app:assembleDebug
python3 build-release.py
```

ZIP 输出在 `dist/`。动画原始参数及关键实现差异见[小米「优雅」档参数与魅族适配](docs/elegant-animation.md)。
