# 小红书 · 倍速 / 快进补丁（临时方案）

> **这是临时解决办法，不是官方修复。**
> 新版小红书播放器改用 WebCodecs 解码，以 `MediaStream` 播放（`video.srcObject` 是 `MediaStream`），Chromium 对 `MediaStream` 源的 `<video>` 直接忽略 `playbackRate` 与 `currentTime` —— 所以 Global Speed 等常规倍速插件在小红书上倍速与快进/快退同时失效（[polywock/globalSpeed#909](https://github.com/polywock/globalSpeed/issues/909)）。
> 上游已有适配方案（`wyjBot/globalSpeed` 分支 `fix/xiaohongshu-webcodecs-speed`），但截至 2026-12-19 尚未合并进 v3.4.124 / `master`。**Global Speed 官方带上小红书适配后，请停用并删除本脚本。**

## 安装

[点此直装](https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/xhs-speed-patch/xhs-speed-patch.user.js)。

**先在原扩展里排除小红书（必须）**：在 Global Speed 的弹窗 / 选项里把 `xiaohongshu.com` 设为不运行（站点禁用 / 排除列表）。两个扩展同时接管会冲突——速度互相盖写、操作提示可能错乱。

装好后刷新小红书页面即可，不需要改其他设置。

## 使用

播放笔记视频时，焦点不在输入框内：

| 按键 | 动作 |
|---|---|
| `z` | 倍速 1x ⇄ 2x |
| `c` / `x` | 倍速 +0.1 / −0.1（0.1x – 16x，0.1 网格） |
| `→` / `←` | 快进 / 快退 1 秒 |
| `Cmd + →` / `Cmd + ←` | 快进 / 快退 5 秒 |

- 快进 / 快退支持长按连续走：按住 380ms 后开始，每 120ms 跳一次（≈8.3 次/秒；1s 步进约 8 秒/秒，Cmd 5s 步进约 42 秒/秒），松手即停。
- 长按 `z` / `c` / `x` 不连发，只跳一次（避免误触冲到 16x）。
- 每次操作都会在**屏幕左上角**弹一条半透明提示（`1.5倍` / `快进 1s` / `快退 5s`）：停留 0.9 秒后淡出，连按或长按会原地刷新、不堆叠也不闪烁。
- 控制台亦可调用：`xhsSpeed.set(2)`、`xhsSpeed.seek(10)`、`xhsSpeed.reset()`。

## 设计说明

- **必须 `document-start` 主世界运行**（`@grant none`）：在站点创建播放器之前，把 `Object.prototype` 上 `cmse` 的赋值改写成实例自己的访问器，截获站内播放器引擎（xgplayer + 自研 `cmse` 引擎）；引擎引用是后续所有操作的入口。
- **只对 `MediaStream` 源的播放器走引擎**；普通 `<video>` 路径顺带兼容。
- **每秒校正一次**：站点可能把速度重置回 1，非 1x 时每秒补写。
- **连续快进自跟踪目标时间**：1.5 秒内连续跳转基于上次目标累加，不依赖 `currentTime` 回读（引擎回读可能滞后）。
- **长按用自建定时器**：忽略浏览器原生 `repeat`，手感不随系统「按键重复」设置漂移；输入框内及带修饰键的非方向组合（如 `Cmd+C`）一律放行。
- **操作提示**：独立 Shadow DOM，固定在左上角 16px、`pointer-events:none` 不挡点击；底色 `rgba(18,18,18,.42)`、白字 92%、13px，亮暗画面都不扎眼。停留时长 `TOAST_MS = 900`，可调。
- **`Cmd+方向` 兜底**：万一被浏览器当成前进/后退拦走，把脚本里 `const far = ev.metaKey && isArrow` 的 `ev.metaKey` 改成 `ev.altKey`（改用 `Option+方向`）。

## 已知边界

- 依赖站内内部属性名 `cmse` / `currentPlaybackRate` / 播放器 `currentTime`（来自 #909 的逆向分析）；小红书改内部命名后会静默失效——控制台不再出现 `[xhs-speed] 已截获播放器引擎` 即代表失效。
- 仅在 `xiaohongshu.com` 域名下生效，iframe 内不注入（`@noframes`）。
- 与 Global Speed 并存不冲突：它只管普通 `<video>` 路径，本脚本在小红书只对 `MediaStream` 路径写引擎。
- 需要 Tampermonkey 注入时机足够早（默认即可）；若装完无日志，把 Tampermonkey 设置的注入模式改为 Instant。

## 数据

不发任何网络请求，不读取、不上传任何数据，纯本地运行。
