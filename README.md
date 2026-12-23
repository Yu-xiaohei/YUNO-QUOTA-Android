# 于额 YUNO QUOTA

Android 原生额度监看工具 · `v1.0.0` · 作者 **Yu_xiaohei**

在手机上查询余额、套餐和用量。API 查询无需电脑常开，不代发模型请求。Codex 和 Claude Code 可选配对已登录的电脑，通过 HTTPS 读取额度，无需同步文件。界面使用 Kotlin、Jetpack Compose 和 Miuix。

<img src="brand/1000065281.svg" width="80" alt="浅色于额图标"> <img src="brand/1000065283.svg" width="80" alt="深色于额图标">

## 下载与更新

[下载 v1.0.0 APK](https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/download/v1.0.0/YUNO-QUOTA-1.0.0.apk) · [最新正式版](https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/latest) · [电脑端只读连接](tools/README.md)

支持 Android 9（API 28）及以上。在「设置 → 检查更新」按需查询 GitHub Releases，可下载新版或重新下载当前版。匿名 API 受限时读取同一发布的 `yuno-release.json`。应用会检查大小、SHA-256、包名、版本和签名；只有点安装时才请求系统许可，不会静默安装。第三方签名或自行编译的包不能使用此渠道覆盖安装。换签名前请先备份，不要直接卸载。

## 开始使用

1. 第一次启动可先跳过权限引导。之后从「设置 → 刷新与后台 → 后台权限」重新进入。
2. 「添加服务商」分为官方平台（国际服务商、中国服务商）和第三方服务商（添加第三方服务商、自定义接口查询）。核对 HTTPS 主机后在手机上输入专用低权限凭据，验证成功才保存。
3. 点账户进入详情，选择显示指标、设置主监看、进入历史或配置独立预警。阈值优先级为密钥、账户、服务商、全局；服务商按服务地址区分。同一账户的其他密钥从「账户密钥 → 添加密钥」加入。长按其他账户可置顶或调整顺序。
4. 在「设置 → 刷新与后台 → 刷新间隔」选择快捷值或输入 1 至 120 的整数分钟。标准模式在前台按目标间隔刷新，后台调度周期至少 15 分钟，实际可能更晚。持续监控需用户主动开启，受设备省电策略及系统运行时长限制，服务停止后恢复标准模式。
5. 在系统桌面添加「单个服务商」「额度概览」或「快捷工具」。点额度组件的编辑图标指定账户。工具栏提供刷新、主监看切换、持续监控及上岛开关。

首页右上角是设置，底部长栏左侧刷新、右侧添加。历史图可点选或横滑吸附到最近的小时、日、月分段。选中后大数为该段期末值，箭头可逐个切换；「查看整段」恢复汇总。

无凭据体验：仅在测试设备从「设置 → 数据管理 → 导入备份」选择 [离线样例](app/src/test/resources/test_backup_offline.json)。会追加两条暂停的虚构来源及七条余额快照，不会联网，不应给样例站点填写密钥。以下截图使用该样例和虚构的订阅快照，不是用户实际余额。

<img src="docs/screenshots/overview-light.png" width="220" alt="浅色总览"> <img src="docs/screenshots/detail-dark.png" width="220" alt="周期选择"> <img src="docs/screenshots/history-dark.png" width="220" alt="用量历史">

## 查询范围

**ChatGPT → Codex、Claude → Claude Code**：在 App 内查看真实采样时间、剩余百分比、重置时间及历史。按[配对说明](tools/README.md)连接已登录的客户端。不是手机 OAuth 登录，也不等同于全部聊天模型额度或开发者 API 余额。旧版文档来源保留账户和历史，暂停查询，需在详情中重新配对。Gemini 仍为网页入口，MiMo 和豆包可选择各自的 API 查询。

Codex 主动读取当前 Codex 额度，按回包额外显示积分和可用重置次数；Claude Code 只报告最近一次有效状态栏采样，点击刷新不会产生模型请求，也无法强制上游更新。两者均不会从浏览器或其他应用提取登录凭据。

<img src="docs/screenshots/widgets-light.png" width="240" alt="小组件模拟数据">

以下适配器用本地响应样例验证，未逐一实测真实账户。官方模板限定 HTTPS 域名，不跟随重定向。除火山方舟的固定只读查询使用签名 POST 外，查询均为 GET。

| 类型 | 读数和限制 |
| --- | --- |
| [DeepSeek](https://api-docs.deepseek.com/zh-cn/api/get-user-balance) | `api.deepseek.com` 的账户总余额，人民币和美元分开 |
| [Kimi 国内站](https://platform.kimi.com/docs/api/balance) | `api.moonshot.cn` 的 API 可用余额，现金与代金券仅作明细，不重复相加 |
| [MiniMax 国内站](https://platform.minimaxi.com/docs/m-plan/usage-rules) | `api.minimax.cn` 的 M Plan / Token Plan 订阅 Key，5H、7D 剩余百分比及重置时间。不是按量计费余额，不需要管理员密钥 |
| [智谱 GLM](https://github.com/zai-org/zai-coding-plugins/tree/main/plugins/glm-plan-usage) | `open.bigmodel.cn` 的 Coding Plan，支持 `TOKENS_LIMIT` 与 `TIME_LIMIT` 样例，按 `type + unit + number` 区分 5H、7D 和 MCP 月度。未验证其他套餐回包，暂不识别 `CREDIT_LIMIT` |
| 小米 MiMo | 普通 API Key 查询[可用余额](https://mimo.mi.com/docs/zh-CN/api/asset/balance-get)及明细；套餐专用 Key 查询 [Token Plan](https://mimo.mi.com/docs/zh-CN/api/asset/credits-get) 的剩余积分、百分比和周期结束时间。两类密钥不能混用 |
| [豆包 · 火山方舟](https://ark.volcengine.com/region:cn-beijing/docs/get-afp-usage-api.md) | 个人 Agent Plan，按返回值显示 5H、1D、7D、月度及重置时间。需仅获准调用 `GetAFPUsage` 的访问密钥对，不使用主账号密钥，不等同于豆包聊天会员 |
| [GitHub Copilot](https://docs.github.com/en/rest/billing/usage#get-billing-ai-credit-usage-report-for-a-user) | 个人用户名和细粒度令牌，个人 Plan 只读权限；个人账单的本月已用 AI Credits 和输入输出 Token，不代表剩余量或组织套餐 |
| Sub2API | `/v1/usage`，按回包显示账户余额、密钥额度或套餐窗口，以及请求数、Token、费用、RPM、TPM |
| [New API 账户余额](https://github.com/QuantumNous/new-api/blob/main/controller/user.go) | 用户访问令牌和数字用户 ID 查询 `/api/user/self`，核对返回身份，显示余额、累计已用及请求数（如有） |
| New API 密钥额度 | 模型 API Key 查询 `/api/usage/token/`。只显示该密钥的限制，无限额不等于账户余额 |
| 自定义 | 本站相对路径、Bearer 凭据、点分 JSON 字段（含数组索引）、单位和换算除数。暂不支持自定义脚本或跨站请求 |

第三方自动识别优先 Sub2API，仅当接口缺失或返回 HTML 时尝试 New API，不在认证失败后切换。自定义目前仅支持单个数值。

查 New API 站点余额：进入「添加第三方服务商 → New API → 账户余额」，填写站点、个人设置中的用户访问令牌和用户 ID。账户令牌可能具备更高权限，仅向信任的站点提交。两种查询都参考同站公开 `/api/status` 换算，无法确认单位时保留原始额度。

<img src="docs/screenshots/providers-light.png" width="220" alt="添加服务商"> <img src="docs/screenshots/official-dark.png" width="220" alt="国际服务商"> <img src="docs/screenshots/new-api-light.png" width="220" alt="New API 查询范围">

## 通知与上岛

- 「设置 → 通知与上岛」可选主监看、手动开启或跟随持续监控。常驻通知显示所选指标，展开可看其他额度及重置时间，点击进入详情。不支持时使用系统普通通知，不使用悬浮窗。
- Android 16（API 36）及以上，包括小米设备，优先使用 [Android 实时通知](https://developer.android.com/develop/ui/views/notifications/live-update)。手动开启持续监控、启用上岛、读数有效且系统允许时发出提升请求。「系统实时通知」显示权限和系统是否已提升，点击进入系统设置。模拟器实测系统返回提升标记，实际胶囊、文字截断和展开方式由系统界面决定。
- Android 16 以下的小米设备仅在 `canShowFocus` 允许时附加[超级岛](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131)模板，未获业务准入或在 HyperOS 真机上验收。

## 数据与隐私

- 本机 Android Keystore 保护查询凭据，凭据与来源版本、站点、路径、模板及适用的 New API 用户 ID 绑定。应用不回显密钥、不记录响应正文。备份不包含查询凭据和 New API 用户 ID，恢复后需要重新输入。
- 账户名称、站点、额度、历史在应用私有目录本地保存。手动备份 JSON 含来源配置、密钥级阈值和可选历史，不含全局、服务商级和账户级预警设置；文件未加密，仅交给可信位置。恢复只追加新来源，重新核对域名并授权后才会查询。应用锁不会遮挡桌面和通知的简要信息。
- 默认保留全部原始历史，主动调整存储策略可按小时、日、月压缩。汇总和清理不可逆，操作前建议先备份。导出上限 100 个来源、35,000 条历史、6 MiB，超限可按来源导出或只导配置。
- 金额为上游快照，历史显示净变化，不将充值、重置等误判为消费。展示指标与低额预警独立，每个可监控的窗口都参与判断。

## 构建与验证

使用 JDK 21、Android SDK 37.2、Gradle Wrapper 9.9.3、AGP 9.5.3、Kotlin 2.5.0。依赖锁定到 [Miuix](https://github.com/compose-miuix-ui/miuix) `0.9.5-rc06`，为候选版而非正式版。最低 API 28，目标 API 36。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease :app:lintRelease
node --test app/src/test/tools/test_usage_bridge.mjs
.\app\src\test\tools\test_bridge_https.ps1
```

`assembleRelease` 生成未签名 APK；本机测试用 `:app:assembleDebug`。Windows 发行维护者使用 `:app:signWindowsRelease --no-configuration-cache`，产物为 `app/build/outputs/apk/release/distribution/` 下的 APK 和 `yuno-release.json`，两者一起上传至与版本一致的 `vX.Y.Z` 正式 Release。首次建立独立签名才使用 `-PinitializeSigning=true`；可选的 `-ProtatePreview=true` 仅用于原预览包发布者创建签名轮换证明。已有身份不可重新初始化。密钥及轮换证明在用户目录 `.android/yuno-quota-release`，密码由 Windows 当前用户 DPAPI 保护。应另行安全备份私钥、密码和证明，单独复制 DPAPI 文件不能跨用户恢复。不要将签名材料提交到仓库。

[测试与验收索引](docs/agent-files.md) · [原始 Logo](brand/README.md)

桌面组件的 `widget_ic_*.xml` 图标来自 Android Open Source Project，保留原始版权注释，按 [Apache 2.0](docs/Apache-2.0.txt) 使用；调整了通知图标大小和通知、监看图标的主题色引用。
