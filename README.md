# XR漫画阅读器（xr-comic-viewer）

PICO Spatial（安卓 XR / PICO OS 6）通用漫画阅读器，基于原 `jmviewer-psp` 改造。应用显示名 **XR漫画阅读器**，工程名 **xr-comic-viewer**，独立安装包名 **`com.xrcomic.viewer`**（不覆盖原 `com.jmviewer`）。当前版本 **3.2.0**（versionCode 5）。

<p align="center"><img src="docs/icon-book-3.1.0.png" width="240" alt="XR漫画阅读器 书本主题图标：靛蓝星空中的发光打开书本与全息 XR 光环"></p>

> **不内置 JM，也不绑定固定站点。** APK 内置 **6 条可切换/可删除的公开规则**（看漫画、腾讯漫画、漫客栈、知音漫客、Comick、优酷漫画）；首次安装全部释放到本机并默认启用 **看漫画** 作为首页，用户不需要下载或导入。设置里可以逐个点「使用」切换当前源、删除不想要的源，或点「恢复内置规则」；删光后会回到「还没有添加漫画源」的空页提示。

![空首页：提示添加配置](docs/xr-empty-home.png)

内置/导入规则后的效果：

![导入规则源后的发现页](docs/xr-imported-home.png)

## 3.2.0 更新

- **修复条漫滚动布局**：切到「滚动」不再把窗口拉成 860dp 宽屏，而是沿用当前页面宽高比，保持竖屏页宽、整页在窗口内等比居中连续滚动——一屏能看到完整一页，不再显示不全。长卷列宽在首张图解码后按真实比例锁定并整体重排（视口停在原来的页内位置，画面不跳）。
- **修复页间接缝**：滚动长卷不再在两页之间主动绘制分隔线；相邻页共享边界处多铺 0.6px 互相覆盖，缩放取整不再留下 1px 亮/暗缝。
- **新增快速反馈**：阅读窗右上角新增「反馈」按钮，设置页新增「快速反馈」卡片；选择类型（问题反馈/功能建议/其他）并填写描述后，自动附带应用版本、设备型号、系统版本与当前界面状态（所在章节、页码、阅读模式）。一键「提交到 GitHub」会打开本仓库新建 Issue 页面并复制反馈内容兜底，也可以点「复制反馈」直接发给开发者；不依赖自建服务器。
- **滚动拖拽跟手**：拖拽滚动按长卷在画面区内的实际显示宽度换算，列两侧留白时不会出现拖一半才动的情况。

## 3.1.0 更新

- **看漫画成为首页**：内置规则顺序调整为「看漫画、腾讯漫画、漫客栈、知音漫客、Comick、优酷漫画」，首次安装默认启用看漫画；旧版本升级时会一次性把旧默认源「优酷漫画」迁移到看漫画并重排列表，用户手动选过的其他源会被保留。
- **优酷漫画移到列表最后**：保留规则与功能，只调整内置顺序。
- **移除检查更新**：设置页不再显示「更新」分组与「检测更新」按钮，代码中删除 `UpdateChecker`、相关 ViewModel 调用和单测，应用不再请求 GitHub Releases API。
- **内置规则仓库入口**：设置页新增「规则来源（仓库）」，内置 `venera-app/venera-configs`、`token1008/venera-cn-64bit`、`handahao666-boop/venera_comic_source`、`NONO-ChisaKotegawa/venera-sources` 四个公开仓库链接，每个都支持「打开」和「复制」，用户可继续在仓库中找单个 `.js` 规则并回到上方导入。
- **全新书本 × XR 图标**：靛蓝星空与柔和径向光晕上，一本打开的书展开发光书页，青紫全息 XR 光环从书脊升起，配暖橙书签与星芒；使用 `pico-cli project icon create` 生成 3D 图层、SDF 与自适应图标资源。交付预览见 [docs/icon-book-3.1.0.png](docs/icon-book-3.1.0.png)。

## 本次改造

- **彻底移除内置 JM 源与运行时**：删除了内置站点入口、登录/收藏/线路设置，以及 JM 客户端、解析器、加密和切片还原代码；启动时不再创建任何默认客户端，也不会访问默认站点。
- **开箱内置 6 条规则由用户选择**：APK 的 `assets/rules/` 包含 `kanman.js`、`acqq.js`、`mkzhan.js`、`zymk.js`、`comick.js`、`ykmh.js`，首次安装全部释放到 `files/sources/` 并按顺序展示，默认启用 **看漫画** 作为首页。发现页顶部和设置页都能切换；设置里可删除/恢复，只自动铺一次，删光后显示空配置引导。
- **空配置引导**：当用户删除了所有规则时，发现页显示「还没有添加漫画源」和「去设置添加漫画源」按钮；搜索页同样提示先到设置添加规则。
- **自由规则导入**：设置 → 漫画源，支持粘贴 `.js` 脚本内容或填脚本 URL 导入；同 key 重复导入会替换更新，可切换、删除；导入成功后自动启用。支持 Venera 兼容 `class Xxx extends ComicSource`。
- **统一规则源层**：搜索、发现、详情、章节图片、图片请求头、只读评论全部走用户导入源。
- **无登录、本地收藏**：不需要账号；详情页收藏只写本机 `library.json`，书库「本地收藏」页签可查看/移除。
- **保留原阅读能力**：PICO Spatial 多窗口与三栏详情、翻页/双页/条漫滚动、实时 3D（ZipDepth ONNX + QNN/CPU 回退）、分镜与局部 3DGS、章节下载离线阅读、历史与进度。
- **3DGS / SHARP 模型已随 APK 内置**：`pe.bin`、`ie.bin`、`rest_a.bin`、`rest_b.bin`、`rest_c.bin` 共 5 个 V81 预编译权重（约 739 MB）以小于 50 MB 的分片保存在 `model-parts/v81/`；Gradle 构建时自动合并并打进 APK 的 `assets/models/v81/`。首次启动自动释放到应用的 `qnn_bin/v81/` 目录，已有且大小一致时跳过；分镜/3DGS 不再向用户提示下载模型，也不依赖 ModelScope/HuggingFace 网络。代价是 release APK 约 865 MB，首次安装需留出约 0.9 GB 存储空间。
- **书本 × XR 新图标**：启动器与 PICO Spatial 3D 图标换成打开的书本、全息光环与书签主视觉；图标源文件在 `docs/icon-book-3.1.0.svg`，旧版 “XR COMIC” 与 JM 图标资源已移除。

> 说明：以上 6 条均为随包规则，不涉及任何 JM 代码；仍可通过设置导入更多规则。头显上的 `com.xrcomic.viewer` 首次安装会自动铺齐 6 条并默认启用「看漫画」；旧安装升级后也会迁移到「看漫画」并把「优酷漫画」排在最后。

## 随包内置的 6 条实测可用规则

下面规则来自公开的 [Venera 配置库](https://github.com/venera-app/venera-configs) 与 [venera-cn-64bit](https://github.com/token1008/venera-cn-64bit)，全部已在头显上实测搜索/发现 → 详情 → 章节 → 图片下载解码：

| 内置源 | key | 实测摘要 |
|---|---|---|
| 看漫画（默认首页） | `kanman` | 发现 25 条，目录 75 话，内页 1000×1671 成功 |
| 腾讯漫画 | `acqq` | 发现 30 条、搜索 24 条，内页 800×1101 成功 |
| 漫客栈 | `mkzhan` | 发现 30 条 / 共 1380 条，目录 56 话，内页 800×1131 成功 |
| 知音漫客 | `zymk` | 发现 17 条，目录 28 话，内页 1000×1400 成功 |
| Comick | `comick` | 发现 92 条、搜索 50 条，内页 728×1092 成功 |
| 优酷漫画（列表最后） | `ykmh` | 搜索「海贼王」4 条，139 页，图片 900×1300 成功；发现页走搜索 |

### 默认首页：看漫画（kanman）

- 规则地址：`https://raw.githubusercontent.com/token1008/venera-cn-64bit/main/sources-direct/kanman.js`
- 实测：发现页 25 条 → 打开作品 → 目录 75 话 → 内页图片下载解码成功（示例 `1000×1671`）。
- 内置脚本：[kanman.js](app/src/main/assets/rules/kanman.js)

### 优酷漫画（ykmh）——已移到列表最后

- 规则地址：`https://raw.githubusercontent.com/venera-app/venera-configs/main/ykmh.js`
- 实测：搜索「海贼王」返回 4 个结果 → 打开《海贼王-熊猫人历险记》→ 目录 2 话 → 第 1 话 139 页 → 封面与内页图片下载成功（示例页 `900×1300`）。
- 注意：该源当前发现栏目返回空，**请用「搜索」找作品**；部分图床是 HTTP，应用已允许明文请求。
- 内置脚本：[ykmh.js](app/src/main/assets/rules/ykmh.js)

### 2. Comick（comick）——英文为主，发现页完整

- 规则地址：`https://raw.githubusercontent.com/venera-app/venera-configs/main/comick.js`
- 实测：发现页返回 92 部 → 搜索「one」返回 50 条 → 打开作品 → 目录 18 话 → 第 1 话 94 页 → 内页图片下载解码成功（示例 `728×1092`）。
- 内置脚本：[comick.js](app/src/main/assets/rules/comick.js)

### 更换或增加其他规则

1. 打开 **XR漫画阅读器** → 设置 → 漫画源。
2. 设置页的 **「规则来源（仓库）」** 已内置 4 个公开规则仓库：`venera-app/venera-configs`、`token1008/venera-cn-64bit`、`handahao666-boop/venera_comic_source`、`NONO-ChisaKotegawa/venera-sources`。可直接点「打开」在浏览器查看，或点「复制」复制仓库地址。
3. 进入仓库后选单个 `.js` 规则，把 Raw 地址粘贴到上方「规则脚本 URL」点「从链接导入」；或复制脚本全文粘贴到「导入脚本」。
4. 成功后会自动启用；回到发现/搜索页即可使用。
5. 若头显无法直接访问 `raw.githubusercontent.com`，可在能访问 GitHub 的电脑上打开规则地址，保存 `.js` 后通过粘贴导入。默认的看漫画及另外五条规则已经随 APK 内置，无需这一步。

> 说明：其他站点规则（如 MangaDex）当前可能受站点 Cloudflare/Edge Challenge 限制而无法直接用；Manhuaren 规则在当前版本实测返回空结果。只把经过验证的规则放在上面作为推荐。

## 规则兼容范围

当前实现按 Venera API 1.7 兼容层提供：

- `explore`（`multiPartPage` / `singlePageWithMultiPart` / `multiPageComicList` / `mixed`）。
- `search.load` / `search.loadNext`、`optionList` 默认选项。
- `comic.loadInfo`、`comic.loadEp`；章节 Map / 分组 / 数组 / `order` 归一化为目录。
- `onImageLoad` / `onThumbnailLoad`（URL 重写与请求头）、`onImageLoad` 应用到章节每一页。
- 只读 `comic.loadComments`、`init()`、`settings` 默认值。
- `Network.*`（含 `fetch` / `fetchBytes`，字节往返已验证）、`Convert`（UTF-8/GBK、Base64、MD5/SHA/HMAC、AES 解密等）、`HtmlDocument` / `HtmlElement` / `HtmlNode`（Jsoup）、`ComicSource` 本地数据存取。

已知限制：

- 不做账号登录、验证码、Cloudflare/Edge Challenge 或浏览器交互；必须登录的源不可用。
- `modifyImage`（源内 JS 自定义图片像素重排）尚未接入通用图片链路；普通图片 URL 与请求头不受影响。
- 只支持 Venera JS 漫画源，未接 Legado JSON 小说源或小说阅读器。
- 评论为只读，发表入口改为提示；无账号与本机收藏无关。
- `_venera_.js` 只是规则 API 兼容层，不是安全沙箱；请只导入可信脚本。

## 开源方案参考

| 项目 | 作用 |
|---|---|
| [Ciallo-Reader](https://github.com/roxycon-dev/Ciallo-Reader)（MIT，Kotlin/Android） | 主架构参考：Venera JS 源 QuickJS 宿主、HTML 桥、章节 Map 归一化与导入预览。 |
| [Yomari](https://github.com/aaa0820/yomari)（MIT，Tauri/Rust） | 备选方案调研：确认 Venera JS 是现成的规则扩展漫画源格式。 |
| [Venera 配置库](https://github.com/venera-app/venera-configs) | `_venera_.js` 运行时定义（GPL-3.0）及社区规则脚本来源。 |

## 项目结构（规则源相关）

```
app/src/main/java/com/jmviewer/
├── source/
│   ├── SourceManager.kt          # 6 条内置可删/可恢复规则 + 用户导入；删光时返回空状态
│   ├── VeneraJsRuntime.kt        # QuickJS 执行与结果归一化
│   ├── JsHost.kt                 # HTTP / Cookie / Convert / HTML / 存储
│   ├── JsHtmlStore.kt            # Jsoup HTML DOM 桥
│   └── QuickJsAsyncLifecycle.kt  # quickjs-kt 异步任务收尾
├── data/
│   ├── LibraryStore.kt           # 本地收藏 / 下载 / 历史 / 进度
│   └── DownloadService.kt        # 规则源章节下载
├── ui/CoverRequests.kt
└── ui/screens/                   # 空状态、源切换、源管理、本地收藏
app/src/main/assets/venera/
├── _venera_.js                   # Venera API 定义（GPL-3.0）
└── xr_bridge.js                  # 同步宿主桥与兼容覆盖
app/src/debug/.../SourceProbeActivity.kt  # 仅 debug 的端到端自检
model-parts/v81/                  # 模型分片（每个 < 50 MB），构建时合并，无需手工解压
```

## 构建与测试

环境：JDK 17+（本机用 JDK 21 验证；PICO VibeLab 云端为 JDK 17）、Android SDK 35、Gradle Wrapper 8.13、AGP 8.13.2。`local.properties` 写 `sdk.dir=<Android SDK>`，仅本地使用且不入库；云端通过 `ANDROID_HOME`/`ANDROID_SDK_ROOT` 找到 SDK。

仓库不保存完整的 739 MB 模型权重，只保存 `model-parts/v81/*.bin.NNN` 共 19 个分片（最大 40 MiB）。`:app:mergeBundledModels` 会在构建时把它们流式拼回 `app/build/generated/bundledModels/assets/models/v81/*.bin`，无需 Node 或外部命令。

```bash
./gradlew testDebugUnitTest
./gradlew :app:assembleDebug

# VibeLab 云端同款发布构建（只需这一条，产出唯一一个未签名 release APK）
./gradlew assembleRelease
```

输出：

- debug：`app/build/outputs/apk/debug/app-debug.apk`
- release：`app/build/outputs/apk/release/app-release-unsigned.apk`（由 VibeLab 平台统一签名，仓库不配置签名）

发布到 PICO VibeLab 的逐项自查见 [docs/VIBELAB_SUBMISSION.md](docs/VIBELAB_SUBMISSION.md)。

Debug 端到端自检（模拟器）：

```bash
adb shell am start -n com.xrcomic.viewer/com.jmviewer.debug.SourceProbeActivity \
  --es url http://10.0.2.2:8765/rules/ykmh.js --ez live true --es keyword 海贼王
adb shell run-as com.xrcomic.viewer cat files/xr_probe_result.txt
```

## 第三方与许可

- 参考 Ciallo-Reader（MIT）思路重写宿主与桥接层，详见 `THIRD_PARTY_NOTICES.md`。
- `app/src/main/assets/venera/_venera_.js` 来自 `venera-app/venera-configs`，GPL-3.0；再分发请遵守其许可。
- 社区规则脚本版权归各原作者；6 条随包内置规则可由用户删除与恢复，详见 `THIRD_PARTY_NOTICES.md`。
- 原 `jmviewer-psp` 代码版权归原作者所有。
