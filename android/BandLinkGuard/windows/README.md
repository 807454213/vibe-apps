# 腕讯 Windows 通知转发工具

将电脑上的新通知转发到 [腕讯 Android 端](https://github.com/807454213/vibe-apps/releases/tag/bandlinkguard-v1.3)。需要 Windows PowerShell 5.1、Python 3.14 和已加入 PATH 的 Android Platform Tools。仅在信任的电脑上授权 USB 调试和通知读取。转发内容可能包含验证码等私人信息。

### 局域网配对

安装腕讯调试版，手机通过 USB 连接并授权电脑。将下面的 IPv4 占位符替换为电脑的局域网地址。在源码的 windows 目录或压缩包的 BandLinkGuard 目录执行以下命令。

```powershell
py -3.14 -m pip install cryptography psutil
py -3.14 ./lan_bridge.py pair --host <电脑IPv4> --adb (Get-Command adb).Source
py -3.14 ./lan_bridge.py serve
```

在手机上重新打开腕讯，允许通知，开启「接收局域网通知」并启动静默服务。连接成功后可拔掉数据线。保持电脑转发进程运行。证书和配对资料存储在 %LOCALAPPDATA%\BandLinkGuard\lan，请勿分享。更换网络时会自动尝试重新连接。

另开 PowerShell 运行测试通知。

```powershell
powershell.exe -NoProfile -STA -File .\Test-LanToast.ps1
```

### USB 单次测试

```powershell
powershell.exe -NoProfile -STA -File .\Forward-WindowsToast.ps1 -Test -AdbPath (Get-Command adb).Source
```

本地网络切换测试可通过 `py -3.14 -B ./test_lan_handoff.py` 运行。
