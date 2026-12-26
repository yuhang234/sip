# Android 功能验收清单

对照根目录 README 的 Windows 桌面功能。此 Android 工程正在按 `FULL_PORT_PLAN.md` 分阶段接入共享 Rust 内核 `sip-core`；**尚未完成桌面版全功能，不能以此发布为同等产品**。每项须在 Android 真机上验证后才能改为“验收”。

| 桌面功能 | Android 当前状态 | 下一步验收条件 |
| --- | --- | --- |
| RSS / Atom 订阅、OPML 导入与导出、阅读 | 已接入共享内核 `sip-core` 与 `SipStore`（分组、未读统计、删除墓碑）；旧版订阅与文章已编码幂等迁移；SAF 导入/导出分组 OPML；`WorkManager` (`SipSyncWorker`) 支持每 6 小时后台自动刷新 HTTPS 订阅，待真机验收 | 真机验证后台定期拉取、去重、OPML 往返、旧数据迁移、退订墓碑持久化 |
| 收藏、本机文章搜索 | 已接入 `SipStore`（桌面同款 FTS5 trigram + 中文短词召回、带备注收藏与同步墓碑）；旧版收藏和剪藏幂等迁移，待真机验收 | 重启后收藏保留，旧数据迁移去重，中文短词与长文搜索真机验证 |
| TXT 本地书籍 | UTF-8 流式分页（每页 4000 字符）、重开恢复阅读位置，并已接入 `SipStore` 共享 `books` 表记录阅读进度与阅读时长心跳，待真机验收；暂未检测非 UTF-8 编码 | SAF 授权重启后可读；长文件分页、末页、恢复位置及其他编码验收 |
| EPUB / PDF 本机阅读 | 已编码并接入 `SipStore` 共享书架进度、时长统计与跨模态金句批注库；支持 EPUB 章节文字与内嵌图片（解压上限 30 MB，跟随当前主题配色）、PDF 页图渲染及页注，待真机验收；尚无双语对照与 PDF 嵌入式矢量批注 | 真机验证章节翻页、PDF 上下页、金句/页注持久化及重启恢复；补齐双语精读 |
| 本机音视频与 RSS 播客节目 | 已接入前台媒体服务 `SipPlaybackService` + `MediaSession` + 锁屏通知栏播放控制，播客单集与本机音频在锁屏和切页后可持续后台播放并自动写入 `study_pulse` 听音统计；视频走页内 `VideoView`，待真机验收；字幕尚未接入 | 真机验证锁屏/后台持续播放、耳机按键控制、音频焦点切换及后续字幕列表 |
| 生词本与间隔复习 | 已接入共享内核 `sip-core` 桌面同款 FSRS-5 调度、内置离线英汉 SQLite 词典（词形还原 + 音标 + 考纲标签）及 SAF CSV 词表导出，支持 WebDAV 多端生词合并，待真机验收 | 真机验证离线查词、FSRS 四档复习、Anki `.apkg` 直接打包及长难句互通 |
| 今日细品、往期、听早报、视频早报、预热 | 未实现 | 与桌面数据/生成逻辑一致，后台音频复用 `SipPlaybackService` |
| Apple Podcasts / YouTube / B 站 / TED | 未实现 | 各来源订阅、字幕、播放、下载及权限真机测试 |
| 云端 / 本机 ASR、跟读、声文同步、五栏伴读 | 未实现 | 逐句回听、转写与评分，手机端改为可切换页签 |
| 14+ 社交连接器、探索目录、HN 评论 | 未实现 | 各源登录、拉取、双视图、讨论与搜索 |
| 网页抽取、剪藏、Markdown 文件夹 | 已接入 `sip-core` 纯 Rust 网页正文抽取引擎（`dom_smoothie` Readability + 微信公众号/GitHub/Substack/arXiv 站点特化提取 + 懒加载图片还原）；支持系统分享链接自动抽取正文入库，并可通过 SAF 导出 Obsidian Clipper 兼容 YAML Frontmatter `.md` 文件，待真机验收；SAF 目录自动监听尚未实现 | 真机从浏览器分享文章验证正文抽取与 `.md` 导出；补齐 SAF 目录归档同步 |
| EPUB / PDF 高级精读、Kindle / Calibre / 微信读书 | 金句与批注模型（含微信读书五色规范化与 Markdown 导出）已迁入 `sip-core` 并接入阅读器；双语精读及 Kindle / Calibre / 微信读书连接器尚未实现 | EPUB/PDF 双语、外部书源同步逐项真机验收 |
| AI 伴读、Artifact、图文卡片、讲解视频 | 未实现 | 模型路由、交互结果、导出与媒体生成逐项验收 |
| 翻译、离线词典、词光、FSRS、Anki | FSRS-5 与离线英汉 SQLite 词典（`en.sqlite.gz`）已在 `sip-core` 打通并接入 Android，支持导出 Anki 兼容 CSV；全文翻译、词光（Word Atlas）与原生 `.apkg` 导出尚未实现 | 真机验证离线查词与 CSV 导入 Anki；补齐段落翻译、词光缓存与 `.apkg` |
| 海报、学习统计、五主题、四语言 | 已在 `sip-core` 实现跨模态学习统计（`study_pulse` 时长、连续天数、文章/书籍/播客/金句/生词资产总览）并在 Android 端提供统计页；已对齐桌面同款五套四字主题（霜银琥珀/素纸纯墨/云石深靛/骨瓷朱印/雨霁天青 + 浅色/深色/跟随系统）与四语言导航（简/EN/繁/日），待真机验收；48 款金句海报导出尚未实现 | 真机验证五主题浅深切换、四语言界面与统计准确性；补齐 48 款海报渲染导出 |
| WebDAV / 本地云盘七域同步 | 已在 `sip-core` 实现与桌面 `_sip/sync/*.json` 格式兼容的无冲突语义合并引擎（覆盖订阅、阅读状态与收藏、跨模态金句、FSRS 生词本、可移植设置五域，含墓碑传播），Android 端通过 Keystore AES-256-GCM 加密保存 WebDAV 凭据并支持手动与 WorkManager 定期同步，待真机与桌面端联调验收；书籍文件本体与视听节目/AI 记忆域同步尚未接入 | 真机与 Windows 桌面端连接同一 WebDAV 目录验证双向增删改与冲突恢复，并补齐剩余同步域 |
| MCP Server、桌面快捷键和系统托盘 | 未实现 / 平台交互重设计中 | 分享菜单与通知栏媒体控制已接入；其余快捷操作按手机交互重设计 |
| macOS VideoToolbox / WKWebView 离屏导出 | 平台 API 不可用 | Android MediaCodec / WebView 替代方案及结果一致性测试 |

源码许可证为 AGPL-3.0-only；分发 APK 时须随附对应源码及第三方许可，并保留原有版权/NOTICE。Android 构建：安装 Android SDK 35、NDK 27.2.12479018、JDK 17、Rust stable + `cargo-ndk`、Gradle 8.11 后，先编译 `ext/sip-android-jni` 到 `android/app/src/main/jniLibs`，再从 `android/` 执行 `gradle :app:testDebugUnitTest :app:assembleDebug`。
