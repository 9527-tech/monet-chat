# Windows 安装包（MSIX）与签名说明

Monet Chat 的 Windows 客户端有两种交付方式：

| 方式 | 产物 | 适用 | 运行依赖 |
|---|---|---|---|
| 便携版（免安装） | `MonetChat-<ver>-win64-portable.zip`，解压运行 `MonetChat.exe` | 普通用户最快路径；不需要证书 | 无（自包含 Windows App SDK + .NET 8） |
| MSIX 安装包 | `MonetChat_<ver>_x64.msix` | 需要 Start 菜单条目、按用户安装、干净卸载 | 安装前必须信任签名证书 |

## 1. 便携版

```powershell
dotnet build MonetChat.csproj -c Release -r win-x64
# 输出：bin\Release\net8.0-windows10.0.19041.0\win-x64\
# 把整个目录压缩成 zip 即可（exe 依赖同目录的 dll / 资源 / Assets）
```

## 2. MSIX 打包

`Package.appxmanifest` 固定使用 `Publisher="CN=Monet Chat"`，签名证书的主题（Subject）必须与之一致，否则部署失败。打包命令（在 `native-windows` 目录）：

```powershell
dotnet build MonetChat.csproj -c Release -r win-x64 `
  -p:WindowsPackageType=MSIX -p:EnableMsixTooling=true `
  -p:AppxPackageDir=..\AppPackages\ -p:GenerateAppxPackageOnBuild=true -p:AppxBundle=Never `
  -p:PackageCertificateKeyFile=<证书.pfx> "-p:PackageCertificatePassword=<密码>"
# 输出：..\AppPackages\MonetChat_<version>_x64_Test\MonetChat_<version>_x64.msix
```

构建会自动调用 Windows SDK 的 `makeappx.exe` 打包并用 `signtool.exe` 签名。版本号取自 `Package.appxmanifest` 的 `Identity/Version`（四段数字），发布新版本时同时修改它。

`MonetChat.csproj` 默认 `WindowsPackageType=None`（便携版），MSIX 只在命令行传入属性时启用，所以正常 `dotnet build` 不会产出安装包。

## 3. 签名证书

- **正式发布**：向 CA（DigiCert、Sectigo、SSL.com 等）购买代码签名证书，证书主题必须是 `CN=Monet Chat`（或改 `Package.appxmanifest` 里的 Publisher 与证书一致）。用户机器天然信任 CA 根，双击即可安装。
- **内部测试**：自签名证书即可，但用户机器必须先信任它：

```powershell
# 生成（只需一次；pfx 和密码要保密，不要提交进仓库）
$cert = New-SelfSignedCertificate -Type CodeSigningCert -Subject "CN=Monet Chat" `
  -CertStoreLocation Cert:\CurrentUser\My -KeyExportPolicy Exportable -HashAlgorithm SHA256 -NotAfter (Get-Date).AddYears(3)
$cert | Export-PfxFile -FilePath monet-chat.pfx -Password (Read-Host -AsSecureString)
$cert | Export-Certificate -FilePath monet-chat.cer
```

安装自签名 MSIX 的机器上，先导入 `monet-chat.cer`：

```powershell
Import-Certificate .\monet-chat.cer -CertStoreLocation Cert:\CurrentUser\TrustedPeople
Import-Certificate .\monet-chat.cer -CertStoreLocation Cert:\CurrentUser\Root   # 会弹出系统确认框，需手动点"是"
Add-AppxPackage .\MonetChat_2.0.0.0_x64.msix
```

只导入到 TrustedPeople 不够——部署时仍会报 `0x800B0109 根证书必须是受信任的证书`，这就是 Root 导入那一步必须存在的原因（Root 导入需要一次交互确认，无法脚本静默完成）。

安装后：开始菜单出现 "Monet Chat"，卸载走 设置 → 应用，数据保存在 `%LocalAppData%\Packages\MonetChat.Native_qwerty...\`，与便携版的 `%LocalAppData%\MonetChat\` 互不共享。

## 4. 已验证 / 未验证

- 已验证：本机 `dotnet build` 产出 `MonetChat_2.0.0.0_x64.msix`（约 94 MB），`signtool verify` 显示签名者 `Monet Chat`，仅因自签名根未受信任而报链终止。
- 未验证：本机没有交互式桌面可以确认 Root 证书信任，所以 **MSIX 的实际安装与启动尚未在真机验证**；请按第 3 节步骤在一台 Windows 10/11 上安装一次并确认能启动、能加入对话。
