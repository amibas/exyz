<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz 应用图标">
</p>

# Exyz

**简体中文** · [English](README.en.md)

Exyz 是一款非官方的 e621 Android 客户端。界面由 Kotlin 和 Jetpack Compose 原生绘制，采用 Material 3 设计并默认使用 e621 Hexagon 深色方案；Rust 负责访问站点 API。无需登录就能浏览作品、按标签搜索和保存本地书签。

**当前支持范围：** Android 端连接 e621。仓库也提供独立的 [blep-api](blep-api/) 库，但应用内还不能切换到 Blep。

## 界面截图

| 作品详情 | 标签搜索 |
|---|---|
| <img src="assets/screenshots/artwork-zh.png" width="240" alt="作品详情：原图、说明与标签"> | <img src="assets/screenshots/search-zh.png" width="240" alt="标签搜索：排序建议与 Android 软键盘"> |

| 媒体与全屏设置 | 全屏默认方向 |
|---|---|
| <img src="assets/screenshots/settings-zh.png" width="240" alt="媒体默认清晰度与全屏默认方向设置"> | <img src="assets/screenshots/orientation-zh.png" width="240" alt="全屏默认方向：横屏、竖屏与跟随系统"> |

## 使用指南

- **导航与界面**：左侧抽屉提供发现、搜索、热门、书签、收藏和设置。设置页和全屏视频中隐藏导航栏，瀑布流向下滚动时自动隐藏底栏。
- **主题与外观**：默认深色模式并使用 e621 Hexagon 配色；浅色模式可在极光紫和暖桃珊瑚之间切换，不显示 e621 Hexagon。Android 12+ 可在设置中开启底栏背景模糊，默认不透明。
- **刷新与快捷操作**：在列表顶部下拉即可刷新；向下滚动后右下角出现一个悬浮按钮，点开显示「回到顶部」和「刷新」。
- **发现与热门**：发现页可按时间、热度、评分或收藏数浏览作品；热门页展示官方日榜、周榜、月榜，可按日期回看。
- **搜索**：在独立的搜索页组合标签，搜索框支持标签建议以及 `order:`、`rating:` 等筛选补全；用「高级搜索」设置排序、上传时间、文件类型等筛选。点右上角星标或向左滑开右侧抽屉，可将当前标签组合保存在本机。点已保存的条目即可再次搜索。
- **作品详情**：查看大图、GIF 和视频，按类别收起标签、查看标签释义或调整搜索条件。全屏播放视频时隐藏导航栏。下载只保存原文件。
- **下载管理**：左侧抽屉的「下载」页显示进行中、排队中、已完成和失败的下载，支持取消、重试、打开和删除。已下载作品直接使用本地文件，不再从服务器获取媒体。设置中可调整最多同时下载数、保存位置（下载/图片/视频下的 `Exyz`）、仅 Wi-Fi 下载和完成通知。
- **书签与收藏**：星标仅存于设备，爱心同步至 e621。打开侧栏，点击头像即可用 e621 用户名和 API Key 登录。不要使用账号密码或其他站点的密钥。
- **设置**：支持中英文、系统/浅色/深色主题、主题配色方案、底栏模糊、卡片快捷操作、标签布局、图片和视频默认清晰度及全屏默认方向。访客过滤规则仅保存在本机；登录后可编辑账号档案、黑名单、作品及评论偏好。保存账号设置会同步到 e621。
- **作品集与相关作品**：从作品详情打开作品集阅读页，按站点顺序左右滑动翻页，也可直接打开父子作品。没有作品集和父子关系时，详情可显示同画师作品。
- **应用更新**：在「关于」手动检查更新，也可在「设置」启用启动时检查。发现新版本后，点「下载更新」打开对应的 GitHub Release 页面。

应用默认仅显示安全分级作品。本机和账号任一启用安全模式，应用就只显示安全分级。分级由站点提供，请遵守站点条款和当地法律。不要在日志、截图或问题报告中公开 API Key。

## 工程结构与使用的项目

| 模块 | 职责与依赖 |
| --- | --- |
| [app](app/) | [Kotlin](https://kotlinlang.org/)、[Jetpack Compose](https://developer.android.com/compose) 与 [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3)（1.5）构建界面；[Coil](https://coil-kt.github.io/coil/) 加载图片和 GIF，[Media3](https://developer.android.com/media/media3) 播放视频。 |
| [android-bridge](android-bridge/) | 通过 [jni-rs](https://github.com/jni-rs/jni-rs) 将 Android 请求交给 Rust，返回 JSON。 |
| [e621-api](e621-api/) | 独立 Rust 库，封装 [e621 API](https://e621.net/help/api) 的作品、上传、编辑、投票、举报、作品集、备注、标签与关系、评论、收藏、用户和账号设置。 |
| [blep-api](blep-api/) | 独立 Rust 库，适配 [Blep API](https://blep.art/help/api) 的作品与详情、日历榜单、标签与关系、备注、作品集、上传、举报、评论、用户和收藏。 |

两个 Rust 库都使用 [reqwest](https://github.com/seanmonstar/reqwest) 和 [rustls](https://github.com/rustls/rustls) 发送 HTTPS 请求，用 [Serde](https://serde.rs/) 解析 JSON，用 [thiserror](https://github.com/dtolnay/thiserror) 定义错误。两者均为阻塞客户端，请在后台线程调用。

## 本地构建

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
./gradlew :app:lintDebug
```

## GitHub Actions

推送分支、提交 PR 或手动运行 [Android CI](.github/workflows/android.yml) 时，工作流执行 Rust 格式检查和测试、Android Lint、双架构 APK 构建与验证。调试包在运行页面的 `Exyz-debug` 中保留 14 天。调试签名不保证跨运行一致。

正式发布前，在仓库 **Settings → Secrets and variables → Actions** 配置 `ANDROID_KEYSTORE_BASE64`（签名库的 Base64）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。请单独备份签名库，切勿提交。推送 `v1.2.3` 格式的版本标签后，独立发布任务签名并上传正式 APK 和 SHA-256 校验文件至 GitHub Releases。缺少签名配置时不会发布。

## 开发计划

- [x] e621 原生浏览、搜索、媒体播放、书签、收藏与评论。
- [x] 独立的 e621 和 Blep Rust 客户端。
- [x] 优化搜索功能。
- [ ] 支持 Tag 翻译。
- [x] 通过 GitHub Releases 检查更新并打开下载页面。
- [ ] 提取统一的站点适配层，声明每个站点支持的榜单、认证方式和可编辑偏好。
- [ ] 接入 Android 站点选择器；按站点和账号隔离凭据、过滤规则与缓存，迁移既有 e621 书签。
- [ ] 补充切站期间的并发请求取消、账号切换和跨站同 ID 作品的回归测试。

## 许可证

Exyz 按模块授权，不是整个项目任选一种许可证。

- Android 客户端（`app/`）、JNI 桥接层（`android-bridge/`）及仓库中未另行标明的项目原创文件采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。
- 两个独立的 Rust 库 [e621-api](e621-api/LICENSE) 和 [blep-api](blep-api/LICENSE) 均采用 Apache License 2.0（`Apache-2.0`）。单独使用这些库无需遵循客户端的 GPL 条款。

第三方依赖和工具保留各自的许可证。上述许可不涵盖站点上的作品。

## 致谢

感谢 [e621](https://e621.net/) 和 [Blep](https://blep.art/) 的维护者与社区。两个项目提供的公开 API 和文档，让我们能够开发独立的 Rust 客户端库。也感谢创作者分享作品，以及为作品补充标签和来源的贡献者。

Exyz 是独立开发的非官方项目，不代表 e621 或 Blep。作品的版权归各自的权利人所有。
