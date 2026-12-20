# Sip Android 阅读基础版

这是与 Sip 桌面端同仓库的独立 Android 客户端（Android 8.0+）。支持添加 HTTPS RSS / Atom 订阅、从系统文件选择器导入 OPML、刷新列表和在浏览器打开原文；订阅地址仅保存在设备本地。网络获取在后台线程执行，单个源失败不会中断其他订阅。

当前版本尚未接入桌面端的 SQLite 数据、账号、书架、AI、音视频和跨设备同步；不宣称与桌面端功能等价。HTTP 明文订阅源暂不支持。此项目遵循仓库根目录的 AGPL-3.0-only 许可。

使用 JDK 17、Android SDK 35 和 Gradle 8.10.2，在仓库根目录运行 `gradle -p android assembleDebug`。APK 位于 `android/app/build/outputs/apk/debug/app-debug.apk`。fork 的 `Android reader` GitHub Actions 工作流也会上传可下载的 debug APK；debug 签名仅供测试安装，正式发布须配置自己的签名密钥。

仓库主页的下载入口指向 `android/download/sip-android-reader-0.1.0-debug.apk`，这是 CI 成功构建的 0.1.0 测试包快照。后续更新 Android 客户端时须重新构建、替换该文件并核对主页的 SHA-256，避免下载入口指向旧版本。
