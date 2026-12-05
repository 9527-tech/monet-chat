# Monet Chat · Native Android (2.0.0-native alpha)

原生 Android 客户端：Kotlin + Jetpack Compose + Material 3。只与 Web 1.4.3 共享
P2P、加密与消息协议，UI 完全原生。

## 已实现 / 已验证（与 Web 1.4.3 互通）

- Material 3 界面：消息列表、会话/朋友分段、搜索、设置；Android 12+ 系统壁纸 Monet 取色，旧系统暖色 fallback
- 原生身份：P-256 ECDSA + ECDH（与 Web 兼容），SQLite 本地库
- WebSocket 信令（`wss://<host>/ws?id=<40hex>&p=<base64url(profile)>`）、WebRTC DataChannel、E2EE（ECDH + HKDF-SHA256 + AES-256-GCM）
- 文本、图片、文件双向（文件需要接收方点击「接收」后传输，与 Web 一致），文件卡片可打开
- 语音消息：录音（WebM/Opus，备用 MP4/AAC）、传输、播放
- 1:1 语音 / 视频通话（复用 Web 的 `{t:'call'…}` 协议），来电通知、静音、扬声器、切换摄像头、通话记录
- Material 3 扫码页（zxing-android-embedded）：扫描邀请二维码自动加入
- 后台保活、TURN 设置、断线自动重连、离线消息排队上线重发

## 未完成

- 群聊专用 UI、屏幕共享、Wallpaper/主题更多选项
- 正式签名发布包（`release/` 下的 alpha APK 为 debug 签名，请勿当正式包发布）

## 构建

```powershell
$env:JAVA_HOME='<jdk21 path>'
$env:ANDROID_HOME='<android-sdk path>'
.\gradlew.bat :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- 包名 `com.monet.chat`（debug 变体 `com.monet.chat.debug`），minSdk 26 / target 35
- Release 签名读取 `app/keystore.properties`（已 gitignore，不要提交 `*.jks`）：

```properties
storeFile=monet-release.jks
storePassword=...
keyAlias=monet
keyPassword=...
```

- 单元测试：`.\gradlew.bat :app:testDebugUnitTest --no-daemon`

## 联调

- Web 服务：`node server.mjs`（根目录），模拟器访问宿主机用 `http://10.0.2.2:<port>`
- 正式使用时请在设置中填写自己的 TURN 服务，不要使用测试账号
