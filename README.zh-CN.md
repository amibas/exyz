<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz 应用图标">
</p>

<h1 align="center">Exyz</h1>

<p align="center">
  <b>Exyz</b> 是一款非官方的 <a href="https://e621.net/">e621</a>、<a href="https://blep.art/">Blep</a> 和 <a href="https://floofgens.net/">Floofgens</a> Android 客户端。<br>
  界面由 Kotlin 和 Jetpack Compose 原生绘制，采用 Material 3 设计；Rust 负责访问站点 API。
</p>

<p align="center">
  <a href="README.md">English</a>
  ·
  <a href="#下载">下载</a>
  ·
  <a href="#界面截图">界面截图</a>
  ·
  <a href="#已实现功能">功能</a>
  ·
  <a href="#本地构建">构建</a>
  ·
  <a href="#开发计划">开发计划</a>
  ·
  <a href="#许可证">许可证</a>
</p>

<p align="center">
  <a href="https://github.com/amibas/exyz/releases/latest"><img src="https://img.shields.io/github/v/release/amibas/exyz?label=Release&color=blue" alt="最新版本"></a>
  <a href="https://github.com/amibas/exyz/actions/workflows/android.yml"><img src="https://img.shields.io/github/actions/workflow/status/amibas/exyz/android.yml?label=CI" alt="CI 状态"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/amibas/exyz?color=green" alt="许可证"></a>
  <a href="#本地构建"><img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android" alt="Android 8.0+"></a>
</p>

## 📥 下载

Exyz 需要 Android 8.0（API 26）或更高版本。在 [Releases 页面](https://github.com/amibas/exyz/releases/latest) 选择一个 APK，下载后用同名的 `.sha256` 文件校验。

- 大多数安卓手机和平板选 `Exyz-<tag>-arm64-v8a.apk`。
- x86_64 设备和对应的模拟器选 `Exyz-<tag>-x86_64.apk`。
- 不确定架构时选 `Exyz-<tag>.apk`。通用包支持上述两种架构，并保留原文件名，供旧版应用内更新器使用。

无需登录就能浏览作品、按标签搜索和保存本地书签。

**切换站点：** 打开侧栏，在顶部选择 **e621**、**Blep** 或 **Floofgens**。三站的登录、书签、下载和过滤规则互相独立。登录后，支持的账号偏好会与当前站点同步；访客设置仍保存在本机。

**网络访问声明：** Exyz 不提供 VPN、代理或任何其他形式的网络限制绕过服务或功能。访问 e621、Blep 和 Floofgens 取决于用户自己的网络连接。

> 本文档是 [英文 README](README.md) 的中文翻译；如有出入，以英文版为准。

## 目录

**使用 Exyz**

- [下载](#下载)
- [界面截图](#界面截图)
- [已实现功能](#已实现功能)

**参与开发**

- [工程结构与使用的项目](#工程结构与使用的项目)
- [本地构建](#本地构建)
- [GitHub Actions](#github-actions)
- [开发计划](#开发计划)
- [许可证](#许可证)
- [致谢](#致谢)

## 📸 界面截图

| 发现 | 搜索 | 热门 |
|---|---|---|
| <img src="assets/screenshots/discover-zh.png" width="240" alt="发现页的作品瀑布流"> | <img src="assets/screenshots/search-zh.png" width="240" alt="搜索页的标签建议和 Android 软键盘"> | <img src="assets/screenshots/popular-zh.png" width="240" alt="热门页的日榜和作品排名"> |

| 作品详情 | 下载 | 设置 |
|---|---|---|
| <img src="assets/screenshots/artwork-zh.png" width="240" alt="作品详情页的视频播控、作品信息和下载操作"> | <img src="assets/screenshots/downloads-zh.png" width="240" alt="下载页的作品集分组、已完成记录和右侧操作菜单入口"> | <img src="assets/screenshots/settings-zh.png" width="240" alt="设置页的主题模式、配色和圆角比例"> |

## ✨ 已实现功能

### 🧭 浏览与搜索

- 发现页按时间、热度、评分或收藏数排序，热门页可回看日榜、周榜和月榜。
- 按名称或描述浏览、搜索、筛选和排序三站 **作品集**，查看富文本简介、有序作品网格并一键下载。
- 通过本地 **订阅** 关注画师，聚合去重展示最新作品，支持按画师筛选、`NEW` 徽标与未读计数。
- 在 **历史**（每站上限 500 条）中回看最近打开的作品，动态应用安全模式与黑名单规则。
- 各画廊页支持瀑布流、网格与列表切换，并可配置固定列数、预览高度与全局或页面独立显示设置。
- 搜索框提供标签建议、`order:`/`rating:` 补全、高级搜索与已保存搜索。
- 侧栏与宽屏导航轨直达各功能页，底栏保持简洁 3 项。

### 🎨 作品与阅读

- 作品详情查看图片、GIF、视频和评论，标签按类别分组并支持长按操作（释义、搜索、排除、订阅）。
- 对作品和评论投票、查看并撤销投票，评论支持引用、编辑与隐藏自己的发言。
- 在详情页、全屏查看器与作品集阅读器中阅读 **图片注释** 与翻译，标注框随缩放平移对齐。
- 作品集左右翻页、跳页与缩放，**阅读进度** 在在线阅读、作品集书签与离线下载间同步。
- 从详情页打开父子作品或同画师作品，多画师合作支持卡片内切换。
- 视频支持拖动、快进快退、倍速与循环，进出全屏保留进度和倍速。

### 📥 下载与离线浏览

- 下载单幅作品或整个作品集，并按共享阅读进度续读。
- 下载时可选保存图片注释（默认开启），仅存入 Room 数据库，无 `.notes.json` 附属文件。
- 下载页支持搜索、筛选、取消、重试与实时速度，删除时保留他处仍在使用的文件。
- 内容过滤规则确认前，下载页只显示条目序号与状态。
- 离线查看已下载媒体，并可配置保存位置、并发数、仅 Wi-Fi 与完成通知。

### 👤 账号与本地数据

- **作品书签** 保存在本机、**收藏** 同步至站点，书签可归入按站点隔离的书签夹。
- 用用户名与 API Key 登录同步偏好，在线收藏支持按标签、画师或作品 ID 搜索。
- 浏览用户资料、上传作品与公开收藏，与画师作品页分开。
- 「备份与恢复」导出/恢复覆盖三站的版本化 JSON **备份**，可选口令加密账号。
- v1 备份记录每位画师的已读位置，恢复时支持合并或替换。
- 设置存入 DataStore、本地数据存入 Room 3、凭据由 `AndroidKeyStore` 加密。

### 🖌️ 外观与更新

- 支持中英文、深浅主题、配色、圆角与卡片/标签布局，Android 12+ 支持底栏模糊。
- 选择 e621 Hexagon、Blep Bloodlust 或 Floofgens Minty 配色（均支持深色和浅色）。
- 设置图片/视频默认清晰度与全屏默认方向。
- 在「关于」或启动时检查更新。

> [!IMPORTANT]
> 「内容偏好」里的标签显示和本机安全模式按站点分别保存，同一站点的访客和账号共用。升级时，旧设置保留给上次使用的站点；其他站点默认开启安全模式。本机或当前账号任一启用安全模式，应用就只显示安全分级作品。分级由站点提供，请遵守站点条款和当地法律。不要在日志、截图或问题报告中公开 API Key。

## 🧩 工程结构与使用的项目

| 模块 | 职责与依赖 |
| --- | --- |
| [app](app/) | [Kotlin](https://kotlinlang.org/)、[Jetpack Compose](https://developer.android.com/compose) 与 [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3)（1.5）构建界面；[Coil](https://coil-kt.github.io/coil/) 加载图片和 GIF，[Media3](https://developer.android.com/media/media3) 播放视频。 |
| [android-bridge](android-bridge/) | 通过 [jni-rs](https://github.com/jni-rs/jni-rs) 将 Android 请求交给 Rust，返回 JSON。 |
| [e621-api](apis/e621-api/) | 独立 Rust 库，封装 [e621 API](https://e621.net/help/api) 的作品、上传、编辑、投票、举报、作品集、备注、标签与关系、评论、收藏、用户和账号设置。 |
| [blep-api](apis/blep-api/) | 独立 Rust 库，适配 [Blep API](https://blep.art/help/api) 的作品与详情、日历榜单、标签与关系、备注、作品集、上传、举报、评论、用户和收藏。 |
| [floofgens-api](apis/floofgens-api/) | 异步 Rust 库，适配 [Floofgens API](https://floofgens.net/help/api) 的作品、标签、作品集、注释、评论、收藏和账号偏好。 |

三个 Rust 库都使用 [reqwest](https://github.com/seanmonstar/reqwest) 和 [rustls](https://github.com/rustls/rustls) 发送 HTTPS 请求，用 [Serde](https://serde.rs/) 解析 JSON，用 [thiserror](https://github.com/dtolnay/thiserror) 定义错误。e621-api 和 blep-api 提供阻塞客户端，请在后台线程调用。floofgens-api 仅支持异步调用。

## 🔨 本地构建

站点配色已预生成，普通构建不需要 Bun。修改站点种子色或色阶后，运行 `bun tools/generate-site-palettes.mjs`，用 Material Color Utilities 同步生成三站的深浅色方案。

需要 JDK 17（或 21）、Android SDK（含 Platform 与 Build Tools）、NDK、Rust stable 和 rustup。设置 `JAVA_HOME` 和 `ANDROID_HOME`，确保 Cargo 位于 PATH。各工具链的固定版本见 [`app/build.gradle.kts`](app/build.gradle.kts) 和 [`gradle/wrapper/gradle-wrapper.properties`](gradle/wrapper/gradle-wrapper.properties)。目标 SDK 为 37，支持 Android 8.0+，目标架构为 ARM64 和 x86_64。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

Windows 使用 `./gradlew.bat` 替代 `./gradlew`。Gradle 自动编译 Rust 动态库。调试包输出到 `app/build/outputs/apk/debug/app-debug.apk`。

运行 `./gradlew :app:assembleDebug -PsplitApks=true` 可在同一目录生成两个分架构调试包和一个通用调试包，均使用调试签名。

### 验证

第二条命令会访问 Blep 的公开接口，不会修改账号。仅使用 Rust 库时无需 Android SDK。

```sh
cargo test --locked -p e621-api -p blep-api -p floofgens-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug
```

使用 PowerShell 7 运行指定 JVM 测试和设备测试，见[验证指南](docs/verification.md)。

## 🚀 GitHub Actions

提交 PR、合并至 `main`、推送版本标签或手动运行 [Android CI](.github/workflows/android.yml) 时，工作流执行 Rust 格式检查与测试、JVM 单元测试、Android 测试编译、Android Lint 以及双架构 APK 构建与验证（启用 Gradle 构建缓存与并行构建；纯文档 PR 自动走快速通道跳过耗时构建）。调试包在运行页面的 `Exyz-debug` 中保留 14 天，调试签名不保证跨运行一致。

包含代码的 PR 和非标签构建会通过 `android-smoke` 在 API 35 模拟器上运行 Pool 阅读测试，复用构建任务生成的两个 APK。

正式发布前，在仓库 **Settings → Secrets and variables → Actions** 配置 `ANDROID_KEYSTORE_BASE64`（签名库的 Base64）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。请单独备份签名库，切勿提交。推送 `v1.2.3` 格式的版本标签后，工作流完成验证后单独运行 `:app:assembleRelease -PsplitApks=true`。独立发布任务使用同一密钥签署三个版本号相同的 APK，并将它们和各自的 SHA-256 校验文件上传至 GitHub Releases。缺少签名配置时不会发布。

## 🗺️ 开发计划

工作以 [GitHub issues](https://github.com/amibas/exyz/issues) 跟踪，以下只列出面向用户的主要方向。

### 标签与搜索

- [ ] 支持标签翻译和中文搜索。
- [ ] 按分类浏览标签，查看别名和包含关系，从标签详情加入搜索或黑名单。
- [ ] 关注标签，为已保存的搜索开启新作品提醒。

## ⚖️ 许可证

Exyz 按模块授权，不是整个项目任选一种许可证。

- Android 客户端（`app/`）、JNI 桥接层（`android-bridge/`）及仓库中未另行标明的项目原创文件采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。
- 三个独立的 Rust 库 [e621-api](apis/e621-api/LICENSE)、[blep-api](apis/blep-api/LICENSE) 和 [floofgens-api](apis/floofgens-api/LICENSE) 均采用 Apache License 2.0（`Apache-2.0`）。单独使用这些库无需遵循客户端的 GPL 条款。

第三方依赖和工具保留各自的许可证。上述许可不涵盖站点上的作品。

## 🙏 致谢

感谢 [e621](https://e621.net/)、[Blep](https://blep.art/) 和 [Floofgens](https://floofgens.net/) 的维护者与社区。三个项目提供的公开 API 和文档，让我们能够开发独立的 Rust 客户端库。也感谢创作者分享作品，以及为作品补充标签和来源的贡献者。

Exyz 是独立开发的非官方项目，不代表 e621、Blep 或 Floofgens。作品的版权归各自的权利人所有。
