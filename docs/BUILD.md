# 从源码构建 BT Relay

[使用说明](../README.md) · [English quick start](#english-quick-start) · [安全说明](../SECURITY.md)

## 环境

- 在项目根目录使用自带的 Gradle Wrapper。当前版本为 Gradle 9.5.0，发行包的 SHA-256 已固定在 `gradle/wrapper/gradle-wrapper.properties`。
- 使用与 Gradle 兼容的 JDK，设置 `JAVA_HOME`。本版在 JBR 25 上构建，Java 源码和字节码目标为 17。
- 设置 `ANDROID_HOME`，安装 Android SDK Platform 37 和 Build Tools 36.0.0。主应用最低支持 API 35，可选的 `probe` 需要 API 37。
- 首次构建需要联网下载 Gradle、Android 和 Kotlin 依赖。Xposed API 仅用于编译。无需连接手机、安装模块框架或提供真实网络和外设信息。

## 构建和测试

以下命令在 Linux 或 macOS 的项目根目录运行。Windows PowerShell 请将 `./gradlew` 换为 `.\gradlew.bat`。要复核特定发行版，先切换到对应标签，例如 `git switch --detach v2.3.1`。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
./gradlew :app:assembleDebug :probe:assembleDebug
```

| 输出 | 用途 |
| --- | --- |
| `app/build/outputs/apk/release/app-release-unsigned.apk` | 开启代码和资源压缩的未签名正式包 |
| `app/build/outputs/apk/debug/app-debug.apk` | 可直接测试的调试包，包名为 `com.blelay.debug` |
| `probe/build/outputs/apk/debug/probe-debug.apk` | 可选的 BLE 验证客户端 |
| `app/build/reports/tests/testDebugUnitTest/index.html` | 测试报告 |
| `app/build/reports/lint-results-release.html` | Android Lint 报告 |

如需运行 Android 环境和 Compose 界面测试，可单独启用 Robolectric。它会额外下载 Android 测试运行时，在 API 35 上使用合成数据生成截图，结果位于 `app/build/reports/ui/`。可通过 `BTRELAY_TEST_MAVEN` 指定本机 Maven 缓存目录。

```sh
./gradlew -PuiChecks=true :app:testDebugUnitTest --rerun-tasks
```

上述测试覆盖协议、连接和配置逻辑，以及可选的界面交互。系统蓝牙进程能否加载模块、实物 GATT 兼容性和锁屏后的网络可用性仍需在对应固件和硬件上测试。调试时只为一个版本启用模块。

## 签名和校验

发布自己的版本时，请使用自己的 Android 签名密钥。可用 Android Studio 的签名 APK 功能，或用 Android Build Tools 的 `zipalign`、`apksigner` 完成对齐、签名与校验。请在项目目录外保管签名材料。自行签名的包无法覆盖不同签名的正式安装，日常开发可用调试包。

验证从 [Releases](https://github.com/Mirer-1352/BT-Relay/releases) 下载的 APK 时，使用对应版本源码中的校验脚本。需要 Python 3.8+、上述 SDK 和 JDK。将 APK 和同名 `.sha256` 文件放在同一目录，以下示例假设它们位于项目根目录。

```sh
sha256sum -c BT-Relay-v2.3.1.apk.sha256
python3 tools/verify_release.py BT-Relay-v2.3.1.apk --version 2.3.1 --code 20301
```

Windows PowerShell 可以一次核对摘要和签名。

```powershell
$expected = ((Get-Content .\BT-Relay-v2.3.1.apk.sha256 -Raw) -split '\s+')[0]
python .\tools\verify_release.py .\BT-Relay-v2.3.1.apk --sha256 $expected
```

脚本检查正式签名证书指纹、对齐、应用名称、包名、版本、清单、模块入口、关键类及内置许可。证书指纹在 `tools/release-cert.sha256`。它只适用于本仓库发布的正式签名包。校验自己的构建可用 `apksigner verify --verbose --print-certs` 并与自己的证书核对。

## English quick start

Set `JAVA_HOME` and `ANDROID_HOME`. Install Android SDK 37 and Build Tools 36.0.0. Run `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` from the project root. Use `.\gradlew.bat` on Windows. Use `:app:assembleDebug` to install a separate debug build. The release APK is unsigned and needs your own signing key. The optional `-PuiChecks=true` test suite uses Robolectric and synthetic data.

To check an official download, use the matching source tag and run `python3 tools/verify_release.py BT-Relay-v2.3.1.apk --sha256 EXPECTED_SHA256`. The verifier checks the pinned public signing certificate and release contents without a network connection.
