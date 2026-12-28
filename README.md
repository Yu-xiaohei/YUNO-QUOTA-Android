<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/readme/hero-dark.svg">
  <img src="assets/readme/hero.svg" width="100%" alt="于额 YUNO QUOTA · API 余额与订阅额度。示例账户的七次余额记录从 21.40 美元降至 13.85 美元。">
</picture>

<p align="center">
  <strong>于额 YUNO QUOTA</strong> · Android 额度监看工具<br>
  桌面看余额和重置时间，额度不足时提醒。
</p>

<p align="center">
  <a href="https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/download/v1.1.1/YUNO-QUOTA-1.1.1.apk"><img src="assets/readme/download.svg" width="232" alt="下载于额 v1.1.1 APK"></a><br>
  <sub><a href="https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/tag/v1.1.1">v1.1.1 发布说明</a>　·　Android 9 及以上　·　约 127 MB</sub>
</p>

<p align="center">
  <a href="docs/screenshots/overview-light.png"><img src="docs/screenshots/overview-light.png" width="27%" alt="账户总览，主监看显示 5 小时剩余 62%，下方列出其他账户"></a>
  <a href="docs/screenshots/history-dark.png"><img src="docs/screenshots/history-dark.png" width="27%" alt="小时余额曲线，点选 14 时的记录查看当时的 16.90 美元"></a>
  <a href="docs/screenshots/widgets-light.png"><img src="docs/screenshots/widgets-light.png" width="38%" alt="桌面小组件，分别展示单个服务商、六个账户的额度概览和快捷工具"></a>
</p>

<p align="center"><sub>账户总览 · 用量历史 · 桌面小组件（示例数据）</sub></p>

<p align="center"><a href="#支持的平台">支持平台</a> · <a href="#添加第一个账户">快速上手</a> · <a href="#订阅账户">订阅授权</a> · <a href="#构建与验证">本地构建</a></p>

## 支持的平台

在同一部手机上管理多家 AI 服务，无需电脑配对、同步文件或另装 Termux。**ChatGPT 官网授权已正式上线**，可在应用内查看 Codex 订阅额度。Claude 和 Gemini 仅支持手动记录。

| 平台 | 能查什么 |
| --- | --- |
| [DeepSeek](https://api-docs.deepseek.com/zh-cn/api/get-user-balance) | 用 API Key 查询余额，人民币与美元分开显示 |
| [Kimi](https://platform.kimi.com/docs/api/balance) | 用国内站 API Key 查询可用余额、现金和代金券 |
| [雨云](https://www.rainyun.com/docs/platform/expense/raindrop) | 使用新版账户 API 密钥查看模型广场和云应用共用的雨点余额 |
| [MiniMax](https://platform.minimaxi.com/docs/m-plan/usage-rules) | 用国内站订阅 Key 查 5 小时、7 天剩余比例和重置时间 |
| [智谱 GLM](https://github.com/zai-org/zai-coding-plugins/tree/main/plugins/glm-plan-usage) | Coding Plan 的 5 小时、7 天和 MCP 月度额度 |
| 小米 MiMo | 普通 Key 查[账户余额](https://mimo.mi.com/docs/zh-CN/api/asset/balance-get)，套餐 Key 查 [Token Plan 剩余积分](https://mimo.mi.com/docs/zh-CN/api/asset/credits-get) |
| [火山方舟](https://ark.volcengine.com/region:cn-beijing/docs/get-afp-usage-api.md) | 豆包个人 Agent Plan 的 5 小时、日、周、月额度。密钥对只需 `GetAFPUsage` 权限 |
| [GitHub Copilot](https://docs.github.com/en/rest/billing/usage#get-billing-ai-credit-usage-report-for-a-user) | 用用户名和个人 Plan 只读令牌查本月**已用** AI Credits 和 Token |
| [ChatGPT](#订阅账户) | 在 ARM64 手机上通过官网授权查询 Codex 订阅额度和重置时间，也可手动记录 |
| [Claude、Gemini](#订阅账户) | 手动记录 5 小时、7 天剩余比例。Gemini 还可记录每日额度 |
| [New API](#中转站与自定义接口) | 分别查询站点账户余额或单个密钥额度 |
| Sub2API | 余额、套餐周期、今日及累计 Token、费用、请求数、RPM 和 TPM |

可用字段取决于套餐和接口返回内容。各平台的解析逻辑已用样例测试，尚未逐一验证真实账户。

## 添加第一个账户

以 DeepSeek 为例，准备好平台的 API Key 后，在手机上完成三步。

1. 点首页右下角 **＋**，选择 **中国服务商 → DeepSeek**。
2. 核对地址为 `https://api.deepseek.com`，填入 API Key，点 **验证并保存**。
3. 在账户详情选择要显示的余额。多账户时，点 **设为主监看**，让首页和常驻通知显示这个账户。

点 **用量历史**，可按小时、日、月查看余额变化。点选曲线上的节点，或左右滑动查看相邻记录。

同一账户有多把密钥时，在 **账户密钥 → 添加密钥** 中逐一添加。长按总览里的其他账户，可以置顶或调整顺序。

<details>
<summary><strong>没有 API Key，也能试一下用量曲线</strong></summary>

在测试设备上下载[离线样例](app/src/test/resources/test_backup_offline.json)的原始 JSON，进入 **设置 → 数据管理 → 导入备份**，选中该文件。它会追加两个暂停查询的虚构账户和七条余额记录。请勿给样例站点填写真实密钥。

打开 **示例中转站 → 用量历史 → 小时**，就能查看页首曲线中的七个时间点。示例余额从 `$21.40` 变为 `$13.85`，净减少 `$7.55`。充值和重置也会改变余额，因此净变化可能与账单消费不同。

</details>

### 雨云雨点

进入 **＋ → 中国服务商 → 雨云**，填写[雨云新版账户 API 密钥](https://www.rainyun.com/docs/platform/account/api-key)，仅需 `rca:credit:read` 读取权限。模型广场的 AI 密钥不能用于查询账户雨点。

也可沿用自定义查询：服务地址 `https://api.v2.rainyun.com`，相对路径 `/product/rca/raindrop/`，字段 `data`，单位 `雨点`，换算除数 `1`。于额会在请求前为这个接口补齐末尾的 `/`。[雨云接口定义](https://api.rainyun.com/openapi.json)

### 中转站与自定义接口

点 **＋ → 添加第三方服务商 → 自动识别**，填写站点的 HTTPS 地址和 API Key。对于未知站点，于额先查 Sub2API，接口缺失或返回 HTML 时再试 New API。认证失败时会停止尝试。

使用 [New API](docs/screenshots/new-api-light.png) 时，按你想查的内容选择入口。

| 查询入口 | 所需凭据 |
| --- | --- |
| **账户余额** | 站点个人设置中的用户访问令牌和数字用户 ID |
| **密钥额度** | 设有限额的模型 API Key |

密钥显示「不限量」时，账户余额仍可能用完。此时请切换到 **账户余额**。用户访问令牌可能具有更高权限，只向可信站点提交。无法确认货币换算规则时，于额保留原始额度。

<details>
<summary><strong>接口路径和自定义查询示例</strong></summary>

- New API 的账户查询使用 `/api/user/self`，并核对返回的用户 ID。密钥查询使用 `/api/usage/token/`。换算规则来自同站的 `/api/status`。
- Sub2API 使用 `/v1/usage`，按站点提供的数据展示账户、密钥或套餐用量。
- 对其他服务，进入 **＋ → 自定义接口查询**。例如同站 `/balance` 返回 `{"data":{"balance":1385}}` 且金额以美分计，字段填 `data.balance`，单位填 `USD`，换算除数填 `100`，得到 `$13.85`。

自定义查询支持 HTTPS、Bearer 凭据和单个数值字段。数组可用数字索引，如 `data.accounts.0.balance`。同站相对路径可以保留末尾的单个 `/`，如 `/balance/`。不执行脚本，也不跟随重定向。

</details>

### 订阅账户

**ChatGPT · Codex** 的自动查询需要 ARM64 手机。于额通过本机 [App Server](https://developers.openai.com/codex/app-server/) 读取订阅剩余比例和重置时间，接口提供时还会显示积分与可用重置次数。这些数据不代表 ChatGPT 聊天次数或 OpenAI API 余额。

> **授权前请注意**　内置的 [Termux 社区版 Codex](https://github.com/termux/termux-packages/tree/78e62a0e09065305f002b3f5539e482d002fcb91/packages/codex) 获得的是 Codex 客户端权限，范围超出只读查询。于额只发起登录并读取账户状态和额度，不代发模型请求。模拟器曾成功获取授权提示，后续也出现过请求失败。真实账户查询和 ARM64 真机表现仍待验证。

1. 打开 **＋ → 国际服务商 → ChatGPT → 使用 ChatGPT 登录**。
2. 点 **打开官方授权页**，在同一部手机的 OpenAI 官方页面输入本次设备码。请勿向他人发送设备码。
3. 完成后返回于额。若无法获取设备码，请检查网络及 [ChatGPT 设备代码登录设置](https://developers.openai.com/codex/auth/)。组织账户还受管理员策略限制。

**Claude、Gemini 和 ChatGPT** 都支持手动记录。输入剩余百分比，或粘贴 `Current session 27% used`，点 **识别并填入**，核对剩余 **73%** 后点 **确认记录**。于额不保存粘贴的原文。保存时会按当前阈值检查余量，之后不会定时刷新。

从旧版升级后，通过文件或电脑配对添加的账户会暂停查询，历史记录保留。点进账户详情，选择 **手机配置** 即可重新设置。

## 提醒与桌面

悬浮岛收起时只显示主监看数值，例如 `13.85$` 或 `42%`。展开通知可查看账户、完整读数和更新时间。普通通知仍显示摘要，例如 `示例订阅 | 5H 剩余42% | 12:35`。

- **刷新**　在 **设置 → 刷新与后台 → 刷新间隔** 选择 1、5、10、30 或 60 分钟，也可自定义 1 至 120 分钟。标准模式在前台按设定间隔刷新，后台任务至少间隔 15 分钟，系统可能继续延后。持续监控需手动开启，也受省电策略和系统时长限制。
- **预警**　在 **设置 → 预警设置** 调整余额或额度阈值，也可以开启认证失败、服务不可用或断网提醒。独立阈值按密钥、账户、服务商、全局的顺序生效。低额通知可选「1 小时内不再提醒」或「今日不再提醒」，静默仅对该账户的低额提醒生效。
- **悬浮岛**　在 **设置 → 通知与悬浮岛** 选择主监看账户，可手动开启上岛或跟随持续监控。Android 16 及以上还需开启持续监控，读数有效时才会请求[系统实时通知](https://developer.android.com/develop/ui/views/notifications/live-update)。是否上岛由系统决定，未获提升时使用普通通知。Android 16 以下的小米设备依赖[超级岛](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131)准入，尚未在 HyperOS 真机验证。
- **小组件**　「单个服务商」显示进度和重置时间，「额度概览」并排查看 2 至 6 个来源，「快捷工具」可刷新、切换主监看，也能控制持续监控和上岛。

[预警设置截图](docs/screenshots/thresholds-light.png) · [通知与悬浮岛截图](docs/screenshots/live-status-dark.png) · [深色总览](docs/screenshots/overview-dark.png)

## 更新与数据安全

在 **设置 → 检查更新** 获取 GitHub 正式版。只有发现更高版本才显示下载按钮。安装前会核对文件大小、SHA-256、包名、版本和签名，最后由 Android 提示确认安装。自行编译的包如使用不同签名，无法直接覆盖安装，换包前请备份。

- 普通 API 凭据由 Android Keystore 保护。Codex 登录状态由本机组件保存在独立的应用私有目录。移除来源会清理本机授权，服务端撤销需在平台操作。
- **备份文件未加密。** 导出的 JSON 可能包含站点、账户备注和用量历史。查询凭据、Codex 授权和 New API 用户 ID 不会导出。应用锁开启后，桌面和通知仍可显示额度摘要。

<details>
<summary><strong>历史保留、备份范围与恢复</strong></summary>

在 **设置 → 数据管理** 调整历史保留策略。默认保留全部原始记录。旧数据可按小时、日、月汇总，汇总与清理均不可逆，操作前建议先导出备份。

备份包含来源配置、密钥级阈值和可选历史，不包含全局、服务商级和账户级预警设置。单次最多导出 100 个来源、35,000 条历史、6 MiB 数据。超限时可分来源导出或只导配置。导入只追加新来源，联网查询前需核对站点并重新授权。

</details>

## 构建与验证

于额使用 Kotlin、Jetpack Compose 和 [Miuix](https://github.com/compose-miuix-ui/miuix) 开发。最低 API 28，目标 API 36。[测试与验收索引](docs/agent-files.md)收录了单测、模拟器检查和离线样例。

<details>
<summary><strong>本地构建、模拟器与发布签名</strong></summary>

准备 JDK 21、Android SDK 37.2、PowerShell 7.4+ 和 bsdtar（Windows 内置 tar）。项目使用 Gradle Wrapper 9.9.3、AGP 9.5.3、Kotlin 2.5.0 和 Miuix 0.9.5-rc06。

```powershell
# ARM64 调试包、单测和静态检查
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintRelease

# x86_64 模拟器
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PcodexAbi=x86_64
```

首次构建时，[依赖准备脚本](tools/Prepare-Codex.ps1)会下载 Termux Codex 0.179.0 和 OpenSSL 4.1.1，核对 SHA-256 后解包。缓存位于 `.gradle/yuno-runtime/`。若滚动软件源下架了旧包，请恢复哈希一致的缓存，或审查并更新依赖版本和摘要。

`:app:assembleRelease` 生成未签名 APK。Windows 发行维护者使用 [签名脚本](tools/Sign-Release.ps1)对应的 Gradle 任务。

```powershell
.\gradlew.bat :app:signWindowsRelease --no-configuration-cache
```

将 `app/build/outputs/apk/release/distribution/` 下的 APK 和 `yuno-release.json` 一起上传到对应的 `vX.Y.Z` 正式版。只有首次创建独立签名才使用 `-PinitializeSigning=true`，`-ProtatePreview=true` 仅供原预览包发布者创建轮换证明。

密钥与轮换证明位于用户目录的 `.android/yuno-quota-release`。密码由当前 Windows 用户的 DPAPI 保护，单独复制 DPAPI 文件无法跨用户恢复。请安全备份私钥、密码和证明，切勿提交签名材料。

</details>

[应用图标](brand/README.md)由 **Yu_xiaohei** 设计。桌面组件图标来自 Android Open Source Project，按 [Apache 2.0](docs/Apache-2.0.txt) 使用，部分图标调整了尺寸与主题色。[内置组件声明](app/src/main/assets/codex/NOTICE)列出了 Codex 和 OpenSSL 的来源。

---

[下载最新正式版](https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/latest) · [反馈问题](https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/issues) · 作者 **Yu_xiaohei**

反馈查询问题时，请附上应用版本、Android 版本、服务商和脱敏后的错误提示。请勿上传密钥、设备码或完整备份。
