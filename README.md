# Vibe Apps

Android 应用合集。每个项目可独立构建，点击项目名查看使用说明。

| 应用 | 功能 | 最低系统 | 下载 |
| --- | --- | --- | --- |
| [清屏](android/qingping) | 识别并跳过部分应用的开屏广告 | Android 8 | [1.5.1](https://github.com/807454213/vibe-apps/releases/tag/qingping-v1.5.1) |
| [红果跳过助手](android/hongguo-skip) | 识别倒计时结束后的上滑提示 | Android 7 | [1.2.1](https://github.com/807454213/vibe-apps/releases/tag/hongguo-skip-v1.2.1) |
| [腕讯](android/BandLinkGuard) | 手环距离预警与电脑通知转发 | Android 12 | [1.3](https://github.com/807454213/vibe-apps/releases/tag/bandlinkguard-v1.3) |
| [小句](android/xiaoju) | 根据选中的聊天截图生成回复建议 | Android 14 · ARM64 | [1.8.0-rc6 预发布](https://github.com/807454213/vibe-apps/releases/tag/xiaoju-v1.8.0-rc6) |

小句使用原发布证书签名，未配置公网后台和支付。使用个人模型时，选中的截图会发往配置的模型服务。

其余三个 APK 使用 Android 调试签名，供测试使用。清屏和红果跳过助手依赖无障碍服务，请阅读对应项目说明后决定是否授权。腕讯按蓝牙名称匹配唯一已配对的小米手环 10，公开版尚未经过真机复测。

[Windows 通知转发工具](android/BandLinkGuard/windows)与腕讯一起发布。
