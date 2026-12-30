<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz 应用图标">
</p>

# Exyz

**简体中文** · [English](README.md)

Exyz 是一款非官方的 e621、Blep 和 Floofgens Android 客户端。界面由 Kotlin 和 Jetpack Compose 原生绘制，采用 Material 3 设计并默认使用 e621 Hexagon 深色方案；Rust 负责访问站点 API。无需登录就能浏览作品、按标签搜索和保存本地书签。

**切换站点：** 打开侧栏，在顶部选择 **e621**、**Blep** 或 **Floofgens**。三站的登录、书签、下载和过滤规则互相独立。登录后，支持的账号偏好会与当前站点同步；访客设置仍保存在本机。

**网络访问声明：** Exyz 不提供 VPN、代理或任何其他形式的网络限制绕过服务或功能。访问 e621、Blep 和 Floofgens 取决于用户自己的网络连接。

## 界面截图

| 发现 | 搜索 | 热门 |
|---|---|---|
| <img src="assets/screenshots/discover-zh.png" width="240" alt="发现页的作品瀑布流"> | <img src="assets/screenshots/search-zh.png" width="240" alt="搜索页的标签建议和 Android 软键盘"> | <img src="assets/screenshots/popular-zh.png" width="240" alt="热门页的日榜和作品排名"> |

| 作品详情 | 下载 | 设置 |
|---|---|---|
| <img src="assets/screenshots/artwork-zh.png" width="240" alt="作品详情页的视频播控、作品信息和下载操作"> | <img src="assets/screenshots/downloads-zh.png" width="240" alt="下载页的作品集分组、已完成记录和右侧操作菜单入口"> | <img src="assets/screenshots/settings-zh.png" width="240" alt="设置页的主题模式、配色和圆角比例"> |

## 已实现功能

### 浏览与搜索

- 发现页支持按时间、热度、评分或收藏数排序。热门页可按日期回看官方日榜、周榜和月榜。
- 新增按站点隔离的 **作品集** 浏览页：支持按名称或描述搜索、按「全部 / 系列 / 合集」筛选、按更新时间/作品数/创建时间/名称排序，自动解析符合安全模式与黑名单规则的封面；点开作品集详情页可查看富文本简介、有序作品网格、**继续阅读 / 开始阅读** 与 **下载作品集**。
- 新增免登录可用的本地 **订阅**（侧栏与宽屏导航轨）：可在作品详情、长按画师标签或「管理订阅」自动补全面板订阅画师，聚合去重展示最新作品，支持按画师筛选、`NEW` 徽标与未读计数提醒。
- 新增按站点隔离的 **历史** 页面（侧栏与宽屏导航轨，每站上限 500 条，仅记录作品详情页打开）：动态应用当前安全模式与黑名单规则而不删除隐藏记录；支持在历史页与「设置 → 通用」暂停/恢复录制、单条移除与清空历史。
- 发现、搜索、热门、书签、收藏、订阅和历史页均支持切换瀑布流、规则网格与列表，配置固定列数、预览高度、缩略图标题与卡片快捷操作，并可沿用全局设置或按页面独立定制。
- 搜索框提供标签建议和 `order:`、`rating:` 等筛选补全。高级搜索可设置排序、上传时间和文件类型等条件，常用的标签组合可保存后再次搜索。
- 侧栏与宽屏导航轨可直达作品集、订阅、书签、历史、收藏、下载和设置，底栏保持简洁 3 项。浏览列表支持下拉刷新或通过悬浮菜单回到顶部/刷新。

### 作品与阅读

- 作品详情可查看图片、GIF、视频和评论。标签按类别显示，过长的列表默认收起。长按标签可查看释义、加入搜索条件、从搜索排除或订阅画师。
- 支持在作品详情页、全屏图片查看器与作品集阅读器中浏览只读 **图片注释** 与翻译：标注框自动随缩放和平移对齐，点按打开格式化阅读卡片（支持 `<tn>` 译者注、基础排版和 HTML 实体）、一键复制、按阅读顺序切换上/下一条、失败重试以及全局持久化的显示/隐藏开关。
- 作品集按站点顺序左右翻页，可直达首页或末页，也可放大当前图片。在线阅读、作品集书签与离线下载共用同一份 `(站点, poolId)` **阅读进度**，自动记录停留页并在未读完时显示 **继续阅读 (N/M)**；目标页被过滤或删除时自动安全回退到就近可见页。
- 从详情页可打开父子作品或浏览同画师作品，多画师合作作品支持卡片内直接切换画师。
- 视频支持拖动进度、快进、快退、倍速和循环播放。进出全屏时保留播放位置和倍速。

### 下载与离线浏览

- 可下载当前作品的原文件，或批量下载作品集中的可见作品。作品集在下载页合并为一条记录，无筛选时按共享阅读进度续读，筛选时直接跳转到匹配作品。
- 下载设置支持 **下载时保存图片注释**（默认开启）：下载带注释的静态图或作品集时非阻塞抓取注释与原图宽高并仅存入 Room 数据库（无 `.notes.json` 附属文件，导出与分享保持纯媒体文件）。下载页全屏查看器与离线作品集阅读器均支持缩放/平移对齐渲染离线注释，在线拉取失败时自动回退本地注释，并支持手动刷新/回填历史下载注释。
- 下载页支持按文件名、作者、标签、作品集名称或 ID 搜索，并按状态、媒体类型和分组筛选。可查看实时速度、取消、重试或删除下载项。删除时会保留其他下载项仍在使用的文件和离线注释。
- 当前站点的内容过滤规则尚未确认时，下载页只显示条目序号和运行状态，可取消或删除条目。规则可用后，搜索和符合条件的媒体查看、分享与导出功能会恢复。
- 已下载媒体可用本地文件查看，视频缩略图可离线生成。新装默认使用应用私有存储（支持导出或分享到公共目录），也可切换公共保存位置（「下载」「图片」或「视频」下的 `Exyz` 目录）、并发下载数、仅 Wi-Fi 下载与完成通知。

### 账号与本地数据

- **作品书签**保存在本机，爱心 **收藏** 同步至当前站点。单击星标直接存入「未分类」不弹窗，长按星标可归入按站点隔离的 **书签夹**。书签页顶部提供 **作品 / 作品集** 切换：作品页支持 `全部 / 未分类 / <书签夹>` 筛选条、书签夹增删改（删夹自动将内部书签归回未分类）及单条/批量移动；作品集页由 Room 快照离线渲染 **作品集书签**，显示阅读进度与一键继续/开始阅读。
- 使用对应站点的用户名和 API Key 登录后，可同步支持的个人资料、黑名单、安全模式和评论偏好，访客设置保存在本机；在线收藏页支持按标签、画师或作品 ID（如 `#12345`）搜索与筛选。
- 「设置 → 通用 → 备份与恢复」支持通过 Android 系统文件选择器（SAF，无需额外存储权限）导出与恢复覆盖三个站点（e621、Blep 和 Floofgens）的单一版本化 JSON **备份**（包含设置、已保存搜索、访客偏好与黑名单、作品书签、书签夹、作品集书签、阅读进度、画师订阅、可选浏览历史与可选已登录账号；自动排除下载媒体、下载记录、临时搜索与离线注释）。包含账号时强制校验口令并使用 PBKDF2-HMAC-SHA256 + AES-256-GCM 整包加密；导入端先验证口令并支持预览与清除已加载的备份，支持 **合并（默认）** 与 **替换**，可按站点报告部分恢复结果且仅应用已校验的变更；同进程重试会自动跳过已完成项，若恢复影响发生变化会重新确认（进程被回收后需重新打开备份），同时将凭据重封进 `AndroidKeyStore` 并在恢复后立即刷新实时状态。
- v1 备份保留每位画师的已读起点和起点之后逐篇读过的作品。「合并」汇总同一站点、同一画师的已读记录，「替换」采用文件中的记录。文件未包含的站点和类别保留本机数据。旧版只识别已读起点，部分读过的作品可能重新显示为未读，用旧版再次导出会丢失逐篇已读记录。
- 设置存入 Preferences DataStore，作品书签、书签夹、作品集书签、阅读进度、画师订阅、浏览历史、下载记录与离线注释存入 Room 3，升级时自动无损迁移；登录凭据由 `AndroidKeyStore` 单独加密保存。

### 外观与更新

- 支持中英文、跟随系统或手动选择浅色与深色主题、切换配色、调节全局圆角比例，以及设置卡片快捷操作和标签布局。Android 12+ 支持底栏背景模糊。
- 在「设置 → 外观 → 主题配色方案」选择 e621 Hexagon（蓝金色）、Blep Bloodlust（黑金色）或 Floofgens Minty（薄荷绿和金色）。三款配色都支持深色和浅色，切换站点不会改变选择。
- 可设置图片和视频的默认清晰度，以及全屏默认方向。
- 可在「关于」手动检查更新，或在设置中开启启动时检查。发现新版本后可打开对应的 GitHub Release 下载页。

「内容偏好」里的标签显示和本机安全模式按站点分别保存，同一站点的访客和账号共用。升级时，旧设置保留给上次使用的站点；其他站点默认开启安全模式。本机或当前账号任一启用安全模式，应用就只显示安全分级作品。分级由站点提供，请遵守站点条款和当地法律。不要在日志、截图或问题报告中公开 API Key。

## 工程结构与使用的项目

| 模块 | 职责与依赖 |
| --- | --- |
| [app](app/) | [Kotlin](https://kotlinlang.org/)、[Jetpack Compose](https://developer.android.com/compose) 与 [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3)（1.5）构建界面；[Coil](https://coil-kt.github.io/coil/) 加载图片和 GIF，[Media3](https://developer.android.com/media/media3) 播放视频。 |
| [android-bridge](android-bridge/) | 通过 [jni-rs](https://github.com/jni-rs/jni-rs) 将 Android 请求交给 Rust，返回 JSON。 |
| [e621-api](apis/e621-api/) | 独立 Rust 库，封装 [e621 API](https://e621.net/help/api) 的作品、上传、编辑、投票、举报、作品集、备注、标签与关系、评论、收藏、用户和账号设置。 |
| [blep-api](apis/blep-api/) | 独立 Rust 库，适配 [Blep API](https://blep.art/help/api) 的作品与详情、日历榜单、标签与关系、备注、作品集、上传、举报、评论、用户和收藏。 |
| [floofgens-api](apis/floofgens-api/) | 异步 Rust 库，适配 [Floofgens API](https://floofgens.net/help/api) 的作品、标签、作品集、注释、评论、收藏和账号偏好。 |

三个 Rust 库都使用 [reqwest](https://github.com/seanmonstar/reqwest) 和 [rustls](https://github.com/rustls/rustls) 发送 HTTPS 请求，用 [Serde](https://serde.rs/) 解析 JSON，用 [thiserror](https://github.com/dtolnay/thiserror) 定义错误。e621-api 和 blep-api 提供阻塞客户端，请在后台线程调用。floofgens-api 仅支持异步调用。

## 本地构建

站点配色已预生成，普通构建不需要 Bun。修改站点种子色或色阶后，运行 `bun tools/generate-site-palettes.mjs`，用 Material Color Utilities 同步生成三站的深浅色方案。

需要 JDK 17（或 21）、Android SDK Platform 37.1、Build Tools 36.0.0、NDK 27.2.12479018、Rust stable 和 rustup。项目使用 Gradle 9.9.4、Android Gradle Plugin 9.5.3 与内置 Kotlin 支持，目标 SDK 为 37（`compileSdk 37.1`）。设置 `JAVA_HOME` 和 `ANDROID_HOME`，确保 Cargo 位于 PATH。支持 Android 8.0+，目标架构为 ARM64 和 x86_64。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

Windows 使用 `./gradlew.bat` 替代 `./gradlew`。Gradle 自动编译 Rust 动态库。调试包输出到 `app/build/outputs/apk/debug/app-debug.apk`。

### 验证

第二条命令会访问 Blep 的公开接口，不会修改账号。仅使用 Rust 库时无需 Android SDK。

```sh
cargo test --locked -p e621-api -p blep-api -p floofgens-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug
```

使用 PowerShell 7 运行指定 JVM 测试和设备测试，见[验证指南](docs/verification.md)。

## GitHub Actions

提交 PR、合并至 `main`、推送版本标签或手动运行 [Android CI](.github/workflows/android.yml) 时，工作流执行 Rust 格式检查与测试、JVM 单元测试、Android 测试编译、Android Lint 以及双架构 APK 构建与验证（启用 Gradle 构建缓存与并行构建；纯文档 PR 自动走快速通道跳过耗时构建）。调试包在运行页面的 `Exyz-debug` 中保留 14 天，调试签名不保证跨运行一致。

包含代码的 PR 和非标签构建会通过 `android-smoke` 在 API 35 模拟器上运行 Pool 阅读测试，复用构建任务生成的两个 APK。

正式发布前，在仓库 **Settings → Secrets and variables → Actions** 配置 `ANDROID_KEYSTORE_BASE64`（签名库的 Base64）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。请单独备份签名库，切勿提交。推送 `v1.2.3` 格式的版本标签后，工作流在单次 Gradle 调用中完成验证与未签名正式包构建，再由独立发布任务签名并上传正式 APK 与 SHA-256 校验文件至 GitHub Releases。缺少签名配置时不会发布。

## 开发计划

### 用户与社区

- [ ] 查看用户资料、上传作品和公开收藏；通过独立的画师作品页浏览创作，不把上传者当成画师。
- [ ] 对作品和评论投票，查看自己的投票状态并撤销投票。
- [ ] 引用回复评论，编辑或隐藏自己发表的评论。

### 标签与搜索

- [ ] 支持标签翻译和中文搜索。
- [ ] 按分类浏览标签，查看别名和包含关系，从标签详情加入搜索或黑名单。
- [ ] 关注标签，为已保存的搜索开启新作品提醒。

## 许可证

Exyz 按模块授权，不是整个项目任选一种许可证。

- Android 客户端（`app/`）、JNI 桥接层（`android-bridge/`）及仓库中未另行标明的项目原创文件采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。
- 三个独立的 Rust 库 [e621-api](apis/e621-api/LICENSE)、[blep-api](apis/blep-api/LICENSE) 和 [floofgens-api](apis/floofgens-api/LICENSE) 均采用 Apache License 2.0（`Apache-2.0`）。单独使用这些库无需遵循客户端的 GPL 条款。

第三方依赖和工具保留各自的许可证。上述许可不涵盖站点上的作品。

## 致谢

感谢 [e621](https://e621.net/)、[Blep](https://blep.art/) 和 [Floofgens](https://floofgens.net/) 的维护者与社区。三个项目提供的公开 API 和文档，让我们能够开发独立的 Rust 客户端库。也感谢创作者分享作品，以及为作品补充标签和来源的贡献者。

Exyz 是独立开发的非官方项目，不代表 e621、Blep 或 Floofgens。作品的版权归各自的权利人所有。
