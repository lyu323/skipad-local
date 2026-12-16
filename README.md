# 本地跳过（SkipAd Local）v3.0.0

像李跳跳 / GKD 那样自动点掉开屏广告的**纯本地** Android 工具：基于无障碍服务读窗口控件树，用本地规则匹配「跳过 / 关闭广告」文字、`contentDescription`、控件 ID 或开屏 Activity 名，命中后节点点击 / 坐标手势 / 返回键。

**清单里没有 `android.permission.INTERNET`**，没有更新检查、规则下发、统计上报、第三方 SDK 或广告；规则、日志、计数全部存在应用私有目录。

## v3 修复：给了权限还是显示没有

**根因**（代码层面可确定）：`onUnbind()` 返回 `true` 表示系统保留绑定，配置变更 / 短暂解绑后系统回调的是 **`onRebind()`**，而不是再次 `onServiceConnected()`。v2 没重写 `onRebind()`，却在 `onUnbind()` 里把 `acc_connected` 清成 false、停掉看门狗并 `setRuntimeAlive(false)`，于是服务明明还在收无障碍事件，心跳再也不写，90 秒后状态卡必然显示「未连接 ✗」。加上 `apply()` 异步落盘、状态卡只在 `onResume` 刷新，用户从系统设置开了权限回来常常看到「没有」。

v3 的改动：

1. **重写 `onRebind()`** → 统一 `resumeEngine()` 恢复进程内标志、心跳、看门狗、前台保活；`onUnbind()` 不再清状态，只有 `onDestroy()` 才真正标记断开
2. **多证据判定** `serviceAlive()` = 进程内服务标志（收事件即刷新时间戳，2 分钟新鲜）或 SP 心跳（90 秒新鲜）任一成立；`AccessibilityManager` 服务列表只作辅助证据，不单独定生死
3. **同步落盘**：`onServiceConnected()` / `onServiceResumed()` / `heartbeat()` 改 `commit()`，从系统设置返回立刻读到新状态
4. **状态卡每 2 秒自动刷新**，并显示「判定依据」；系统开关刚给、系统还没绑定完成时显示「正在等待系统绑定…」而不是「没有」
5. **诊断页**新增判定依据、绑定轨迹、进程内最近事件、通知权限状态，以及「重新绑定（关掉无障碍开关再打开一次）」一键入口
6. **Android 13+ 通知权限运行时申请**：`POST_NOTIFICATIONS` 是危险权限，v2 只在清单声明，导致保活常驻通知与「服务断开」提醒根本显示不出来
7. **连接守护增强**：监听系统无障碍状态变化 / 服务列表变化（API 33+）/ 亮屏 / 解锁，状态一变立即复查，不再只等 20 秒轮询；未授予通知权限时改为写诊断项而不是静默失败
8. 诊断页 hint 区分「首次等待绑定」与「开关开着但真的被 ROM 摘掉了」，给出对应操作

## v2 已完成的引擎优化

参考多个开源无障碍跳广告项目（净屏助手、adJump、SKIP、秒跳、小霜跳过、GKD 等）的公开实现：

- 补 `android:canPerformGestures="true"`（v1 漏了它，坐标点击兜底等于没有）
- `getWindows()` 跨窗口取节点（开屏广告常在非活动/悬浮窗口）
- 开屏窗口期 8 秒 + 每 150ms 看门狗会话轮询
- 按包名隔离节流、文字 trim、全链路异常保护
- 点击 700ms 回检 + 换方式重试 2 次
- 前台服务保活、`onUnbind()` 返回 true 保持绑定
- 规则库 36 条（默认启用 22 条）

## 功能

- 36 条内置通用规则，全部可增删改；7 种匹配方式 × 3 种动作
- 防误触：可点击节点优先、逐规则冷却、全局最小冷却、同会话去重、节点上限 900、深度上限 36、祖先回溯 6 层
- 应用作用域三模式（全部 / 仅选中 / 排除选中）
- 宽松模式、坐标/返回键兜底、ID 规则开关、日志开关、点击回检、前台保活
- 诊断页（自动刷新 + 判定依据 + 修复指引 + 重新绑定入口）
- 命中日志、累计统计、规则 JSON 导入导出（SAF，不申请外部存储权限）、恢复默认
- 全中文界面，6 个分页，纯代码构建 View，无布局资源、无依赖库

## 安装与使用

1. 安装 `本地跳过.apk`（v1/v2/v3 签名，与 v1/v2 同一固定密钥，**可直接覆盖升级**）
2. 打开应用 → 「开启无障碍」→ 系统设置里启用「本地跳过 · 开屏广告跳过」
3. 允许通知权限（Android 13+，保活与断开提醒需要）
4. 回到应用，状态卡应显示「服务：运行中 ✓」；若短暂显示「正在等待系统绑定…」，等 5～10 秒
5. **小米 / 红米 / HyperOS 必做**：应用信息 → 省电策略 → 无限制；最近任务里给本应用加锁；开关变灰时应用信息 → 右上角 ⋮ → 允许受限制的设置
6. 仍不绿：诊断页 → 「重新绑定」，把无障碍开关关掉再打开一次

## 编译

只需 Android SDK 的 aapt2 / d8 / zipalign / apksigner、android.jar 与 JDK，不需要 Gradle 与网络依赖；命令见 `.github/workflows/build.yml`。Release 用 `signing/skipad.jks`（密码 `skipad2026`，别名 `skipad`）签名。CI 硬校验：出现 INTERNET 权限、或缺 `canPerformGestures` / `canRetrieveWindowContent` 都会让构建失败。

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
