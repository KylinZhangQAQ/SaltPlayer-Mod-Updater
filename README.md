# 模组更新中心（Salt Player Mod Updater）

<p align="center">
  <img src="screenshots/social-preview-2.0.0.png" alt="模组更新中心 2.0.0" width="960">
</p>

<p align="center">
  <strong>面向 Salt Player for Windows 的现代插件管理与市场中心</strong>
</p>

<p align="center">
  <a href="https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater/releases/tag/v2.1.0"><strong>下载正式版 v2.1.0</strong></a>
  &nbsp;·&nbsp;
  <a href="docs/release-2.1.0-draft.md">2.1.0 发布说明</a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">更新日志</a>
  &nbsp;·&nbsp;
  <a href="LICENSE">MIT License</a>
</p>

---

**模组更新中心（`updatemod` / `dev.saltupdater`）** 是一个面向 **Salt Player for Windows（SPW）** 的本地插件管理与市场工具。它会自动扫描 `workshop/plugins` 中的已安装模组，对接 GitHub Releases 检查更新，提供多任务并发下载、安全校验、二次确认安装、备份回滚与关闭后自动替换，并内置 **GitHub / Steam 双源插件市场** 与 **节日 / 二十四节气彩蛋系统**。

> **AI 声明 / AI Disclosure**  
> 本项目的插件代码、界面、构建脚本和文档均由 AI 生成；仅使用 SPW Workshop API、PF4J、JNA 等第三方依赖，没有人工编写插件业务代码。

> **版本与兼容性基线**  
> - **当前正式版本**：`2.1.0`（SPW Workshop API `0.1.0-dev25`）  
> - **已验证宿主**：Salt Player for Windows `1.20.0.0` / `1.21.0.0`（支持微软商店版与 Steam 版）  
> - **Steam 工坊说明**：本插件仅在市场中读取 Steam 创意工坊公开元数据并跳转到 Steam 客户端订阅，不绕过 Steam 的授权与下载机制。

---

## 下载正式版

- **最新版本**：[`v2.1.0 — 历史版本下载、Release Notes 确认弹窗与 SPW 1.21 适配`](https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater/releases/tag/v2.1.0)
- **直接下载安装包**：[`plugin-dev.saltupdater-2.1.0.spmod`](https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater/releases/download/v2.1.0/plugin-dev.saltupdater-2.1.0.spmod)（`29.18 MiB`）
- **SHA-256**：`831A66939229BECDD51A12599ADCA9E3FA4B571BA1B9F2BF7E9AC0F691F297F6`

---

## 软件界面展示

### 核心工作区

| 主窗口（已安装插件与详情） | 插件市场（GitHub / Steam 双源） |
| :---: | :---: |
| ![主窗口](screenshots/main-2.0.0.png) | ![插件市场](screenshots/market-2.0.0.png) |

### 设置与 GitHub Token 引导

| 更新中心设置 | GitHub Token 中文获取引导 |
| :---: | :---: |
| ![更新中心设置](screenshots/settings-2.0.0.png) | ![GitHub Token 引导](screenshots/token-guide-2.0.0.png) |

### 2.0.0 节日与二十四节气彩蛋

| 节日与节气统一设置 | 35 个节日支持清单 |
| :---: | :---: |
| ![节日与节气设置](screenshots/easter-egg-settings-2.0.0.png) | ![节日支持清单](screenshots/festival-catalog-2.0.0.png) |

| 春节沉浸式祝福贺卡 | 中秋节沉浸式祝福贺卡 |
| :---: | :---: |
| ![春节贺卡](screenshots/festival-card-spring-2.0.0.png) | ![中秋节贺卡](screenshots/festival-card-midautumn-2.0.0.png) |

---

## 核心功能

### 已安装插件管理与更新

- **自动扫描全部已安装模组**：从 PF4J `MANIFEST.MF` 读取 `Plugin-Id`、`Plugin-Version`、`Plugin-Name`、`Plugin-Provider` 与 `Plugin-Open-Source-Url`；缺少仓库地址时可在详情页手动绑定。
- **GitHub Releases 自动检查**：支持「启动时检查 / 每日检查 / 仅手动」三种模式，可选包含 Pre-release；按语义化版本自动比对，并支持忽略指定版本或永久忽略更新。
- **并发下载与明确反馈**：支持同时下载多个插件，实时展示下载进度与状态；失败时提供清晰的错误代码、中文原因与处理建议。
- **安装前安全校验与二次确认**：安装前校验 ZIP 完整性、路径安全、插件 ID 与版本号一致性及 SHA-256（Release 提供 digest 时），并在弹窗中确认后才执行安装。
- **直接安装 + 关闭后替换兜底**：优先直接替换；若文件正被 Salt Player 占用，自动转入后台安装队列，在播放器退出后备份旧版、解压新版、失败自动回滚，并可按设置自动重启播放器。
- **备份与恢复管理**：可开关备份保留、设置保留份数（1 / 2 / 3 / 5 份）、查看历史备份并一键恢复或清理全部备份。

### GitHub / Steam 双源插件市场

- **双源分组浏览**：同时聚合 GitHub（`salt-player-plugins` topic）与 Steam 创意工坊插件，来源始终清晰分组，不混淆。
- **精准搜索、分类与排序**：支持按插件名称、作者与简介检索；提供分类筛选及「推荐排序 / 最近更新 / 名称 / Star 最多 / 订阅最多」排序，重新搜索或切换分类后列表自动回到顶部。
- **历史版本安装与 README 阅读**：GitHub 插件支持安装最新版或选择任意历史 Release；右侧支持实时预览 README 并可打开独立阅读窗口，所有 Markdown 图片统一使用内置图片查看器查看大图。

### 网络、Token 与多入口

- **GitHub Token 与代理支持**：内置中文 Token 引导与实时校验；代理留空自动跟随 Windows 系统代理，填写 `direct` 强制直连。
- **按需入口**：支持标题栏原生入口按钮（需 `class-transform` 权限）、全局快捷键 `Ctrl+Alt+U`（需 `key-bindings` 权限），以及模组配置页入口。不提供托盘图标。

---

## 2.0.0 特色功能

- **35 个节日 + 24 个中国二十四节气彩蛋**：完整覆盖中国传统节日（含动态除夕计算与南方/北方小年自定义）、中国现代纪念日、国际生活节日及全年 24 节气；用户主动打开插件中心且恰逢当天时自动展示专属贺卡（每年每个节日/节气仅自动展示一次，后台或仅启动播放器时不会打扰）。
- **沉浸式比例缩放贺卡与随时预览**：61 张高清插画支持春节、中秋节等节日多套随机呈现；贺卡遵循普通桌面窗口层级（不强制置顶），拖拽任意边框或角落均可保持画面比例平滑缩放，并可在设置中随时手动预览全部贺卡。
- **全新统一桌面界面**：主窗口、市场、详情、README 阅读器、下载管理、备份管理与设置窗口全面焕新，支持浅色、深色与跟随系统三种主题即时切换。
- **多显示器与高 DPI 适配**：优化 4K / 2K 混合缩放屏幕下的窗口渲染、拖拽流畅度与位置记忆，并提供「恢复默认窗口大小」一键重置主窗口与已打开的次级窗口。
- **自定义字体、缩放与并发控制**：默认字体清晰标注为「默认（跟随系统）」，支持自定义系统字体与 85%–125% 界面缩放、滚动速度实时生效，以及 1–10 个同时下载任务数自定义（默认 3 个）。

---

## 安装与升级

### 首次安装

1. 前往 [v2.1.0 Release 页面](https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater/releases/tag/v2.1.0) 下载 `plugin-dev.saltupdater-2.1.0.spmod`。
2. 打开 Salt Player for Windows，进入 **设置 → 创意工坊 → 模组管理 → 导入模组**。
3. 选择已下载的 `.spmod` 文件并确认导入。
4. 在模组列表中 **启用**「模组更新中心」，并按需勾选权限：
   - `key-bindings`：启用全局快捷键 `Ctrl+Alt+U` 打开更新中心；
   - `class-transform`：在播放器顶部标题栏显示快捷入口按钮；
   - 若暂不勾选上述权限，仍可通过该模组的 **配置 → 打开模组更新中心** 完整使用全部功能。

### 从旧版本升级

- **推荐方式**：在旧版模组更新中心点击「检查全部」在线更新，或下载 `plugin-dev.saltupdater-2.1.0.spmod` 后通过 Salt Player 的 **导入模组** 覆盖安装并重启播放器。
- **配置兼容**：原有仓库映射、GitHub Token、代理、主题、缩放比例与备份设置均会自动保留；旧版默认字体配置会自动平滑兼容为「默认（跟随系统）」，手动选定的自定义字体不受影响。

---

## 设置项说明

可通过主窗口右上角 **设置** 或模组配置页打开「更新中心设置」：

| 设置项 | 默认值 | 说明 |
| --- | --- | --- |
| 自动检查 | 启动时检查 | 启动时检查 / 每日检查 / 仅手动 |
| 包含预发布版本（Pre-release） | 关 | 开启后会检查 GitHub Pre-release 版本 |
| 关闭后安装完成后自动重启 Salt Player | 开 | 仅在文件被占用触发「关闭后安装」时生效 |
| Salt Player 启动时自动打开更新中心 | 关 | 播放器启动完成后自动打开插件中心（不触发自动贺卡弹窗） |
| 显示标题栏悬浮按钮（实验性） | 开 | 在播放器顶部显示快捷入口；关闭后可通过 `Ctrl+Alt+U` 或模组配置页打开 |
| 节日与节气彩蛋 | 开（35 节日 + 24 节气） | 点击「配置与预览」统一开关节日/节气彩蛋、切换南方/北方小年及手动预览全部贺卡 |
| 保留安装备份 / 保留备份数 | 开 / 2 份 | 可选保留 1 / 2 / 3 / 5 份；支持恢复备份、清理全部备份与打开备份文件夹 |
| GitHub Token | 空 | 可选；点击「如何获取 GitHub Token?」查看内置中文引导并在线验证 |
| 代理 | 空 | 留空自动使用 Windows 系统代理；填写 `direct` 强制直连 |
| 同时下载任务数 | 3 个 | 支持 1–10 个并发下载任务，批量更新更高效 |
| 外观主题 | 跟随系统 | 跟随系统 / 浅色 / 深色，切换后即时生效 |
| 界面字体 | 默认（跟随系统） | 支持筛选并切换已安装的系统字体 |
| 字体大小 | 100% | 支持 85%–125% 缩放 |
| 滚动速度 | 72 px | 调整列表简介滚动速度，保存后立即生效 |
| 恢复默认窗口大小 | — | 一键将主窗口及当前已打开的次级窗口恢复至当前显示器默认尺寸并居中 |

---

## GitHub Token 配置

- **为什么要配置**：GitHub 匿名 API 限额为 **60 次/小时**，批量检查更新或频繁搜索插件市场时容易触发 `GH-403-RATE` 限流；配置个人只读 Token 后限额可提升至 **5,000 次/小时**。
- **内置中文引导**：进入 **设置 → GitHub Token → 如何获取 GitHub Token?**，按页面内的 5 步中文指引即可完成创建、权限选择与实时有效性验证。
- **最小权限建议**：
  - **推荐 Fine-grained Token**：Repository access 选择 `Public repositories`（只读），无需勾选任何额外写权限；
  - **兼容 Classic Token**：不勾选任何敏感写权限即可访问公开仓库与 Releases（如需访问私有插件仓库可按需勾选 `repo`）。
- **本地安全存储**：Token 仅保存在您本机 `workshop/data/dev.saltupdater/config.json` 中，仅在请求 GitHub API 时发送至 GitHub，不会上传至任何第三方服务器。

---

## 常见问题

- **提示 `GH-403-RATE`（API 限流）怎么办？**  
  匿名访问达到每小时 60 次上限。在「设置 → GitHub Token → 如何获取 GitHub Token?」中配置个人只读 Token 即可解除限流，或等待提示的恢复时间后再试。
- **下载失败或连接超时怎么办？**  
  检查网络环境或在「设置 → 代理」中留空以自动使用 Windows 系统代理（若无需代理可填写 `direct` 强制直连）；若单个插件下载失败，可直接在详情页重新点击更新重试。
- **提示文件被占用、需要重启 Salt Player？**  
  Windows 下正在加载的插件文件可能被播放器进程占用。确认后插件会自动加入后台安装队列，关闭 Salt Player 后自动完成备份、替换与（可选）重启。
- **更新完成后为什么还是显示旧版本？**  
  直接替换文件不会热重载已运行 JVM 中的旧类，重启一次 Salt Player 即可加载新版本。
- **新安装的插件未自动启用怎么办？**  
  首次从市场安装新插件后，请前往 Salt Player 的 **设置 → 创意工坊 → 模组管理** 手动启用一次；对已安装插件执行更新会自动保留原有启用状态。
- **Steam 创意工坊的插件如何安装？**  
  在插件市场选中 Steam 插件后点击「在 Steam 打开」，在 Steam 客户端订阅即可，本插件不绕过 Steam 下载机制。
- **日志保存在哪里？**  
  日志路径为 `workshop/data/dev.saltupdater/logs/updater.log`。

<details>
<summary>展开查看完整错误代码参考表</summary>

| 代码 | 含义 / 处理 |
| --- | --- |
| `NET-DNS` | 无法解析 GitHub 域名；检查 DNS 或代理 |
| `NET-CONNECT` | 无法连接 GitHub；检查网络或代理端口 |
| `NET-TIMEOUT` | 连接超时；稍后重试或更换代理 |
| `NET-TLS` | TLS 握手失败；检查系统时间或代理 HTTPS 支持 |
| `GH-401` | Token 无效或过期；请重新生成 Token |
| `GH-403` | GitHub 拒绝请求；私有仓库需配置 Token，或当前网络受限 |
| `GH-403-RATE` | API 限额用完；配置 Token 或等待恢复时间 |
| `GH-404` | 仓库或 Release 不存在；检查仓库地址及可见性 |
| `GH-NO-RELEASE` | 没有可比较的 Release；确认仓库已发布带版本号标签的 Release |
| `GH-ASSET-MISSING` | Release 缺少可用的 `.spmod` 或插件 `.zip` 资产；可打开发布页手动查看 |
| `GH-SEARCH` | GitHub 市场搜索返回异常；稍后重试 |
| `STEAM-403` | Steam 暂时拒绝请求；稍后重试或浏览器打开 |
| `STEAM-404` | Steam 工坊页面不存在 |
| `STEAM-JSON` | Steam 详情数据解析失败 |
| `STEAM-IO` | 读取 Steam 工坊失败；检查网络或代理 |
| `MARKET-SEARCH` | 市场搜索失败；检查网络或 GitHub API 限额 |
| `MARKET-INSTALL` | 从市场安装失败；查看日志与 Release 资产 |
| `REPO-INVALID` | 仓库地址格式无法识别 |
| `VER-INVALID` | 当前版本或标签不是可比较的版本号 |
| `DL-404` | 下载地址失效；重新检查或打开发布页 |
| `DL-403` | 下载被 GitHub 拒绝；检查权限或稍后重试 |
| `DL-5XX` | GitHub 下载服务器临时故障；稍后重试 |
| `DL-DISK` | 磁盘空间不足 |
| `DL-SIZE` | 下载大小与 Release 不一致 |
| `DL-HASH` | SHA-256 校验不匹配；重试并核对发布页 |
| `DL-CANCELLED` | 用户取消下载 |
| `PKG-ZIP` | 压缩包损坏或不完整 |
| `PKG-MANIFEST` | 安装包缺少有效 `META-INF/MANIFEST.MF` 插件清单（源码包会被拒绝） |
| `PKG-PATH` | 安装包包含路径穿越或绝对路径，已拒绝 |
| `PKG-ID-MISMATCH` | 包内插件 ID 与当前模组不一致 |
| `PKG-VERSION-MISMATCH` | 包内版本与 Release 不一致 |
| `INS-LOCKED` | 文件被 Salt Player 占用；将自动转为关闭后安装 |
| `INS-DEFER` | 无法创建后台安装任务；检查数据目录权限 |
| `INS-FAILED` | 直接安装失败；请查看日志 |

</details>

---

## 从源码构建

### 环境要求

- **JDK 25 或更高**（`build.ps1` 按 `JAVA_HOME` → 内置工具链 → `D:\JDK26` 顺序查找）
- **Salt Player for Windows `1.20.0.0` / `1.21.0.0`**（用于提供 `compileOnly` 的宿主 Compose Desktop 依赖，不打入插件包）
- 仓库 `tools/` 目录下的编译依赖：`spw-api.jar`（`0.1.0-dev25`）、`pf4j-3.12.0.jar`、`kotlin-stdlib-2.4.20.jar`、`jna-5.17.0.jar`

### 构建命令（Windows PowerShell）

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\build.ps1
```

正式产物输出路径：

```text
build/libs/plugin-dev.saltupdater-2.1.0.spmod
```

使用 `.\build.ps1 -Test` 可生成带时间戳后缀 `-test.yyyyMMddHHmm` 的内部测试包（manifest 版本号保持 `VERSION` 中的正式版本号）。

`build.ps1` 会依次执行：Java 源码编译（`javac --release 25`）→ Kotlin Compose 界面与标题栏钩子编译（`tools/build-kotlin.ps1`）→ 资源复制 → `tools/Build.java` 打包生成 `.spmod`。运行时直接复用 Salt Player 1.20.0 宿主自带的 Compose Desktop 运行环境。

---

## 目录结构

```text
src/main/
  java/dev/saltupdater/
    MainPlugin.java                    插件入口、生命周期、自动检查与快捷键
    ConfigActions.java                 配置页按钮入口
    NativeTitlebar.java                标题栏入口桥接
    core/
      AppPaths.java                    逻辑/物理 workshop 路径（MSIX 兼容）
      ModScanner.java                  扫描模组清单与 .spmod
      Version.java                     宽松语义化版本比较
      GitHubClient.java                GitHub Releases / 搜索 / Token 验证 / 取消令牌
      Downloader.java                  多任务并发流式下载、进度、取消与 SHA-256
      PackageValidator.java            .spmod / 插件 .zip 安全校验与解压
      InstallService.java              直接安装、备份、恢复、回滚与关闭后安装
      UpdateService.java               检查/下载/安装编排与市场安装
      UpdateTaskStateMachine.java      更新任务状态机与异常恢复保护
      SteamWorkshopClient.java         Steam 创意工坊只读浏览与搜索
      ProxySupport.java                自定义代理与 Windows 系统代理检测
      WindowBoundsStore.java           多显示器窗口位置与尺寸记忆
      festival/                        35 个节日目录、离线农历算法与自动触发调度
      solarterm/                       24 节气太阳黄经计算、目录与调度
    ui/
      ProductionWindowCoordinator.java 生产窗口统一协调器与 7 个 WindowRouter
      *Controller.java / *State.java   主窗口、市场、已安装、详情、下载、README、设置状态层
      Theme.java / FontCatalog.java    主题令牌、系统字体枚举与 Markdown 解析
  kotlin/dev/saltupdater/ui/
    UpdateTitlebarHook.kt              宿主标题栏原生入口钩子
    compose/                           2.0.0 全量 Compose Desktop 界面实现
      ComposeMainWindow.kt             统一主窗口（已安装 + 插件市场 + 详情）
      ComposeSettingsWindow.kt         更新中心设置窗口
      ComposeEasterEggSettingsWindow.kt 节日与节气彩蛋统一设置窗口
      ComposeFestivalCatalogWindow.kt  35 个节日支持清单窗口
      ComposeSolarTermCatalogWindow.kt 24 节气支持清单窗口
      ComposeFestivalCardDialog.kt     沉浸式等比例缩放祝福贺卡窗口
      ComposeTokenGuideWindow.kt       GitHub Token 中文获取与验证引导窗口
      ComposeBackupManagerDialog.kt    备份管理与恢复弹窗
      ComposeDownloadManagerWindow.kt  下载管理窗口
      ComposeMarkdownView.kt           Markdown 渲染与内置图片查看器
      ComposeWindowFactory.kt          多显示器 DPI 定位、拖拽与窗口管理
  resources/
    dev/saltupdater/festivals/         37 张高清节日 WebP 插画（含双图随机）
    dev/saltupdater/solarterms/        24 张高清二十四节气 WebP 插画
    preference_config.json             SPW 模组配置页定义
```

---

## 安全、隐私与已知限制

- **权限透明**：仅声明 `key-bindings`（快捷键）和 `class-transform`（可选标题栏按钮）两项按需权限，均可在启用时拒绝而不影响核心功能。
- **本地隐私保护**：仅读写 `workshop/plugins` 下用户确认的插件文件及插件自身数据目录；网络请求仅发往 GitHub 与 Steam 公开接口，不上传本地曲库、插件列表或 Token。Token 仅存于本机 `workshop/data/dev.saltupdater/config.json`，请勿分享该文件。
- **安装包格式限制**：支持 GitHub Releases 中的 `.spmod` 及包含有效 `META-INF/MANIFEST.MF` 与 `classes/` 目录的插件 `.zip`；GitHub 自动生成的源码压缩包（Source code）和缺少插件清单的普通压缩包会被拒绝。
- **版本标签要求**：GitHub Release 标签需为可比较的版本号（如 `v2.0.0`、`1.2.3`）或纯日期标签，`nightly` 等非版本标签无法参与大小比较。
- **自更新说明**：本插件自身对应仓库为 <https://github.com/KylinZhangQAQ/SaltPlayer-Mod-Updater>，支持检查与自更新；由于运行中文件通常被宿主占用，自更新会通过「关闭后安装」在退出播放器后完成替换。

---

## 许可证

本项目代码采用 [MIT License](LICENSE) 开源。SPW Workshop API、PF4J、JNA 等第三方依赖的许可信息见 `tools/` 目录及各自上游仓库。
