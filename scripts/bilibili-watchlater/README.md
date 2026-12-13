# 稍后看 · 复制与送总结

在 B 站稍后看页面右下角加一个悬浮面板：读出全部视频，一键复制纯链接，勾选单条生成 AI 总结指令。

## 安装

[点此直装](https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/bilibili-watchlater/bilibili-watchlater.user.js)。

> 若之前装过 `workbuddy.local` 命名的旧版本，请先在 Tampermonkey 里删掉它 —— namespace 变更后会被识别成两个不同脚本，会并存。

## 使用

| 操作 | 结果 |
|---|---|
| 点右下角粉色「稍」 | 展开面板，列出稍后看全部条目（序号 / 标题 / UP / 时长 / 观看进度） |
| 复制全部链接 | 剪贴板 = 纯 URL 逐行，按 B 站添加顺序 |
| 勾选后「复制选中」 | 只复制勾中的那几条 |
| 单条「送总结」 | 剪贴板 = `用 video-summary 总结这条：<URL>`，粘到对话框即触发总结流程；该条自动灰显标「已总结」 |

## 设计说明

- **走接口不爬 DOM**：取 `x/v2/history/toview/web`，页面改版不影响；还能拿到观看进度（看完 / 看到 62%）
- **面板有标题，复制只给链接**：产物干净，方便整批喂给下游；标题只在面板里帮人辨认
- **已总结记录存本机**：`localStorage` 键 `wb_toview_summarized_v1`，不上传、不同步
- **样式隔离**：全部 UI 在 Shadow DOM 内，不污染也不被 B 站样式污染

## 数据来源

| 用途 | 接口 |
|---|---|
| 主 | `GET https://api.bilibili.com/x/v2/history/toview/web` |
| 兜底 | `GET https://api.bilibili.com/x/v2/history/toview` |

依赖浏览器登录态（`SESSDATA`），不额外索要 Cookie，不落盘。

## 已知边界

- **B 站稍后看上限 100 条**，超出部分由平台截断，任何工具都拿不到
- 失效稿件可能无 `bvid`，这类条目跳过，「送总结」时会提示
- 面板显示 `接口返回 -352` 是 B 站风控，点 ⟳ 重试即可；日常单次全量请求几乎不会触发
- 返回 `-101` 说明当前浏览器未登录 B 站
