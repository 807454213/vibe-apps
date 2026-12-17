# rc6 隔离真机恢复验证

2026-10-30。客户端 1.8.0-rc6 / versionCode 29，后台 1.8.0-rc5 mock。本次在小米 14（Android 16）实际执行成功，未连接真实模型、商户或聊天。原用户应用的数据、模型选择和已有剪贴板保留。

## 构建及安装

在源码根目录使用 JDK 17、Android SDK 和项目 Gradle Wrapper。单独构建测试包：

```powershell
./gradlew.bat assembleDebug assembleDebugAndroidTest -PreplyDeviceQa=true
```

此属性仅让 Debug 应用改用 `local.reply.assistant.qa` /「小句验证」，测试包为 `local.reply.assistant.qa.test`。默认服务必须是 `http://127.0.0.1:8765`，AppID 必须为空；不要传入真实服务配置。测试源代码不进入普通客户端。普通交付包必须重新在不传该属性的情况下构建，核对原包名和标签。

设备须已授权 USB 调试且解锁。确认已有验证包不含需要保留的数据；若已安装并使用过验证包，测试会因非初始同意状态而拒绝运行，可卸载这两只验证包后重新安装。禁止清除或卸载原 `local.reply.assistant`。

```powershell
adb -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <设备序列号> install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

小米设备可能出现约 10 秒的 USB 安装提示，应只确认眼前正确应用的本次安装；不要修改全局安全设置或自动拒绝选项。未完成安装时不启动驱动。

## 执行

另一个终端启动本地服务，固定使用 mock；启动脚本会检查已有服务版本，若端口已运行其他配置，应先按原启动方式妥善停止它。测试会在本地数据库中创建独立随机合成账号并在正常结束时注销，不读取其他账号。

```powershell
$env:REPLY_MODEL_MODE='mock'
$env:REPLY_ALLOW_REAL_MODEL='0'
./tools/Start-LocalService.ps1 -PhoneBridge -Serial <设备序列号>
```

在另一终端调用有界主机驱动，报告必须使用尚不存在的新路径：

```powershell
python tools/verify_device_flow.py --adb <adb绝对路径> --serial <设备序列号> --report <新报告绝对路径.json>
```

驱动先核对安装的精确测试组件，最多等待 120 秒，超时只强停验证包并结束自己的 ADB 进程。Runner 再核对 QA 包名、Debug、回环地址、空 AppID、解锁和初始状态；先进入自己的公开首页，再启动私有账号页面，避免后台启动被系统中止。`UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES` 保留原无障碍服务，读取的应用视图只来自验证进程。

报告仅包含固定阶段、真假结果或异常类型，不输出账号密码、会话和恢复码。合成恢复码仅在测试内存和受保护弹窗短暂出现。进程被强制终止时不能保证注销已运行；应核对报告的 `synthetic_account_deleted`，不能据超时报告声称清理成功。

结束后卸载 `local.reply.assistant.qa.test` 和 `local.reply.assistant.qa`，回到原小句。若本地服务原先已运行则保留原运行状态。

## 本次结果及范围

- 免模型配置取得 10 次试用；注册后生成三条合成建议，余额为 9；恢复后原账号和 9 次额度保留。
- 新恢复码替换旧码，输入框清空；旧会话返回 401，旧密码和旧恢复码均被拒绝，新密码可登录。
- 实际窗口的凭证、注册恢复码、恢复后恢复码和注销密码弹窗均包含 `FLAG_SECURE`。该结果检查系统窗口标志，不代表已穷尽所有厂商截屏/录屏行为。
- 本次系统剪贴板已有内容，测试只检查是否存在，未读取或覆盖，复制分支明确跳过。不能将它记为真机复制验收通过。
- 合成账号已注销，两只验证包已卸载；原小句更新为 rc6，首页仍显示「个人模型已配置」。

测试通过原生控件回调及真实本地 HTTP 驱动流程，没有覆盖全部物理触摸、键盘、无障碍组合或其他机型。真实微信付款、退款到账、付费订单页、真实模型质量/成本和公网部署均尚未验证。此次发现并修复的是凭证弹窗的独立窗口防截屏标志，不涉及用户 QQ/微信消息操作。
