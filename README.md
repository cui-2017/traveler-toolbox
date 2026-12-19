# traveler-toolbox

自用小工具合集。一个工具一个目录，独立版本、独立 README；git tag 与脚本版本号严格对应。

## 工具索引

| 工具 | 平台 | 版本 | 用途 | 安装 |
|---|---|---|---|---|
| [bilibili-watchlater](scripts/bilibili-watchlater/README.md) | B 站 · 油猴 | 1.0.0 | 稍后看列表 → 一键复制链接 / 送 AI 总结 | [直装](https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/bilibili-watchlater/bilibili-watchlater.user.js) |
| [xhs-speed-patch](scripts/xhs-speed-patch/README.md) | 小红书 · 油猴 | 1.1.0 | **临时方案**：小红书网页倍速 / 快进快退（Global Speed 适配未合并前的替代） | [直装](https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/xhs-speed-patch/xhs-speed-patch.user.js) |

## 应用

| 应用 | 平台 | 版本 | 用途 | 下载 |
|---|---|---|---|---|
| [short-video-gate](apps/short-video-gate/README.md) | Android · 侧载 | 0.8.3 | 打开短视频前先说「干什么、看多久」，到点只提醒不锁屏 | [APK](https://github.com/cui-2017/traveler-toolbox/releases/download/android-latest/app-debug.apk) |

## 方案文档

尚未落代码的设计稿与可行性评估，不算「工具」，不走 `scripts/` 与 tag 校验。

| 文档 | 状态 | 内容 |
|---|---|---|
| [short-video-gate](docs/short-video-gate/README.md) | 需求定稿 · 安卓 0.8.3 日常可用 | 安卓 / 鸿蒙双端「打开短视频前必须声明目的与预计时长、到点要求重新承诺」的需求规格、可行性、代码量与实施路线 |

## 安装油猴脚本

1. 浏览器安装 [Tampermonkey](https://www.tampermonkey.net/)（Edge / Chrome 扩展商店）
2. 点索引表里的「直装」链接，Tampermonkey 自动弹出安装页
3. 确认安装，回到目标页面刷新

装上之后**不需要再手动更新**：脚本头部有 `@updateURL`，Tampermonkey 会定期比对 `@version`，有新版本自动提示。

## 版本约定

- 每个脚本头部写 `@version`，各自走 semver，互不牵连
- git tag 格式 `<工具名>@<版本>`，例如 `bilibili-watchlater@1.0.0`
- 推 tag 时 CI 会校验 tag 与文件内 `@version` 是否一致，不一致直接 fail
  这是这类仓库最容易翻车的地方：改了代码忘升版本号 → 用户永远收不到更新
- 完整规则见 [docs/conventions.md](docs/conventions.md)

## 新增工具

流程见 [docs/conventions.md](docs/conventions.md) 的「新增一个工具」一节。

## 声明

个人自用工具，按现状提供，不做兼容性承诺。涉及第三方平台接口的部分，仅本地读取本人数据，不采集、不上传。
