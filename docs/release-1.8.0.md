# 模组更新中心 1.8.0

发布日期：2026-12-06

本次更新正式适配 Salt Player for Windows 1.20.0 与新版 Workshop API（`0.1.0-dev25`），并修复 1.20 下标题栏按钮无法显示的问题。

## 适配与修复

- 适配 Salt Player for Windows 1.20.0 及 Workshop API `0.1.0-dev25`（兼容 1.19.3）。
- 修复升级至 Salt Player 1.20 后顶部标题栏按钮无法显示的问题。
- 改进标题栏按钮的宿主适配方式并加入本地缓存，降低播放器升级后的失效概率。
- 完善插件启停时的资源清理，未授予可选权限时仍可通过配置页与快捷键正常使用。

## 安装

下载 `plugin-dev.saltupdater-1.8.0.spmod`，在 Salt Player 的模组管理中导入并启用。
