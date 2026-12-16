# 本地跳过（SkipAd Local）v2.0.0

像李跳跳 / GKD 那样自动点掉开屏广告的**纯本地** Android 工具：基于无障碍服务读窗口控件树，用本地规则匹配「跳过 / 关闭广告」文字、`contentDescription`、控件 ID 或开屏 Activity 名，命中后节点点击 / 坐标手势 / 返回键。

**清单里没有 `android.permission.INTERNET`**，没有更新检查、规则下发、统计上报、第三方 SDK 或广告；规则、日志、计数全部存在应用私有目录。

## v2 修复与优化

针对「系统开关显示已开、列表却显示已关闭」以及「开了没效果」两个问题，参考多个开源无障碍跳广告项目（净屏助手、adJump、SKIP、秒跳、小霜跳过、GKD 等）的实现做了这些改动：

1. **补上 `android:canPerformGestures="true"`** — v1 的 xml 漏了它，`dispatchGesture` 会直接失败，坐标点击兜底等于没有；v2 加了 CI 硬校验防止再漏
2. **`getWindows()` 跨窗口取节点** — v1 只调 `getRootInActiveWindow()`，开屏广告常在非活动/悬浮窗口里，取不到节点；v2 遍历所有可见窗口 + 活动窗口 + 事件 source，并排除自身与系统权限弹窗
3. **开屏窗口期 + 看门狗轮询** — 广告按钮常晚于首个事件渲染；v2 切前台后开 8 秒会话，每 150ms 复查一次，参数可调
4. **服务心跳三态检测** — 不再把 `Settings.Secure` 的开关值当成「服务在跑」；v2 用服务自己每 20 秒写的心跳 + `AccessibilityManager` 交叉验证，并新增「诊断」页明确显示卡在开关、连接、事件、节点还是规则命中
5. **按包名隔离节流、文字 trim、全链路 try/catch** — 避免别的 App 事件吃掉开屏扫描配额，避免按钮文字带空格导致严格正则不匹配，避免国产 ROM 上 `getChild()` 抛异常直接让整个回调崩掉
6. **点击 700ms 回检 + 换方式重试** — 一次手势失效不再被当成成功；最多重试 2 次，节点点击 → 坐标手势 → 祖先坐标手势
7. **前台服务保活** — 最低优先级常驻通知，国产 ROM 上不易被冻结；服务断开但系统开关仍开时发一条本地提醒
8. **`onUnbind()` 返回 true** — 配置变更时保持绑定，环境恢复后自动重连，无需用户再开关一次
9. **规则库扩到 36 条**（默认启用 22 条），补了穿山甲等广告 SDK 的控件 ID、英文 contentDescription、纯数字倒计时与更多开屏 Activity 兜底（后两类默认关）

## 功能

- 36 条内置通用规则（严格文字、倒计时跳过、控件 ID、内容描述、开屏 Activity 返回兜底），全部可增删改
- 7 种匹配方式 × 3 种动作（点击节点 / 坐标手势 / 返回键），逐规则冷却
- 防误触：可点击节点优先、逐规则冷却、全局最小冷却、同会话去重、节点上限 900、深度上限 36、祖先回溯 6 层
- 应用作用域三模式（全部 / 仅选中 / 排除选中）
- 宽松模式、坐标/返回键兜底、ID 规则开关、日志开关
- **诊断页**：系统开关 / 服务列表 / 心跳 / 连接 / 最近事件 / 节点数 / 窗口数 / 最近命中 / 点击方式 / 电池优化白名单，并按状态给出可操作的修复指引
- 命中日志、累计统计、规则 JSON 导入导出（SAF，不申请外部存储权限）、恢复默认
- 全中文界面，6 个分页，纯代码构建 View，无布局资源、无依赖库

## 安装与使用

1. 安装 `本地跳过.apk`（v1+v2+v3 签名，固定密钥可覆盖升级）
2. 打开应用 → 点「开启无障碍」→ 系统设置里找到「本地跳过 · 开屏广告跳过」并启用
3. 回到应用，状态卡显示「服务：运行中 ✓」即可
4. **小米 / 红米 / HyperOS 必做**：应用信息 → 省电策略 → 无限制；最近任务里给本应用加锁；若开关是灰的，应用信息 → 右上角 ⋮ → 允许受限制的设置
5. 没效果就打开「诊断」页看卡在哪一步

## 编译

只需 Android SDK 的 aapt2 / d8 / zipalign / apksigner、android.jar 与 JDK，不需要 Gradle 与网络依赖；命令见 `.github/workflows/build.yml`。Release 用 `signing/skipad.jks`（密码 `skipad2026`，别名 `skipad`）签名。CI 里有两条硬校验：出现 INTERNET 权限、或缺 `canPerformGestures` / `canRetrieveWindowContent` 都会让构建失败。

## 目录

```
app/src/main/AndroidManifest.xml
app/src/main/res/xml/accessibility_service_config.xml
app/src/main/res/values/strings.xml
app/src/main/assets/default_rules.json
app/src/main/java/com/lyu323/skipad/{Rule,RuleStore,SkipAccessibilityService,KeepAliveService,MainActivity}.java
signing/skipad.jks
.github/workflows/build.yml
```

## 边界

- 只读取窗口控件用于匹配点击，不读取账号、聊天内容、短信或通讯录；不修改其他应用安装包
- Canvas / SurfaceView 自绘的跳过按钮无障碍读不到，广告晚于窗口期出现仍可能漏掉
- 仅用于跳过本机开屏广告的通用工具，不针对特定服务做破解，不提供任何订阅、节点或远程配置
- 静态审计结论见随包《静态安全审计报告.md》；字符串级审计不等于逐指令反汇编，也未做真机运行测试
