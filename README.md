# BT Relay

通过局域网或 VPN，把一台 Android 设备附近的 BLE 外设接入另一台 Android 设备上的指定应用。

[下载正式 APK](https://github.com/Mirer-1352/BT-Relay/releases/latest) · [English](README.en.md) · [构建与验证](docs/BUILD.md) · [GPL-3.0](LICENSE)

**监听端** 放在外设旁，负责扫描和实际蓝牙连接。**模拟端** 运行目标应用，通过系统蓝牙模块接收所选外设的广播、发起 GATT 连接和读写。两端安装同一份 APK。日常使用无需电脑、USB 或中转服务器。

<p align="center">
  <img width="30%" src="docs/images/setup.png" alt="模拟端首次启动，目标应用未选择">
  <img width="30%" src="docs/images/discovery.png" alt="远程扫描演示外设">
  <img width="30%" src="docs/images/connected.png" alt="示例应用连接后查看数据收发状态">
</p>


## 设备要求

| 角色 | 要求 |
| --- | --- |
| 监听端 | Android 15 及以上，支持 BLE。使用 Android 公开接口，无需 Root 或模块框架。 |
| 模拟端 | Android 15 及以上，可在系统蓝牙进程中加载 LSPosed 模块。系统接口适配以 Android 17 为主，其他固件需单独验证。 |
| 网络 | 两端 IPv4 可互通。支持同一局域网或 Tailscale 等可路由到监听端的 VPN。默认 TCP 端口 `18267`。 |

## 第一次使用

1. 两端都安装 [Releases](https://github.com/Mirer-1352/BT-Relay/releases) 中的正式 APK。仅在模拟端启用 BT Relay 模块，作用域只选系统「蓝牙」`com.android.bluetooth`。无需给目标应用、系统设置或监听端加载模块。首次启用或升级后，请在方便时重启模拟端，让系统蓝牙加载新模块。
2. 两端开启蓝牙，允许附近设备和系统提示的局域网访问。建议允许通知，以便查看状态或一键停止。监听端还需开启定位开关，授权使用期间的精确位置，以获取完整的扫描结果。应用不读取定位坐标。
3. **监听端** 设置 8–32 位配对码，支持英文字母、数字和半角符号，区分大小写。也可随机生成 10 位数字。记下配对码和连接地址，点「开始监听」。此时可锁屏，暂不扫描。
4. **模拟端** 点「局域网搜索」，或输入监听端的 IPv4 地址，可附端口。异地使用时填写 VPN 地址。选择使用蓝牙的应用，填入配对码并连接。可按名称搜索已安装应用，或输入完整包名。配对无需在监听端再次确认。
5. 点「扫描监听端附近的设备」，可按名称、MAC 或服务 UUID 筛选。点选一台设备，收到新广播后在目标应用中正常扫描、连接，查看读写和通知计数。部分 BLE 外设不会出现在系统蓝牙设置列表里。

从 2.3.0 正式版升级时可覆盖安装。首次升级后请在模拟端重新选择目标应用。后续只在本机记住你主动选择的应用。


## 开发与许可

源码使用 Kotlin 和 Jetpack Compose。`app` 包含前台服务、网络协议、公开 BLE 客户端、系统蓝牙模块和界面。`probe` 是可选的独立验证客户端，日常使用无需安装。

BT Relay 根据 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）发布。第三方组件保留各自的许可，参见 [NOTICE](NOTICE)。正式版本的源代码可从对应的 Git 标签取得。
