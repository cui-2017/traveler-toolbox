# 闸口 · Android 实现说明

> 给接手的人（或另一个会话）看：**为什么这么写**，比写了什么更重要。
> 需求与验收标准在 `docs/short-video-gate/requirements.md`；这里只讲实现。

## 1. 一句话架构

一个**无障碍服务**做全部判断与绘制：它监听前台变化，需要时在自己进程里叠一层 `TYPE_ACCESSIBILITY_OVERLAY` 窗口（闸门/计时/提示），会话数据存 `SharedPreferences`。
没有 Activity 常驻、没有 Service 之外的后台、没有数据库、没有第三方库。

```
GateService（AccessibilityService，核心，1400+ 行）
├── 前台识别      事件驱动 + 15 秒主动探针
├── 会话状态机    无会话 → 闸门 → 计时 → 到点提醒 → 结束
├── 窗口           闸门 / 计时条 / 提示条 / 卡片（都在 Overlays 里造）
├── 落库           SessionStore（SharedPreferences + JSON 数组）
└── 通知           常驻通知（可选形态）

MainActivity（三栏：应用 / 统计 / 设置，全代码拼 UI）
GateActivity（从主页点某行时的手动闸门，复用 Overlays.gate）
AppPickerActivity（勾选目标应用）
EndActionReceiver（通知上的「＋5 / 结束」）
```

## 2. 会话状态机

| 状态 | 进入条件 | 出口 |
|---|---|---|
| `idle` | 无 active 会话 | 目标 App 到前台 → `gate` |
| `gate` | 目标 App 到前台且无会话 | 声明完成 → `timing`；取消/返回 → `idle` |
| `timing` | 已在闸门声明用途与时长 | 到点 → `warned`；主动结束/离开/锁屏过久 → `done` |
| `warned` | 已过 `monoPromise` | 提示条 20 秒自动消失；再过 3 分钟 → `escalated` |
| `escalated` | 超时 3 分钟 | 出卡片；续时 → 回到 `timing`；结束 → `done` |
| `done` | `endAt` 已写 | 开新会话或 `idle` |

**只在 `timing` 里计时**。`gate` 不计时（还没承诺），`warned` 之后继续计时（超时也要记账）。

**一段会话覆盖整个「目标应用集合」**（0.10.4 起）：在 A 声明后切到同在拦截列表的 B，**不结束、不重问、不重算**——只有 `active.lastPkg` 换成 B（仅供显示），`monoStart` / `appPkg` / 承诺时间都不动。只有切到**不在集合里**的应用（桌面、微信等）才起 60 秒离开判定。所以 `handleForeground` 的 target 分支里**绝不能**再出现 `endSession("left")`；判「人还在不在」一律用 `targets.contains(pkg)` 而不是 `pkg.equals(active.appPkg)`。

## 3. 六个关键机制（改动前务必读）

### 3.1 前台识别：事件驱动 + 主动探针

- 被动：`TYPE_WINDOW_STATE_CHANGED` 事件给出包名
- 主动：`tick` 每 15 秒调 `foregroundByWindows()`，用 `getWindows()` 取 **只有一个 `TYPE_APPLICATION` 类型**的窗口包名，并排除自己、输入法、无 launcher 入口的包

**为什么两套**：这台机器的桌面启动器**不派发窗口事件**，只靠被动会漏掉「关掉 App」这种场景，会话会一直挂着。主动探针是补这个洞的。

**坑**：`getWindows()` 列表里状态栏、输入法都在最前面，不过滤类型就会永远读到 `com.android.systemui`，探针等于失效。

### 3.2 会话结束的五条路径

| 路径 | 触发 | 备注 |
|---|---|---|
| 离开 60 秒 | 探针或事件发现前台**任何一个目标应用都不在** | `scheduleLeave()`；探测命中到真正结束最坏约 90 秒 |
| 切到另一个目标 App | 不再结束会话（0.10.4） | 只改 `active.lastPkg`，计时连续，`endSession` 不走这条路 |
| 锁屏过久 | 暂停超过 5 分钟 | `endSession("left")`，并把 `startAt` 顺延，锁屏时长不计入实际 |
| 进程被杀 | 服务重连时 `closeOrphans()` | 把 `endAt=0` 的补成 `crash` |
| 从列表移除该应用 | `dropSessionFor(pkg)` | 用 `removed`，不会把人拽回主页 |

### 3.3 锁屏：暂停，不是结束

`SCREEN_OFF` → 记 `pausedAt`、停 tick；**真正解锁**（`ACTION_USER_PRESENT`，或窗口事件时屏幕亮且 `keyguard` 已消失）才结算：差值 `< 5 分钟` 就把 **四个时钟一起 +d** 后继续，否则 `endSession("left")`。

**只看 `SCREEN_ON` 不够**（0.10.4 的坑）：通知/抬手亮屏也会发 `SCREEN_ON`，那时锁屏还在，却被当成了「人回来了」，把 5 分钟阈值反复清零 → 锁屏再久也不结束。所以 `resumeFromPause()` 首行判 `keyguardLocked()`，锁屏期间一律不动。

**四个时钟必须一起顺延**：`monoStart`、`monoPromise`（显示用）、`active.startAt`、`active.promisedEndAt`（落库用）。少一个就会出现「显示对、统计错」或者反过来。

`handleForeground` 里对 `paused` 有早退：锁屏期间的窗口事件（锁屏界面/SystemUI）不是「离开」。个别 ROM 不派发 `SCREEN_ON`，那里用 `screenInteractive()` 兜底恢复。

### 3.4 手动结束后不再静音（0.10.5 起）

`endSession("manual")` 跳主页看小结，按返回回目标 App 时**会重新弹门**——用户明确要求「停止后再进来要重新问用途和时长」。因此删掉了原来的 8 秒 `mutePkg` 压门。
`mutePkg/muteUntil` 机制与 `handleForeground` 里的判断保留（当前路径不再写入，恒为空）。

**历史教训**：8 秒静音窗口会吞掉「结束→看小结→按返回」的快速返回（2–6 秒），表现为「有些时候回抖音不弹门」；不要用时长去猜用户意图，直接按「结束即结束」处理。

### 3.5 续时：只增不减

```java
long base = Math.max(monoPromise, SystemClock.elapsedRealtime());
monoPromise = base + min * 60_000L;      // 不是 now + min
```

用 `now + min` 的话，10 分钟刚开就点 3 次 +5，上限会变成「现在+5」= 比原来还短。
上限 3 次；达到后浮层上的「＋5」隐藏，而不是让它变成「结束」。

### 3.6 两套时间基准

| 基准 | 用在哪 | 为什么 |
|---|---|---|
| `SystemClock.elapsedRealtime()`（单调） | 计时比较、显示「已用/承诺」 | 用户改系统时间不能影响已用时长 |
| `System.currentTimeMillis()`（墙钟） | 落库的 `startAt/endAt`、统计按天分桶、通知 chronometer 起点 | 需要绝对时间 |

两者混用会出错：例如通知的 chronometer 起点必须换算成墙钟 `setWhen(now - (elapsed - monoStart))`，否则改时间后切形态，分钟数会跳。

## 4. 浮层

| 形态 | 实现 | 约束 |
|---|---|---|
| 闸门 | 全屏 FrameLayout + ScrollView（内容可滚） | 必须有「算了，不看了」和返回键出口 |
| 计时条 | 小窗口，可拖动，6 秒无操作自动收回 | 松手吸附左右边缘 |
| 球 / 胶囊 | 48dp 圆 / 96×32 胶囊，只显示分钟 | 点击展开成计时条，长按结束 |
| 提示条（到点） | 顶部一条，20 秒自动消失 | **不遮不挡，可以不理会** |
| 卡片（超时3分钟） | 屏宽 80% 的小卡片，窗口本身透明 | **不是锁屏**，点「再看5分钟」立即消失 |
| 常驻通知 | chronometer 自动走秒 + 两个 action | 权限被拒要回落球态，不能什么都不显示 |

> **形态红线**（需求 §5.1）：禁止锁屏、黑屏、全屏覆盖、强制退出目标 App。任何改动都不能越这条线。

## 5. 数据

`SharedPreferences("gate")`：

| key | 类型 | 含义 |
|---|---|---|
| `targets` | JSON 数组 | 目标应用包名，**顺序即列表显示顺序** |
| `sessions` | JSON 数组 | 会话记录，保留最近 500 条 |
| `enabled` | boolean | 总开关 |
| `overlay_shape` | string | `ball` / `pill` / `notify` |
| `indicator_pos` | string | 浮层位置（含记录时的屏幕尺寸，用于转屏换算） |

`sessions` 每条的两层包名：

- `appPkg`：**发起这次会话**的应用（网页会话是 `web:` + host）。统计、每应用当日数字、「上次」回显都只按它归集，整段会话不拆分。
- `lastPkg`：**现在人在哪个目标应用里**，只用于显示（浮层/计时条/通知标题/主页卡的应用名）。目标应用之间互切只改它。缺这个字段的旧记录在 `fromJson` 里回落到 `appPkg`。

## 6. 统计口径（三处必须一致）

- `counted(s)`：`endAt > 0 && !"forceEnd".equals(exitReason)`——`forceEnd` 是关开关/试弹结算产生的，算进去会污染数据
- `isHonest()`：`actualMin <= budgetMin * 1.2`，**不含续时**（续过的会话永远算不诚实，这是有意的，统计文案要说明）
- 「今天」从 00:00，「本周」从周一 00:00（`(DOW+5)%7` 回退，周日 DOW=1 要回退 6 天）
- **一段会话只归 `appPkg`**：`lastPkg` 中途换过多少个应用都不影响归集。这是**有意为之**——同一段连续使用按多个应用拆分会把分钟数重复计一遍，「今天共多少分钟」立刻失真。要做「多应用归集」得先定好拆分规则，这一版不做。

## 7. 构建与发布

- CI：`.github/workflows/android-build.yml`，push 到 `main` 即构建
- 签名：secret `DEBUG_KEYSTORE_B64` 还原成 `keystore.jks`，**缺失时构建直接失败**（宁可不发版，也不发签名不一致的包）
- 发布：滚动 Release `android-latest`，固定下载链接
- 校验：解析 APK 的 v2/v3 签名块，取证书 SHA-256 与密钥证书指纹逐字节比对；不要用「压缩包里有没有 META-INF/*.RSA」判断（minSdk≥24 的包没 v1 签名，会误判成未签名）

## 8. 已知限制

| 限制 | 原因 | 影响 |
|---|---|---|
| 检测离开最慢约 90 秒 | 探针 15 秒节拍 + 60 秒宽限 | 划掉 App 后计时会多跑一会儿 |
| 拖动排序不能滚屏 | 自己实现的触摸拖动，没做边缘自动滚动 | 应用多到超过一屏时拖不远 |
| 无障碍描述含「可查看屏幕内容」 | `canRetrieveWindowContent=true`（主动探针需要） | 系统设置里的描述偏重；代码只取包名 |
| 无 Room / 无 ViewModel / 无 AndroidX | 刻意的：减少依赖，保证 CI 能构建 | UI 全代码拼，改界面较啰嗦 |
| 只处理 `TYPE_WINDOW_STATE_CHANGED` | 事件类型越多越耗电 | 部分 App 内部切换可能不触发 |

## 9. 改动危险区（踩过的都在这）

1. **`handleForeground` 的去重**：不要退回「`pkg` 没变就 return」，那会让同包事件永远被吞
2. **`render()` 里的 `sorting`**：必须带 `if (tab != TAB_APPS)` 判断，无条件重置会让「拖一次就退出排序」
3. **触摸回调里不要重建视图树**：`view.post(...)` 推迟，否则「松手就闪退」
4. **`Switch.setChecked` 要在 `setOnCheckedChangeListener` 之前**
5. **`PendingIntent` 的 requestCode 要区分**（内容 / ＋5 / 结束 各一个）
6. **两个 `PendingIntent` 用途不同但 action 相同会互相覆盖**
7. **闸门窗口不要改小**：曾为「全面屏手势可划走」让出底部手势区，代价是底部露出画面、横屏更挤，且收益仅是多一种退出方式；已回退。闸门必须全屏，出口是界面里的「算了，不看了」

## 10. 验收清单（每次改完跑一遍）

1. 打开目标 App → 立刻弹闸门（不用反复试）
2. 声明后 → 计时浮层出现，数字在走
3. 到点 → 顶部提示条，20 秒消失；超 3 分钟 → 卡片
4. 点「结束」→ 回主页看小结 → 按返回回目标 App → **应重新弹门**（0.10.5 起）
5. 锁屏 30 秒 → 回来接着计时，不弹门；**锁屏 >5 分钟 → 解锁后会话结束**
6. 划掉目标 App → 90 秒内会话自动结束
7. 设置里切三种形态 → 互相切换干净，无残留
8. 排序拖动 → 不崩，顺序落库，进选择页保存后顺序不丢
9. A 声明 10 分钟 → 切到同在列表的 B → **不弹门、计时接着走、名字变 B**；B→A 同理；A→桌面仍 60 秒判结束

## 11. 下一步（等实际使用一段时间再定）

- 统计图表化（当前是数字卡片）
- 常用自定义用途记忆
- 拖动排序的边缘自动滚动
- 鸿蒙端（`docs/short-video-gate/ohos.md`，需先有华为开发者账号与 DevEco 环境）
