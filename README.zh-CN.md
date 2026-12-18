<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz 应用图标">
</p>

# Exyz

**简体中文** · [English](README.md)

Exyz 是一款非官方的 e621 和 Blep Android 客户端。界面由 Kotlin 和 Jetpack Compose 原生绘制，采用 Material 3 设计并默认使用 e621 Hexagon 深色方案；Rust 负责访问站点 API。无需登录就能浏览作品、按标签搜索和保存本地书签。

**切换站点：** 打开侧栏，在顶部选择 **e621** 或 **Blep**。两站的登录、书签、下载和过滤规则互相独立。登录 Blep 后，支持的账号偏好会从 Blep 读取并保存回网站；访客设置仍保存在本机。

**网络访问声明：** Exyz 不提供 VPN、代理或任何其他形式的网络限制绕过服务或功能。访问 e621 和 Blep 取决于用户自己的网络连接。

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
- 发现、搜索、热门、书签和收藏页可切换瀑布流、规则网格与列表。可设置固定列数和预览高度、缩略图标题显示作品 ID、作者或隐藏标题、选择是否显示上传者、标签、评分、书签按钮和收藏按钮，以及是否播放 GIF 动图；发现、搜索和收藏支持分页或无限滚动，也可以设置每次请求的作品数。每个画廊页面都可以沿用全局显示设置，或单独配置自己的显示方式。
- 搜索框提供标签建议和 `order:`、`rating:` 等筛选补全。高级搜索可设置排序、上传时间和文件类型等条件，常用的标签组合可保存后再次搜索。
- 侧栏可直达书签、收藏、下载和设置。浏览作品列表时可下拉刷新，也可通过悬浮菜单回到顶部或刷新。列表向下滚动时会自动隐藏底栏。

### 作品与阅读

- 作品详情可查看图片、GIF、视频和评论。标签按类别显示，过长的列表默认收起。长按标签可查看释义、加入搜索条件或从搜索中排除。
- 作品集按站点顺序左右翻页，可直达首页或末页，也可放大当前图片。从详情页还可打开父子作品或浏览同画师作品。
- 视频支持拖动进度、快进、快退、倍速和循环播放。进出全屏时保留播放位置和倍速。

### 下载与离线浏览

- 可下载当前作品的原文件，或批量下载作品集中的可见作品。作品集在下载页合并为一条记录，点击打开阅读器。
- 下载页可以按文件名、作者、标签、作品集名称或 ID 搜索，并按下载状态、媒体类型和分组筛选。点开作品集会跳转到匹配的作品；删除作品集仍会删除整组文件。
- 下载页显示进度和实时速度，支持取消或重试任务。点击单件记录进入详情。点右侧「⋯」或长按条目，可查看已下载图片、用外部应用打开文件或删除下载。
- 已下载媒体可用本地文件查看，视频缩略图可离线生成。可设置并发下载数、仅 Wi-Fi 下载、完成通知，以及保存位置（「下载」「图片」或「视频」目录下的 `Exyz` 文件夹）。

### 账号与本地数据

- 星标书签保存在本机，爱心收藏同步至当前站点。使用对应站点的用户名和 API Key 登录后，可同步支持的个人资料、黑名单、安全模式和评论偏好。访客设置保存在本机。
- 登录后可在收藏页按标签、作者标签或作品 ID（如 `#12345`）搜索全部在线收藏，并按文件类型、分级和排序方式筛选。安全模式下只显示安全分级，不提供其他分级选项。
- 设置存入 Preferences DataStore，书签和下载记录存入 Room 3。升级时自动迁移旧数据，登录凭据单独加密保存。

### 外观与更新

- 支持中英文、跟随系统或手动选择浅色与深色主题、切换配色、调节全局圆角比例，以及设置卡片快捷操作和标签布局。Android 12+ 支持底栏背景模糊。
- 在「设置 → 外观 → 主题配色方案」选择 e621 Hexagon（蓝金色）或 Blep Bloodlust（黑金色）。两款配色都支持深色和浅色，切换站点不会改变选择。
- 可设置图片和视频的默认清晰度，以及全屏默认方向。
- 可在「关于」手动检查更新，或在设置中开启启动时检查。发现新版本后可打开对应的 GitHub Release 下载页。

「内容偏好」里的标签显示和本机安全模式按站点分别保存，同一站点的访客和账号共用。升级时，旧设置保留给上次使用的站点；其他站点默认开启安全模式。本机或当前账号任一启用安全模式，应用就只显示安全分级作品。分级由站点提供，请遵守站点条款和当地法律。不要在日志、截图或问题报告中公开 API Key。

## 工程结构与使用的项目

| 模块 | 职责与依赖 |
| --- | --- |
| [app](app/) | [Kotlin](https://kotlinlang.org/)、[Jetpack Compose](https://developer.android.com/compose) 与 [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3)（1.5）构建界面；[Coil](https://coil-kt.github.io/coil/) 加载图片和 GIF，[Media3](https://developer.android.com/media/media3) 播放视频。 |
| [android-bridge](android-bridge/) | 通过 [jni-rs](https://github.com/jni-rs/jni-rs) 将 Android 请求交给 Rust，返回 JSON。 |
| [e621-api](e621-api/) | 独立 Rust 库，封装 [e621 API](https://e621.net/help/api) 的作品、上传、编辑、投票、举报、作品集、备注、标签与关系、评论、收藏、用户和账号设置。 |
| [blep-api](blep-api/) | 独立 Rust 库，适配 [Blep API](https://blep.art/help/api) 的作品与详情、日历榜单、标签与关系、备注、作品集、上传、举报、评论、用户和收藏。 |

两个 Rust 库都使用 [reqwest](https://github.com/seanmonstar/reqwest) 和 [rustls](https://github.com/rustls/rustls) 发送 HTTPS 请求，用 [Serde](https://serde.rs/) 解析 JSON，用 [thiserror](https://github.com/dtolnay/thiserror) 定义错误。两者均为阻塞客户端，请在后台线程调用。

## 本地构建

站点配色已预生成，普通构建不需要 Bun。修改站点种子色或色阶后，运行 `bun tools/generate-site-palettes.mjs`，用 Material Color Utilities 同步生成两站的深浅色方案。

需要 JDK 17、Android SDK Platform 37.0、Build Tools 36.0.0、NDK 27.2.12479018、Rust stable 和 rustup。项目使用 Gradle 9.9.4、Android Gradle Plugin 9.5.3 与内置 Kotlin 支持。设置 `JAVA_HOME` 和 `ANDROID_HOME`，确保 Cargo 位于 PATH。支持 Android 8.0+，目标架构为 ARM64 和 x86_64。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

Windows 使用 `./gradlew.bat` 替代 `./gradlew`。Gradle 自动编译 Rust 动态库。调试包输出到 `app/build/outputs/apk/debug/app-debug.apk`。

### 验证

第二条命令会访问 Blep 的公开接口，不会修改账号。仅使用 Rust 库时无需 Android SDK。

```sh
cargo test --locked -p e621-api -p blep-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:testDebugUnitTest :app:lintDebug
```

## GitHub Actions

推送分支、提交 PR 或手动运行 [Android CI](.github/workflows/android.yml) 时，工作流执行 Rust 格式检查和测试、Android Lint、双架构 APK 构建与验证。调试包在运行页面的 `Exyz-debug` 中保留 14 天。调试签名不保证跨运行一致。

正式发布前，在仓库 **Settings → Secrets and variables → Actions** 配置 `ANDROID_KEYSTORE_BASE64`（签名库的 Base64）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。请单独备份签名库，切勿提交。推送 `v1.2.3` 格式的版本标签后，独立发布任务签名并上传正式 APK 和 SHA-256 校验文件至 GitHub Releases。缺少签名配置时不会发布。

## 开发计划

### 优先开发

- [ ] **图片备注（Notes）**：在作品详情和作品集阅读器中点按标注区域，查看社区添加的说明或翻译。标注随图片缩放和移动。
- [ ] **作品集浏览**：新增独立的作品集页面，支持按名称和描述搜索、按系列或合集筛选、按更新时间排序。
- [ ] **作者订阅**：按画师标签订阅作者，集中浏览他们的新作品。

### 阅读与内容管理

- [ ] 收藏整个作品集，记录阅读进度，从上次停留的页面继续阅读。
- [ ] 下载作品时可选保存图片备注，供离线阅读。
- [ ] 查看浏览历史，按文件夹整理本地书签，备份和恢复本地数据。

### 用户与社区

- [ ] 查看用户资料、上传作品和公开收藏；通过独立的画师作品页浏览创作，不把上传者当成画师。
- [ ] 对作品和评论投票，查看自己的投票状态并撤销投票。
- [ ] 引用回复评论，编辑或删除自己发表的评论。

### 标签与搜索

- [ ] 支持标签翻译和中文搜索。
- [ ] 按分类浏览标签，查看别名和包含关系，从标签详情加入搜索或黑名单。
- [ ] 关注标签，为已保存的搜索开启新作品提醒。

## 许可证

Exyz 按模块授权，不是整个项目任选一种许可证。

- Android 客户端（`app/`）、JNI 桥接层（`android-bridge/`）及仓库中未另行标明的项目原创文件采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。
- 两个独立的 Rust 库 [e621-api](e621-api/LICENSE) 和 [blep-api](blep-api/LICENSE) 均采用 Apache License 2.0（`Apache-2.0`）。单独使用这些库无需遵循客户端的 GPL 条款。

第三方依赖和工具保留各自的许可证。上述许可不涵盖站点上的作品。

## 致谢

感谢 [e621](https://e621.net/) 和 [Blep](https://blep.art/) 的维护者与社区。两个项目提供的公开 API 和文档，让我们能够开发独立的 Rust 客户端库。也感谢创作者分享作品，以及为作品补充标签和来源的贡献者。

Exyz 是独立开发的非官方项目，不代表 e621 或 Blep。作品的版权归各自的权利人所有。
