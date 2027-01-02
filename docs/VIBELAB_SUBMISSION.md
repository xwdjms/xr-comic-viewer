# PICO VibeLab 提交前自查

检查依据：

- [Android Spatial 与 Unity 应用的提交要求（中国大陆）](https://developer-cn.picoxr.com/document/distribute/pico-vibelab-requirements/)
- [PICO Vibe Lab 平台作品发布指南](https://developer-cn.picoxr.com/document/distribute/upload-to-vibelab/)
- 中国大陆创作者平台入口：<https://developer-cn.picoxr.com/vibelab/myapp>

提交对象是一个公开 GitHub 仓库及完整的 40 位 Commit ID；**不接受直接上传 APK**。VibeLab 拉取锁定的 commit 后运行云端 Gradle 构建并统一签名。

## 仓库与提交信息

| 项目 | 值 |
|---|---|
| 仓库地址 | <https://github.com/xwdjms/xr-comic-viewer> |
| 默认分支 | `main` |
| 仓库可见性 | 公开（不需要 Deploy Key） |
| 完整 Commit ID | 在该仓库 `main` 分支的 Commit 列表复制，或执行 `git rev-parse HEAD`（应为本文件所在提交的 40 位 ID） |
| 技术栈（VibeLab 表单） | Android Spatial |
| 应用名称 | XR漫画阅读器 |
| 正式包名 | `com.xrcomic.viewer`（首次提交后不再修改） |
| 版本 | `versionName 3.2.0` / `versionCode 5` |

## 工程通用要求

| VibeLab 要求 | 本仓库现状 | 结果 |
|---|---|---|
| 一个仓库只放一个应用，工程根目录即仓库根目录 | 根目录就是唯一 Android Gradle 工程 | 符合 |
| 只有一个 Application module，产物为 APK，不支持 AAB / Split APK | `settings.gradle.kts` 仅 `include(":app")`；无 `splits`；release 只产出 `app/build/outputs/apk/release/app-release-unsigned.apk` | 符合 |
| 完整 Gradle 工程，保留 `gradle/` | 已提交 `gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`、`gradle-wrapper.properties` 及 `gradle/libs.versions.toml` | 符合 |
| `gradle.properties` 不指定 `org.gradle.java.home` | 仅 `org.gradle.jvmargs`、AndroidX、Kotlin 样式等配置 | 符合 |
| 根目录可执行 `./gradlew assembleRelease` 并产出唯一 release APK | 已执行 clean release 验证：`BUILD SUCCESSFUL`，唯一 APK 为 `app-release-unsigned.apk` | 符合 |
| 依赖来自公开 Maven，不用私有凭据、内网源、`mavenLocal()` | `google()`、`mavenCentral()`、`gradlePluginPortal()`、阿里云公开镜像、`https://artifact.bytedance.com/repository/Volcengine`；`app/libs/onnxruntime-zipdepth-1.30.0.aar` 为随仓库提交的本地 AAR | 符合 |
| 构建过程不调用 Node 等外部工具 | 纯 Gradle/Kotlin/Java 构建；模型合并由 Gradle 内建任务完成，无 Node、脚本或网络下载 | 符合 |
| 不提交 `local.properties` | 已被 `.gitignore` 排除，不在版本控制中 | 符合 |
| 不提交密钥、token、部署私钥 | 仓库不含 keystore、签名密码或访问凭据 | 符合 |
| release 不配置签名，由平台统一签名 | `app/build.gradle.kts` 无 `signingConfig`，无 keystore 引用；本地 release APK 为 unsigned 属预期 | 符合 |
| 正式包名不与模板或其他应用冲突 | 使用独立 `applicationId = "com.xrcomic.viewer"`，与旧 `com.jmviewer`（2.1.13）并存 | 符合 |

## Android Spatial 专属要求

| VibeLab 要求 | 本仓库现状 | 结果 |
|---|---|---|
| Gradle Wrapper 8.13 | `gradle-wrapper.properties` 为 `gradle-8.13-bin.zip` | 符合 |
| AGP 8.13.x | `agp = "8.13.2"` | 符合 |
| compileSdk / targetSdk 为 35 或 36 | 均为 35 | 符合 |
| minSdk 不高于 35 | 为 35 | 符合 |
| 云端 JDK 17；Java/Kotlin 目标及 toolchain 不高于 17 | `sourceCompatibility`、`targetCompatibility`、`jvmTarget` 均为 11；未配置高于 17 的 toolchain 或 `java.home` | 符合 |
| 仅含 C/C++ 源码时才需要 NDK/CMake | 无 C/C++ 源码；仅使用 AAR 与预编译 `.so`，未声明 `ndkVersion` 或外部 CMake 构建 | 符合 |
| PICO Spatial SDK 从公开 Volcengine 仓库拉取 | `settings.gradle.kts` 已配置该公开仓库；PICO Spatial BOM `6.3.4` | 符合 |
| 提交 `gradlew`、`gradlew.bat`、`gradle/wrapper/`（含 jar） | 均已纳入版本控制 | 符合 |
| GitHub 不接受单个超过 100 MB 的文件（超过 50 MB 会警告） | 5 个模型权重拆为 `model-parts/v81/` 下 19 个分片，单分片最大 40 MiB（41,943,040 bytes）；其余文件仅 `app/src/main/jniLibs/arm64-v8a/libQnnHtpPrepare.so` 为 87,913,664 bytes（约 83.8 MiB），低于 100 MB、推送时 GitHub 会有 >50 MB 提示但不会拒绝 | 符合 |

### 大模型权重的处理

5 个预编译 SHARP V81 权重合计 738,746,464 bytes，完整文件超过 GitHub 单文件上限。仓库只保存 `model-parts/v81/<slot>.bin.000` 等分片：

- `:app:mergeBundledModels` 在构建时按顺序流式合并到 `app/build/generated/bundledModels/assets/models/v81/`，校验每个模型的精确字节数。
- Android `sourceSets.main.assets` 增加该生成目录，运行时仍读取 `assets/models/v81/<slot>.bin`，应用代码无需改变。
- 合并结果不进入 Git；`app/src/main/assets/models/` 已加入 `.gitignore`。
- 本地 clean release 已验证：APK 内 `pe/ie/rest_a/rest_b/rest_c` 五个条目与源模型 SHA-256 完全一致，且均为不压缩存储（`noCompress += "bin"`）。

## APK 与功能验证记录

验证日期：2026-12-28（Asia/Hong_Kong）。

- 在临时移走 `local.properties`、仅设置 `ANDROID_HOME`/`ANDROID_SDK_ROOT` 的环境下，用本机 JDK 21 执行 `./gradlew --no-daemon clean :app:assembleRelease` 成功；工程 Java/Kotlin 目标为 11，`gradle.properties` 未指定 `org.gradle.java.home` 或更高版本 toolchain，符合云端 JDK 17 的构建要求，且已实际验证不依赖 `local.properties` 可以完成构建。
- release 输出目录只有一个 `app-release-unsigned.apk`，`output-metadata.json` 只有一个 `SINGLE` APK 元素。
- `aapt dump badging`：`package name='com.xrcomic.viewer' versionCode='5' versionName='3.2.0'`、`sdkVersion:'35'`、`targetSdkVersion:'35'`、label `XR漫画阅读器`。
- 权限仅为 INTERNET、ACCESS_NETWORK_STATE、POST_NOTIFICATIONS、FOREGROUND_SERVICE、FOREGROUND_SERVICE_DATA_SYNC、WAKE_LOCK、`com.picovr.permission.HAND_TRACKING` 以及 AndroidX 自动生成的动态接收器权限。手部追踪权限由 `HandPinchTracker` 使用。
- APK 内含 6 条规则脚本 `assets/rules/{ykmh,kanman,acqq,mkzhan,zymk,comick}.js` 与 `assets/venera/_venera_.js`、`xr_bridge.js`。
- 3.1.0 起默认漫画源为「看漫画」（`kanman`），内置列表顺序为看漫画、腾讯漫画、漫客栈、知音漫客、Comick、优酷漫画；发现页与设置页均使用这一顺序，旧安装升级时执行一次性布局/默认源迁移。
- 设置页「规则来源（仓库）」内置 4 个公开仓库入口：`venera-app/venera-configs`、`token1008/venera-cn-64bit`、`handahao666-boop/venera_comic_source`、`NONO-ChisaKotegawa/venera-sources`；每项支持「打开」（通过系统浏览器）与「复制」（复制仓库 URL），不自动下载或执行任何脚本。
- 3.2.0 修复条漫滚动：滚动模式沿用页面宽高比（竖屏页宽、整页等比居中），不再切成宽屏窗口；页间不再绘制分隔线，相邻页边界多铺 0.6px 互相覆盖避免接缝；首图解码后锁定列宽并保持视口页内位置。
- 3.2.0 新增快速反馈：阅读窗「反馈」按钮 + 设置页「快速反馈」卡片；类型（问题反馈/功能建议/其他）+ 描述，自动附带版本、设备、系统与当前界面状态；「提交到 GitHub」打开 `https://github.com/xwdjms/xr-comic-viewer/issues/new`（预填标题与正文）并复制内容兜底，「复制反馈」仅复制。不请求任何自建服务。
- 设置页「更新」分组与 `UpdateChecker`、更新检查 ViewModel 调用及对应测试均已删除，应用不请求 GitHub Releases API。
- 新图标为书本 × XR 主题：`icon_3d_layer_0/1.png`、`icon_3d_sdf_0/1.png` 由 `pico-cli project icon create` 生成，`mipmap-xxxhdpi/ic_spatial_launcher.png` 为合成启动器图标；自适应图标 foreground 使用 `icon_3d_layer_1`。
- 3.1.0 本地验收：`clean testDebugUnitTest :app:assembleDebug :app:assembleRelease` 全部成功（11 个单元测试，0 失败）；release APK 为 865,110,534 bytes，debug APK 为 879,755,475 bytes，模型 5 个条目 SHA-256 与源文件一致；release 中按像素哈希确认 5 个新书本图标资源均在包内且不包含旧 foreground；release DEX 中检索不到 `UpdateChecker`、`checkForUpdate`、`检测更新`、`检查更新`、`SourceProbeActivity`。
- 头显实测（B3110）：安装 3.1.0 后验证全新数据默认 `active_source=kanman`，索引顺序为 `kanman, acqq, mkzhan, zymk, comick, ykmh`；模拟旧 3.0.0 状态（`active_source=ykmh`、旧顺序、无布局版本）启动后自动迁移为 `kanman`、`bundled_rules_layout_version=2` 并将 `ykmh` 排到最后。测试结束后头显数据保持在新版默认状态。
- release APK 与所有 `classes*.dex` 均不包含 debug-only 的 `SourceProbeActivity`。
- debug 自检页只存在于 `app/src/debug/`，不会进入 release。

## 发布到 VibeLab 的剩余人工步骤

代码仓库已完成云端打包所需改造；以下步骤需要创作者登录自己的 PICO 账号在平台完成，仓库本身无法代办：

1. 打开中国大陆创作者平台 <https://developer-cn.picoxr.com/vibelab/myapp>，进入「我的作品」→「发布作品」。
2. 技术栈选择 **Android Spatial**，仓库可见性选择公开仓库，填写仓库地址 `https://github.com/xwdjms/xr-comic-viewer` 与完整的 40 位 Commit ID（从 GitHub `main` 最新提交复制；填错或缺位会导致拉取失败）。
3. 填写作品名称「XR漫画阅读器」、一句话简介、应用简介、作品图标，并按上传指南规格上传宣传海报、详情页截图/视频等展示素材。
4. 保存草稿并点击「提交审核」。平台将先基于该 Commit 自动拉取并执行 release 构建校验，通过后进入人工审核；若失败，在「拒绝原因」查看日志后修复并提交新 commit。
5. 后续每次更新都要创建新 commit 并重新提交审核；不要修改包名 `com.xrcomic.viewer`。
