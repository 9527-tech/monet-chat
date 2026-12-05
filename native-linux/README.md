# Monet Chat — Linux 原生客户端（GTK4 / libadwaita，alpha）

C# (.NET 8) + [GirCore](https://gircore.github.io/) GTK4 / libadwaita 绑定，点对点加密聊天，与 Web 1.4.3、原生 Android、原生 Windows 互通。

> 状态：**alpha，代码与 Windows 客户端共用协议层**。协议层（身份、ECDH/HKDF、信令、WebRTC 数据通道、文件传输）已在 Windows 客户端与 Web 1.4.3 双向验证；Linux 端界面在 GitHub Actions（ubuntu-latest + xvfb）做冒烟测试（见 `.github/workflows/native-linux.yml`）。尚未在真实 Linux 桌面上做人工交互测试。

## 功能
- 原生身份：P-256 ECDSA 签名 + ECDH，与 Web 1.4.3 / Android / Windows 兼容
- WebSocket 信令、WebRTC DataChannel（SIPSorcery 纯托管实现，无原生 WebRTC 库）
- E2EE 文本（AES-256-GCM，HKDF-SHA256），双向
- 文件传输（`monet-file` 分片协议，48KB 加密分片，接收方点击「接收」后发送）
- 聊天列表、消息气泡、未读/在线状态、Toast、邀请链接复制
- 设置：昵称/简介、服务器、TURN（请填写你自己的 TURN，不内置测试账号）
- 命令行：`--join CODE` 或 URL `?join=CODE` 自动加入房间

## 构建
需要 .NET 8 SDK、GTK4 与 libadwaita 开发包：
```bash
sudo apt-get install -y libgtk-4-dev libadwaita-1-dev
dotnet build native-linux/MonetChat.Gtk.csproj -c Release
dotnet native-linux/bin/Release/net8.0/MonetChat.dll
```
项目通过 `<Compile Include="..\native-windows\Core\**\*.cs">` 直接复用 `native-windows/Core` 下的协议代码，无需复制。

## 冒烟测试
```bash
dotnet native-linux/bin/Release/net8.0/MonetChat.dll --smoke-test --headless  # 无显示：身份/签名/E2EE 往返
xvfb-run -a dotnet native-linux/bin/Release/net8.0/MonetChat.dll --smoke-test  # 虚拟显示：开窗 4 秒后退出
```
日志：`~/.local/share/MonetChat/monet.log`；数据：`~/.local/share/MonetChat/{identity.json,settings.json,store.json}`。

## 未实现（相对 Web 1.4.3）
- 音视频通话、语音消息、图片预览仅基础显示、扫码、屏幕共享
- 多窗口、深色模式跟随（依赖系统 libadwaita 样式）
