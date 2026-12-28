# 测试和验收索引

项目根目录执行 `.\gradlew.bat :app:testDebugUnitTest`。下列 JUnit 用例位于 `app/src/test/java/io/yuno/quota/`，作为回归测试保留，不进入应用包。

| 相对文件名 | 类型及目的 |
| --- | --- |
| `test_quota_model.kt` | 账户归组、刷新边界、指标选择、悬浮岛短读数、序列化与错误状态 |
| `test_quota_client.kt` | 模拟请求，覆盖域名与末尾斜杠、雨云雨点路径及鉴权错误、拒绝重定向、New API 账户与密钥区分、币种换算、MiMo、方舟只读请求签名及各适配器口径、空值和零值 |
| `test_alert_policy.kt` | 低额恢复、账户静默范围、异常次数、断网与去重 |
| `test_history_rollup.kt` | 时区、汇总、倒序分页和读取上限、金额极值、导入行校验、不等间隔曲线命中与边界 |
| `test_usage_snapshot.kt` | Codex 与 Claude Code 只读额度、比例、积分、过期窗口、异常时间及旧文档授权迁移 |
| `test_phone_usage.kt` | 官网授权来源限制、旧配对停用、手动记录不联网、双语百分比识别与歧义拒绝 |
| `test_github_update.kt` | 正式版比较、资产选择、重定向目标、长度及 SHA-256 检查 |
| `test_widget_selection.kt` | 单个及 2 至 6 个来源的选择范围、去重及进度换算 |

其他长期保留文件：

- `app/src/test/tools/test_usage_bridge.mjs`、`test_bridge_https.ps1` 和 `test_bridge_https.mjs` 仅对应历史版本的独立 Windows 工具，不参与手机端的验证。工具和测试的单独维护范围见 `tools/README.md`。
- `docs/screenshots/widgets-light.png`：设备测试中对虚构数据的 RemoteViews 实际渲染，非桌面合成效果。原图由临时模拟器在应用专属外部目录生成 `tmp_quota_widgets_YYYYMMDD_HHmmss.png`，路径由 Instrumentation 输出，随只读模拟器退出清除。
- `app/src/test/resources/test_backup_offline.json`：无凭据模拟备份，两个 `.invalid` 来源。手动导入或用下述命令送到一次性模拟器。仅演示数据，不要为它配置真实密钥。
- `app/src/test/tools/test_android_navigation.ps1`：PowerShell 7.4 以上的 ADB 导航验收工具，限无真实数据的 Android 模拟器。`-Steps` 依次传入 `launch`、控件文本、`check:文本`、`back`、`scroll`、`list`、`dark`、`light` 或 `shot:英文名称`。`secure-field:标签` 检查密码标记、启用状态及可见尺寸，含密码框的页面禁止截图。不要在个人手机上运行。
- `app/src/androidTest/java/io/yuno/quota/test_android_components.kt`：独立 Instrumentation 测试，仅运行于无已授权来源的临时模拟器调试包。检查 Keystore、SQLite、历史去重与删除、通知动作、Android 16 原生实时通知优先级及系统返回标记、单家及两家/六家和工具栏的 RemoteViews 布局。使用运行时随机测试值，结束后移除。
- `app/src/test/tools/test_android_device.ps1`：安装调试版和设备测试 APK，向测试应用授予通知权限并执行上述检查。两次运行可复核进程退出后的持久化。请仅在专用临时模拟器上运行，不能使用个人设备或真实数据。
- `docs/screenshots/*.png`：上述 Android 模拟器运行截图，保留供 UI 验收。浅色与深色启动图分别对应两份用户原始 SVG。账户和曲线来自模拟数据，截图中的时间为测试设备时间。

```powershell
$serial = 'emulator-5584' # 按测试环境替换
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PcodexAbi=x86_64
.\app\src\test\tools\test_android_device.ps1 -Serial $serial -Runs 2
adb -s $serial push app/src/test/resources/test_backup_offline.json /sdcard/Download/test_backup_offline.json
.\app\src\test\tools\test_android_navigation.ps1 -Serial $serial -Steps 'launch','跳过','添加服务商','check:国际服务商','check:中国服务商','添加第三方服务商','New API','密钥额度','secure-field:API Key','改查 New API 账户余额','check:用户 ID','secure-field:用户访问令牌'
```

测试文件只在对应功能移除或有等价替代时更新。截图用于对比同版本界面，改版后按需更新；项目构建产物由 Gradle 管理。

更新页在远端没有更高版本时用 `-Steps '设置','检查更新','check:no-update-download'` 校验。设备授权仅验证「打开官方授权页」出现、取消后「使用 ChatGPT 登录」恢复，不在自动化中登录实际账户或输出授权码。手动记录用虚构文字 `5h 27% used`，预期识别为剩余 73%。
