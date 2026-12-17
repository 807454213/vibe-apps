# WeChat OpenSDK for Android

Dependency: `com.tencent.mm.opensdk:wechat-sdk-android:6.8.40`.

Publisher: Tencent Wechat, Inc. Project: https://open.weixin.qq.com/ .

The Maven Central publisher POM declares Apache License, Version 2.0:
https://central.sonatype.com/artifact/com.tencent.mm.opensdk/wechat-sdk-android/6.8.40

License text: https://www.apache.org/licenses/LICENSE-2.0.txt . The existing
`third-party/gradle/LICENSE` includes the same Apache License, Version 2.0 text.

The SDK is initialized only for user-confirmed payment or an enabled payment
return, after the unified service consent. A build without a WeChat AppID disables
the exported callback component. Commercial platform permission and the real
merchant/AppID/package/signature binding remain separate requirements.
