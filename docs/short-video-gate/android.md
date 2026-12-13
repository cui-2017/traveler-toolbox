# Android 实现要点

> 需求见 [requirements.md](requirements.md)，本文只讲「怎么实现」。
> 端结论：**全链路可行**。但本产品**只用无障碍的「必答」能力，不用「拦死」能力**。

---

## 1. 拦截链

```
AccessibilityService 前台变化
  → 命中 targetApps 且当前无活跃会话
  → 铺全屏闸门（服务内 View，非 Activity）
  → 声明成功 → 落 Session → 拉起目标 App
  → 挂悬浮计时条
  → T0 出提示条 / T0+3min 弹模态续时
  → 结束 → 落 endAt
```

## 2. 三个决定成败的技术选择

| 选择 | 结论 | 理由 |
|---|---|---|
| 闸门用什么铺 | **`TYPE_ACCESSIBILITY_OVERLAY`** | 可信窗口，可高于目标 App 且不触发 `FLAG_WINDOW_IS_PARTIALLY_OBSCURED`。普通 `TYPE_APPLICATION_OVERLAY` 铺满会让抖音按钮失灵 |
| 触发源 | **只用 `AccessibilityService`** | `UsageStatsManager` 轮询慢且国产 ROM 口径有偏差，仅作漏事件看门狗 |
| 悬浮条尺寸 | 40–60dp，`FLAG_NOT_TOUCH_MODAL` | 大尺寸 overlay 会破坏下层交互 |

> 顺序注意：闸门是服务内 View，不是 Activity，所以天然绕开「后台禁止启动 Activity」限制，不需要额外申请 `SYSTEM_ALERT_WINDOW` 的豁免。

## 3. 目录结构

```
app/
├── system/
│   ├── GateAccessibilityService.kt   // 前台判定 + 会话状态机驱动
│   ├── GateOverlay.kt                // 闸门表单（用途 + 时长 + 备注）
│   ├── TimerOverlay.kt               // 悬浮计时条 + 提示条 + 续时模态
│   └── KeepAliveService.kt           // FGS(specialUse) + 常驻通知兜底
├── session/
│   ├── SessionManager.kt             // 状态机 + 会话边界规则 B1–B7
│   └── ExitWatcher.kt                // 离开 60s 判定 + 进程重启补写
├── rules/                            // RuleEngine / RuleFetcher（jsDelivr + 出厂兜底）
├── data/                             // Room: Session / Purpose / RuleCache
└── ui/                               // 引导 / 设置 / 统计
```

**SessionManager 是本项目的心脏**，B1–B7 七条边界规则全在它里面，建议先写它的单元测试再写 UI。

## 4. 基座：Sober（MIT）

| 项目 | 许可 | 可复用什么 | 判断 |
|---|---|---|---|
| [Sober](https://github.com/rishabhx29/Sober) | **MIT** | 无障碍骨架、前台判定、Room、前台服务保活、权限引导 | **首选**，省掉约一半脚手架 |
| [Defang](https://github.com/scandiking/Defang) | GPL-3.0 | `TYPE_ACCESSIBILITY_OVERLAY` 全屏 gate 的写法、防返回键逃逸 | 学结构不粘代码 |
| [Nudge](https://github.com/astraedus/nudge) | GPL-3.0 | 页内浮动计数条 | 借鉴悬浮条 |

**在 Sober 上要改 5 处**：

1. `rules/` 换成 `rules.json` 驱动（Sober 原始是硬编码应用列表）
2. `system/overlay` 从「时长选择器」换成「用途 + 时长 + 备注」表单
3. `system/overlay` 去掉到点硬拦，换成提示条 + 3 分钟后模态的双级流程
4. 新增 `session/SessionManager` 的续时逻辑与 B1–B7 边界
5. 统计页从「时长排行」换成「兑现率 / 续时率 / 按用途拆分」

## 5. 目标 App 包名（待 S3 实测）

| App | 包名 | 状态 |
|---|---|---|
| 抖音 | `com.ss.android.ugc.aweme` | 待实测 |
| 小红书 | `com.xingin.xhs` | 待实测 |
| B 站 | `tv.danmaku.bili` | 待实测 |
| 红果 | `com.phoenix.read` | **未确认** |

`adb shell pm list packages | grep -Ei "aweme|xhs|bili|phoenix|hongguo"`

> 上表只是**默认预置值**。正常流程是让用户在设置页从系统应用列表里勾选（见 requirements §7.7），不靠手抄包名。
> 实现：`PackageManager.getInstalledApplications(0)` + `QUERY_ALL_PACKAGES`（侧载自用不需 Play 审批），配图标、应用名、搜索框，多选后写回 `targetApps`。

## 6. 权限引导（决定能不能用起来）

1. **允许受限设置**（Android 13+ 侧载必做）：设置 → 应用 → 本应用 → ⋮ → 允许受限设置，验锁屏密码
2. **无障碍服务**：上一步不做，这里开关是灰的
3. **悬浮窗权限**：`ACTION_MANAGE_OVERLAY_PERMISSION`
4. **保活三件套**：电池优化白名单 + 自启动 + 最近任务加锁（HyperOS / ColorOS 文案不同）

## 7. 本端验收

- [ ] 连续开关目标 App 10 次，10 次都出闸门
- [ ] 桌面图标 / 最近任务 / 其他 App 内跳转，三种入口都拦得到
- [ ] 闸门状态按返回键无效，且无任何「跳过」入口
- [ ] 切走 30 秒回来 → 同一会话，不重新弹；切走 90 秒回来 → 重新弹
- [ ] 抖音 → 小红书 → 抖音，产生三条独立会话
- [ ] 悬浮条可拖动，不遮挡底部导航
- [ ] 强杀进程后重启，未结束会话被补写，无负时长
- [ ] HyperOS 与 ColorOS 各跑一晚，次日仍能拦截
