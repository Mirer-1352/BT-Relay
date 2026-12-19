# 安全与隐私

## 使用边界

- 只在自己管理的局域网或受访问控制的 VPN 中开启监听。检查网络中的设备访问权限，避免将监听端口映射到公网。
- 配对码授予扫描、选择外设、读写和接管会话的能力。请使用每次独立的随机码，通过可信渠道分享。发现误授权时，立即在监听端点「停止监听」，再次启动时更换配对码。仅断开模拟端会让监听端回到待机。
- 模拟端的模块运行在系统蓝牙进程中，只为系统蓝牙启用。其他具备扫描权限的应用可能看到转发的广播。选中的目标应用可以通过中继读写外设。同一应用中的多个功能可能共享调用身份。请谨慎选择。
- 读写可能改变实物状态。请先用自己有权操作、允许中断的非关键外设测试。系统版本、模块框架或固件更新后需要重新检查兼容性。

## 数据和信任

连接使用双向 TLS 1.3。双方使用本机生成的自签名证书。配对阶段使用 J-PAKE，将双方公钥身份与配对过程关联，认证通过后才能请求远程扫描和读写。Android Lint 对自定义 `X509TrustManager` 给出警告。相关代码见 [PeerIdentity](app/src/main/kotlin/com/blelay/protocol/PeerIdentity.kt)、[Pairing](app/src/main/kotlin/com/blelay/protocol/Pairing.kt) 和 [ScanLink](app/src/main/kotlin/com/blelay/protocol/ScanLink.kt)。

监听时可能向局域网发布服务信息。请求扫描后，已配对的模拟端会收到附近外设的标识及部分广播信息。选定后，双方交换该外设的新广播和 GATT 数据。模拟端会在本机保留近期连接地址及主动选择的目标应用。监听端为进程恢复保存加密的会话配置，正常停止监听时清除。诊断材料和截图仍可能包含可识别的信息。

## 报告问题

普通兼容性问题可在 [Issues](https://github.com/Mirer-1352/BT-Relay/issues) 报告。建议提供版本号、两端 Android API 级别、所处步骤、是否能够复现以及使用合成数据能复现的最短流程。

请勿发布真实网络地址、主机名、蓝牙地址、设备名、应用列表、配对码、原始广播、读写内容、完整日志、签名材料或未经检查的截图。涉及漏洞时，请先通过可用的私密渠道联系维护者。若没有私密渠道，可仅在公开问题中请求联系方式，保留敏感细节。

## Reporting in English

Use a trusted network and share the code only with authorized operators. A paired simulator can perform writes or take over an existing session. Stop the listener to revoke access. Use synthetic data for public issues. For a sensitive security report, arrange a private channel with the maintainer before sharing details.
