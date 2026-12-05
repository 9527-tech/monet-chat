# Monet Chat — Windows 原生客户端（WinUI 3）

Monet Chat 的 Windows 原生实现。只与 Web 1.4.3 共享 P2P、加密与消息协议，UI 是独立的 WinUI 3 / Windows 风格界面。

## 技术栈

- .NET 8，WinUI 3（Windows App SDK 1.8，自包含，无需 MSIX 打包）
- C# / XAML，Mica 背景
- `SIPSorcery` 10.0.21：纯托管 WebRTC 栈（ICE / DTLS / SCTP / DataChannel）
- 本地数据：`%LocalAppData%\MonetChat\`（`identity.json`、`settings.json`、`store.json`、`files\`、`monet.log`）

## 已验证（与 Web 1.4.3 互通）

- 原生身份：P-256 ECDSA + ECDH，Web 端 `verifyProfile` 通过
- WebSocket 信令、房间加入 / 邀请码
- WebRTC DataChannel 建立与断线重连（指数退避，重新发起 offer）
- E2EE 文本双向，送达回执
- 文件双向：Web → Windows（接收 → 打开）、Windows → Web（Web 端显示下载完成）
- 文件卡片、图片显示、语音/通话记录卡片

## 未完成

- 语音消息录制与播放
- 音视频通话（当前收到通话邀请会自动拒绝）
- 扫码（无摄像头封装）
- 安装包 / 签名

## 协议单元测试

`Tests\MonetChat.Tests.csproj`（xunit）直接编译 `Core\*.cs` 里的身份、加密、存储、信令代码，并用 Web 1.4.3 生成的固定向量做跨实现比对：

- 向量生成：`node scripts/gen-native-vectors.mjs`（用 Web 的 `src/crypto.js` 生成 Alice/Bob 身份、会话密钥、密文 → `Tests\vectors.json`）
- 运行：`npm run test:native` 或 `dotnet test native-windows/Tests/MonetChat.Tests.csproj`
- 覆盖：Web 身份签名在本机验证通过 / 篡改被拒 / 公钥格式一致 / 双向会话密钥与 Web 一致 / 本机解开 Web 密文 / AES-GCM 篡改检测 / base64url 一致 / raw↔DER 签名转换

## 构建

```powershell
dotnet build MonetChat.csproj -c Release -r win-x64
# 输出：bin\Release\net8.0-windows10.0.19041.0\win-x64\MonetChat.exe
```

需要 .NET 8 SDK。首次构建会从 nuget.org 还原 Windows App SDK 与 SIPSorcery。

命令行参数：`--join <邀请码>`（或带 `?join=` 的链接）自动加入对话；`--sendfile <路径>` 自动发送文件（用于自动化测试）。

## 设置

首次启动在「设置」里填写服务器地址（默认 `http://127.0.0.1:4177`）和 TURN（可选）。
