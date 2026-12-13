# HarmonyOS 实现要点

> 需求见 [requirements.md](requirements.md)，本文只讲「怎么实现」。
> 端结论：**半可行，但对本产品够用**。形态是「换入口 + 实况窗胶囊」，不是系统级拦截。

---

## 1. 为什么拦不住，以及为什么这不重要

| # | 事实 | 后果 |
|---|---|---|
| 1 | 三方无「前台包名」公共 API；`@ohos.bundlestate` 属 `system_basic` | **无法做「打开即拦」** |
| 2 | `AccessibilityExtensionAbility` 三方基本关闭，且需 ACL + 上架审核 | 无障碍这条路对个人自用是死的 |
| 3 | HarmonyOS 6 不允许自由安装 HAP，必须调试签名 + 设备 UDID 注册 | 能装，但换机/证书到期要折腾 |

**但这不构成缺陷**：本产品是自愿承诺型，用户本来就没打算绕。从入口进来必答、胶囊一直挂着，目标即达成。
**已知绕过路径**（接受，不修）：应用搜索、最近任务、分屏、智慧多窗、其他 App 内跳转。

## 2. 显示形态：只走实况窗胶囊

| 方案 | 覆盖在抖音之上 | 个人侧载可得性 | 判定 |
|---|---|---|---|
| **实况窗胶囊** | 否（状态栏 / 锁屏 / 通知中心） | 先开通权益调测，正式权限 7 工作日评审 | ✅ **唯一采用** |
| 闪控球 `floatingBall` | 是 | 场景白名单不含本用途 | ❌ 已排除 |
| 普通子窗口 `createSubWindow` | 否，随主窗隐藏 | 无门槛 | ❌ 无效 |

**2026-12-13 实测：MatePad mini 状态栏能正常显示实况窗胶囊，方案成立。**

## 3. 实况窗限制（写代码前必须知道）

- 官方 13 场景含「**计时**」，有专用模板，直接套
- **只有应用在前台时才能创建**；本地更新依赖进程存活
- 单个实况窗**最长 8 小时**；**超 2 小时未更新** → 胶囊隐藏只留通知中心；**超 4 小时** → 判定结束并清除
- 流控：创建 10 次/秒、更新 20 次/秒 —— 60 秒更新一次绰绰有余
- 权益两级：先「服务权益」调测，验收后申请「正式权限」
- 用户可随时删掉实况窗，删掉后不再展示

## 4. 侧载前提（首次一次性，约半天）

1. 注册华为开发者账号（个人、实名，免费）
2. AGC 建项目与 APP ID
3. DevEco「自动签名」→ 自动申请调试证书与 Profile，并注册设备 UDID
4. 平板开开发者模式 + USB 调试，连一次电脑

之后普通改动直接 Run。**证书到期需重签**，不重签 App 直接停用。

## 5. 目录结构

```
entry/src/main/ets/
├── entryability/EntryAbility.ets
├── pages/Index.ets            // 闸门：用途 + 时长 + 备注
├── pages/Stats.ets            // 兑现率 / 续时率 / 按用途
├── manager/
│   ├── LiveViewController.ets // 实况窗：创建 / 每分钟更新 / 结束
│   ├── LaunchManager.ets      // startAbility 优先，openLink 兜底
│   ├── SessionManager.ets     // 状态机 + B1–B7 边界（用 AppStorage 保持）
│   └── RuleManager.ets        // 拉 JSON、解析、出厂兜底
└── model/
```

**不做 `FloatViewManager`**——原方案那段是无效代码。

## 5.1 应用选择器（F11 在鸿蒙上的唯一可行形态）

**鸿蒙不允许三方应用枚举已安装应用**：`bundleManager.getAllBundleInfo` 是系统 API，`ohos.permission.GET_INSTALLED_BUNDLE_LIST` 是 `system_basic`。自己写「已装应用列表」这条路是死的。

可行方案是**拉起系统应用选择器**：

| 项 | 内容 |
|---|---|
| 接口 | `antifraudPicker.selectFraudApp`（DeviceSecurityKit，API 19 起，手机 / 平板） |
| 返回 | 用户勾选后的 `bundleName` + `label`，单次最多 50 个 |
| 权限 | ACL `ohos.permission.USE_FRAUD_APP_PICKER`（`system_basic`） |
| 拿得到吗 | **调试签名不校验 ACL 用途**，DevEco 自动签名会把 ACL 写进调试 Profile 的 `acls.allowed-acls`；社区已有同类开源项目真机验证（ArkClash ADR-0045，HBP-AL00 / API 26） |
| 不可用时 | 设备无 `SystemCapability.Security.Antifraud` 则接口返回 `1017600002`，UI 隐藏入口，退回「手填包名 / 模板列表勾选」 |

> 结论：**鸿蒙端也能做到「从已装应用里点选」**，不需要用户抄包名。这是 S1 设备注册之后的第二个验证项。

## 6. 流程（顺序不能错）
```
写记录 → 创建实况窗 → startAbility 拉起目标 App
```

实况窗创建要求调用方在前台，所以**必须先创建再跳转**。跳转失败则收掉实况窗并回滚会话（B5）。

## 7. 拉起目标 App 三级兜底

1. **显式 Want**：`startAbility({ bundleName: 'com.ss.android.ugc.aweme.harmony', abilityName })`
   —— 抖音鸿蒙版**未公开 Ability 名**，需 `hdc shell bm dump -a` 查实际导出组件
2. **`openLink` + Deep Link**：`aweme://`，`module.json5` 声明 `querySchemes: ["aweme"]`，先 `bundleManager.canOpenLink` 校验
3. **失败兜底**：不静默失败——弹提示、收实况窗、写 `exitReason: 'launchFailed'`

> `openLink(..., { appLinkingOnly: true })` 要求目标有 App Linking 匹配，抖音大概率没有，这是原方案的主要失败点。

## 8. 计时与异常

- 计时更新：定时器 60s 一次 `updateLiveView`，内容 `已 X / 承诺 Y 分钟`
- 退出前 `stopLiveView`
- 进程被杀：不自己补，靠「超 2 小时未更新自动降级」兜底；下次启动扫描 `endAt === 0` 补时间戳（B6）
- 单调时钟计时，避免系统时间被改导致时长跳变

## 9. 本端验收

- [ ] 从本应用入口点开抖音，胶囊 1 秒内出现
- [ ] 胶囊文字与声明一致，分钟数每分钟更新
- [ ] 到点胶囊转为「已超 X 分钟」，并回到本应用能看到提示条与续时
- [ ] 点胶囊能回本应用并结束会话
- [ ] 强杀本应用后 2 小时内仍显示旧胶囊、之后自动降级（符合预期）
- [ ] 断网时闸门照常工作（规则取本地）

## 10. 降级链

实况窗权益被拒 → 常驻通知（`backgroundTaskManager` 长时任务 + 不可清除通知）→ 到此为止，不再尝试闪控球。
