# 本地跳过（SkipAd Local）

像李跳跳 / GKD 那样自动点掉开屏广告的**纯本地** Android 工具：基于无障碍服务读窗口控件树，用本地规则匹配「跳过 / 关闭广告」文字、`contentDescription`、控件 ID 或开屏 Activity 名，命中后节点点击 / 坐标手势 / 返回键。

**清单里没有 `android.permission.INTERNET`**，没有更新检查、规则下发、统计上报、第三方 SDK 或广告；规则、日志、计数全部存在应用私有目录。

## 功能

- 36 条内置通用规则（严格文字、倒计时跳过、控件 ID、内容描述、开屏 Activity 返回兜底），全部可增删改
- 规则匹配方式：文字正则 / 包含 / 完全相等、内容描述包含、控件 ID 包含 / 相等、Activity 名包含
- 执行动作：点击节点（自动向上找可点击父节点）/ 坐标手势点击 / 全局返回键
- 防误触：逐规则冷却、全局最小冷却、同窗口去重、最大节点数与递归深度限制
- 应用作用域：全部 / 仅选中（白名单）/ 排除选中（黑名单）
- 宽松模式（自动启用内置宽松规则）、坐标兜底、返回键兜底、ID 规则开关、日志开关
- 命中日志、累计统计、规则 JSON 导入导出（走系统文件选择器 SAF，不申请外部存储权限）
- 全中文界面，深浅色跟随系统，纯代码构建 View，无布局资源、无依赖库

## 安装与使用

1. 安装 `本地跳过.apk`（v1+v2 签名，固定密钥可覆盖升级）
2. 打开应用 → 点「开启无障碍」→ 系统设置里找到「本地跳过 · 开屏广告跳过」并启用
3. 回到应用，状态卡显示「已开启 ✓」即可
4. 若被系统杀后台，到「设置 → 忽略电池优化」放行

## 编译

只需 Android SDK 的 aapt2 / d8 / zipalign / apksigner、android.jar 与 JDK，不需要 Gradle 与网络依赖：

```
JAVA_HOME=<Android Studio jbr> .github/workflows/build.yml   # CI 内执行
```

本地等价命令见 workflow。Release 用 `signing/skipad.jks`（密码 `skipad2026`，别名 `skipad`）签名；仓库内附该固定密钥便于覆盖升级。

## 目录

```
app/src/main/AndroidManifest.xml
app/src/main/res/xml/accessibility_service_config.xml
app/src/main/res/values/strings.xml
app/src/main/assets/default_rules.json
app/src/main/java/com/lyu323/skipad/{Rule,RuleStore,SkipAccessibilityService,MainActivity}.java
signing/skipad.jks
.github/workflows/build.yml
```

## 边界

- 只读取窗口控件用于匹配点击，不读取账号、聊天内容、短信或通讯录；不修改其他应用安装包
- Canvas / SurfaceView 自绘的跳过按钮无障碍读不到，广告晚于扫描窗口出现可能漏掉
- 仅用于跳过本机开屏广告的通用工具，不针对特定服务做破解，不提供任何订阅、节点或远程配置
- 静态审计结论见随包《静态安全审计报告.md》；字符串级审计不等于逐指令反汇编
