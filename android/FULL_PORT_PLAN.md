# Sip Android 完整功能移植路线

目标：以 Windows 桌面版现有功能、数据模型与操作结果为基准，交付手机上可用的同等能力。`FEATURE_PARITY.md` 是逐项验收记录；开发版 APK 和编译通过都不代表完成。

## 当前架构进展与剩余阻塞

- **共享内核 `ext/sip-core` + `ext/sip-android-jni`（已打通并持续扩展）**：
  - 已抽出跨平台领域模型与 SQLite 存储引擎 `SipStore`，桌面 `sip-native` 与 Android 共用 `PersonalFeed`、`QiaomuSource`、`RssArticle`、`BookItem`、`BookBookmark`、`HighlightItem`、FSRS-5 调度、OPML 分组解析/导出、离线英汉 SQLite 词典（`en.sqlite.gz` 词形还原 + 音标 + 考纲标签）、纯 Rust 网页正文抽取（`dom_smoothie` Readability + 站点特化提取 + Obsidian Markdown 归档）、跨模态学习心跳统计（`study_pulse`）以及多端无冲突 `_sip/sync/*.json` 语义合并引擎。
- **Android 平台层（核心服务已落地，待真机回归验收）**：
  - SAF 文档与持久授权：用于本地书籍导入、OPML 导入/导出、金句 Markdown 导出、网页剪藏 `.md` 归档及生词 CSV 导出。
  - Android Keystore 硬件加密凭据：使用 AES-256-GCM 保护 WebDAV 密码。
  - WorkManager 后台调度：`SipSyncWorker` 在联网且电量充足条件下每 6 小时自动执行 WebDAV 多域同步与 HTTPS 订阅刷新。
  - 前台媒体服务：`SipPlaybackService` + `MediaSession` + 锁屏通知栏控制，保持播客与本地音频在切页和锁屏后持续后台播放，并自动记录学习时长心跳。
- **剩余待拆解阻塞**：
  - 媒体字幕/ASR/跟读与 AI 伴读/海报/讲解视频能力仍在 `ext/subcast-core` 与 `ext/sip-native` 中，需进一步剥离桌面音频采集、系统钥匙串与离屏渲染依赖后再接入 Android。
  - 14+ 社交连接器、今日细品早报及第三方书源（Kindle / Calibre / 微信读书）仍待按模块逐步迁入共享层。

## 实施顺序与完成条件

1. **共享内核（核心域已完成，高级 AI/媒体域推进中）**：订阅、文章、书籍、标注、搜索、学习统计、离线词典、网页抽取、多域同步的数据模型与业务操作已抽入独立 Rust 库 `sip-core` 并由桌面与 Android 共用，配套单元测试验证读写、旧库幂等迁移及多设备墓碑冲突合并。下一步继续抽取 AI 模型路由与媒体字幕域。
2. **Android 平台层（已实现，待真机生命周期验收）**：已接入 SAF、Android Keystore、WorkManager、`SipPlaybackService` (`MediaSession`)、系统分享目标与系统返回键。每项须补充真机进程重建、离线和权限撤销验证。
3. **手机界面（基础六栏已对齐数据语义，复杂伴读界面待补齐）**：目前已提供阅读（含网页抽取/收藏/搜索）、书库（TXT/EPUB/PDF + 进度与金句同步）、音视频（后台媒体服务）、生词（离线查词 + FSRS-5 + CSV 导出）、金句（跨模态批注 + Markdown 导出）、更多设置（学习统计总览、WebDAV 云同步、五套四字主题与浅深模式、四语言切换）。后续继续补齐五栏伴读页签、社交双视图与海报生成界面。
4. **逐项验收**：每行必须具备共享内核或平台实现、自动化回归、真机操作记录以及与 Windows 样本数据的结果对照。不可用的系统 API（如 WKWebView 和 VideoToolbox）以 Android WebView/MediaCodec 实现输出一致性，而非宣称原 API 可移植。
5. **交付**：全量功能验收后才将草稿 PR 转为正式 PR；CI、设备测试和许可证/源码分发检查通过后合并。当前 `build-android.yml` 执行 `sip-core` / `sip-android-jni` Rust 单元测试、Android JVM 单元测试并编译三架构 Debug APK，但仍不等同于真机全功能验收。
