# BT Relay

Use a Bluetooth Low Energy peripheral near one Android device from an app on another device over a LAN or VPN.

[Download APK](https://github.com/Mirer-1352/BT-Relay/releases/latest) · [中文说明](README.md) · [Build instructions](docs/BUILD.md) · [License](LICENSE)

The app currently has a Chinese interface. Install the same APK on both devices. The listener uses public BLE APIs. The simulator integrates with the system Bluetooth process and requires a compatible LSPosed setup. The minimum Android version is 15. System hooks target Android 17 and may vary by firmware.

1. Put the listener (监听端) close to the peripheral. Enable Bluetooth and location, allow Nearby devices, precise location while in use, and local network access where requested. Choose a private pairing code and tap 开始监听. No Root access is required here.
2. On the simulator (模拟端), enable BT Relay in LSPosed for **system Bluetooth only** (`com.android.bluetooth`). Restart the simulator when convenient to reload the module. Allow Bluetooth and network access.
3. Search the LAN or enter the listener's reachable IPv4 or VPN address. The default TCP port is `18267`. Select a local app and enter the code. No target application is preselected. An upgrade from 2.3.0 requires a fresh selection.
4. Request a scan, select a peripheral and wait for fresh advertisements. Use the selected app's normal BLE controls. The Bluetooth settings screen may omit BLE devices.
5. Disconnect the simulator to return the listener to standby. Stop the listener to revoke its current code. A new authenticated simulator can explicitly take over an existing session.

**Use only on trusted networks and with authorized peripherals.** A code holder who can reach the listener can scan its surroundings, select a peripheral and perform reads and writes. Writes can change the peripheral's state. Other scanning apps may see forwarded advertisements. Existing bonds and Bluetooth identity remain local to each device.

The connection uses mutual TLS 1.3 and J-PAKE pairing. The listener can run as a foreground service, but Android power management may suspend network access. The listener handles one simulator and one peripheral at a time. Classic Bluetooth audio is outside the scope of this project.

[Security and privacy](SECURITY.md) · [Third-party notices](NOTICE) · GPL-3.0-only
