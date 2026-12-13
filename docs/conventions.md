# 仓库约定

## 目录结构

```
scripts/<工具名>/
├── <工具名>.user.js     # 油猴脚本
└── README.md            # 这个工具干什么、怎么装、怎么用、边界在哪
```

工具之间不共享代码。宁可重复三十行，也不要为两个脚本抽一个公共库 —— 小工具的维护成本主要来自耦合，不是来自重复。

## 命名

- 工具名：**小写 + 连字符**，全仓唯一，与目录名、文件名严格一致
- 油猴脚本扩展名必须是 `.user.js`，Tampermonkey 靠这个识别安装
- 脚本头部 `@name` 可中文，`@namespace` 固定填本仓地址

## 版本

- 每个脚本各自维护 `@version`，semver，互不牵连
- 只改注释 / 文档、不动行为 → **不升版本**
- 任何行为变更（修 bug、加功能、改接口）→ **必须升版本**

> 这条不是形式主义。Tampermonkey 只比对 `@version` 数字，不比对内容。
> 改了代码忘了升版本 = 所有已安装用户永远停在旧版。

## tag

```
git tag "bilibili-watchlater@1.0.0"
git push origin "bilibili-watchlater@1.0.0"
```

推 tag 触发 `.github/workflows/version-check.yml`：
- 从 tag 名解析出工具名与版本
- 读 `scripts/<工具名>/<工具名>.user.js` 里的 `@version`
- 两者不一致 → CI 失败，tag 视为无效

## 提交信息

```
<type>(<工具名>): <一句话说明>
```

`type` 取 `feat` / `fix` / `docs` / `refactor` / `chore`。

例：

```
feat(bilibili-watchlater): 支持按观看进度排序
fix(bilibili-watchlater): 处理失效稿件无 bvid 的情况
docs: 补充自动更新链路说明
```

## 新增一个工具

1. `mkdir -p scripts/<工具名>`
2. 放 `<工具名>.user.js` + `README.md`
3. 脚本头部补齐：

   ```
   // @namespace    https://github.com/cui-2017/traveler-toolbox
   // @version      0.1.0
   // @updateURL    https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/<工具名>/<工具名>.user.js
   // @downloadURL  同上
   ```

4. 根 README 的索引表加一行
5. commit，打 tag `<工具名>@0.1.0`

## 提交前自检

- [ ] `@version` 是否已升（有行为变更时）
- [ ] `@updateURL` 路径是否与实际文件路径一致
- [ ] 根 README 索引表是否需要更新
- [ ] 有没有把 Cookie / Token / 个人信息带进仓库
