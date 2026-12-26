<div align="left">
  <img src="LOGO.png" alt="PhoneMic Logo" width="180"/>
</div>

# PhoneMic-Windows

用 Android 手机给 Windows 电脑输入文字、传文件，或把手机当作触控板和遥控键盘。Windows 桌面端采用 .NET 10 WPF，Android 客户端采用 Kotlin 和 Jetpack Compose。

> 本项目基于 [franj/PhoneMic](https://github.com/franj/PhoneMic)（Apache 2.0 许可证）进行原生重构与扩展，完全保留端到端加密（E2EE）通信协议并兼容手机浏览器网页端，原 Python/PySide6 实现已移除以保持仓库精简。

---

## 应用截图

### Windows 桌面端

| 连接总览 · 浅色模式 | 对话历史 · 深色模式 |
| :---: | :---: |
| [![设置连接方式、认证方式和文字上屏方式，查看配对二维码](docs/screenshots/windows-overview.png)](docs/screenshots/windows-overview.png) | [![搜索和复制最近收到的语音、图片与命令记录](docs/screenshots/windows-history.png)](docs/screenshots/windows-history.png) |

### Android 客户端

| 文件与图片 | 快捷键盘 | 鼠标摇杆 |
| :---: | :---: | :---: |
| [![发送文件到电脑或将图片复制到电脑剪贴板](docs/screenshots/android-files.png)](docs/screenshots/android-files.png) | [![使用组合键、方向键和翻页键遥控电脑](docs/screenshots/android-keyboard.png)](docs/screenshots/android-keyboard.png) | [![移动鼠标指针、拖拽和滚动页面](docs/screenshots/android-joystick.png)](docs/screenshots/android-joystick.png) |

点击截图可查看原图。图中的地址、二维码和历史记录仅用于演示。配对时，请扫描自己电脑上「连接总览」里的二维码。

---

## 核心特性

- **极速原生 Windows 桌面端（`windows/`）**
  - 基于 C# / .NET 10 原生 WPF，**零浏览器内核、零第三方 NuGet 依赖**，单文件 `PhoneMic.exe` 仅 ~1.2 MB。
  - 无标题栏双栏界面，支持深浅色主题和托盘常驻。拖动左上角的 PhoneMic 标志或顶部空白区域可移动窗口，双击可最大化或还原。右上角依次是最小化、最大化／还原和关闭按钮。
  - **对话历史防丢字**：自动保存最近 200 条手机发来的文本与文件记录，支持搜索、局部划选与一键复制；遇到管理员窗口权限拦截时自动将文字保留到剪贴板并给出系统通知。
- **轻量化原生 Android 客户端（`android/`）**
  - 基于 Kotlin + Jetpack Compose Material 3，纯 Kotlin NaCl 密码学 + MessagePack（零 JNA / 零 GMS），Release APK 约 2.3 MB，冷启动 ~150 ms。
  - 支持局域网 UDP 自动发现与持久化身份密钥无感重连、语音输入自动发送、五大遥控面板（快捷键 / 文件与图片 / 触控板 / 鼠标摇杆 / 双向设置）及 Android 系统分享直传。
- **全程端到端加密（E2EE）**
  - `X25519` + `XChaCha20-Poly1305` / `XSalsa20-Poly1305`，支持手动审批（TOFU）、局域网自动认证、扫码认证及 Cloudflare 隧道。协议详见 [docs/wire-protocol.md](docs/wire-protocol.md) 与 [docs/crypto-design.md](docs/crypto-design.md)。

---

## 目录结构

```text
PhoneMic-Windows/
├── windows/   # .NET 10 原生 Windows 桌面端源码
├── android/   # Kotlin + Jetpack Compose 原生 Android 客户端源码
├── docs/      # 应用截图、通信协议与端到端加密设计文档
├── LICENSE    # Apache 2.0 许可证
└── NOTICE.txt # 第三方组件与上游致谢声明
```

---

## 构建方式

### 1. Windows 桌面端（单文件 `.exe`）

需要 [.NET 10 SDK](https://dotnet.microsoft.com/)（Windows）：

```powershell
dotnet publish .\windows\PhoneMic.Desktop\PhoneMic.Desktop.csproj -c Release -r win-x64 --no-self-contained -p:PublishSingleFile=true -p:DebugType=None -p:DebugSymbols=false -o .\dist
```

构建完成后直接双击 `dist\PhoneMic.exe` 运行（配置文件存储在 `%LOCALAPPDATA%\PhoneMic\config\`）。

### 2. Android 客户端（Release APK）

需要 JDK 17 与 Android SDK（`platforms;android-35`）：

```powershell
cd android
.\gradlew.bat assembleRelease
```

输出文件：`android\app\build\outputs\apk\release\app-release.apk`。

---

## 许可证与致谢

本项目采用 **Apache 2.0** 许可证（见 [LICENSE](LICENSE)）。上游致谢与第三方依赖声明见 [NOTICE.txt](NOTICE.txt)。
