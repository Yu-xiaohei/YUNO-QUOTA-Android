# 于额构建工具

**v1.0.1 起手机不再使用电脑配对。** 手机授权和手动记录详见[主说明](../README.md#订阅账户)。`Prepare-Codex.ps1` 在构建时核对 Android 依赖，`Sign-Release.ps1` 只由发行维护者在 Windows 上使用。普通用户无需执行任何脚本。

## 旧版只读连接（仅 v1.0.0）

下文只保留给 v1.0.0 用户追溯原有部署；新版本既不读取也不要求运行这个服务。

仅用于 Codex 与 Claude Code 订阅，其他 API 服务不需要电脑。工具不会代发模型请求、修改客户端配置、读取客户端的登录文件或在磁盘同步额度。手机和电脑需能通过同一可信局域网或已有的私有组网互访。本工具不支持公网监听。

## 首次连接

1. 在 Windows 电脑准备 PowerShell 7.4+ 和 Node.js 22+。从[正式发布页](https://github.com/Yu-xiaohei/YUNO-QUOTA-Android/releases/latest)下载 `YUNO-QUOTA-Bridge.zip` 并解压，或直接打开本仓库 `tools` 文件夹。
2. 在此目录开启 PowerShell，使用 `ipconfig` 查看要使用的网卡，将下例中的私网地址换成本机实际 IPv4。首次运行或换手机时指定 `-CopyPairing`。

```powershell
.\Start-Quota.ps1 -Address 192.168.1.23 -CopyPairing
```

3. 看到 `YUNO QUOTA online` 后，在手机「添加服务商 → 国际服务商 → ChatGPT / Claude」中粘贴配对码。用可信的设备间剪贴板传递，不要发送给其他人、粘贴到网址或提交到任何仓库。完成后清除两端剪贴板和历史。配对码含只读权限，不是平台密钥。首次验证需要已经有对应的有效读数。
4. 日常仍运行上述命令，去掉 `-CopyPairing`。关闭窗口或按 Ctrl+C 停止。更换 IP、证书满一年或需要撤销已有配对时，停止服务，使用 `-Renew -CopyPairing` 重新生成配对身份，所有手机须重新配对。

若系统询问网络权限，只允许可信专用网络。只监听所选地址的 TCP 8767，不要对公网做端口转发。脚本不会调整防火墙、安装系统证书或添加开机启动项。单个配对码可以读取该工具下两个客户端的额度；不要在多个不同身份间共享同一实例。更换客户端账号后建议建立新来源，避免混合历史。

## 读数来源

**Codex**：电脑上的 `codex` 须为已通过 ChatGPT 登录的官方 CLI，且能在此终端直接启动。工具按需调用 [App Server](https://developers.openai.com/codex/app-server/) 的 `account/rateLimits/read`，不对外开放 App Server。相邻请求合并，短时缓存 15 秒。API Key 模式没有可用的个人订阅窗口时会返回不可用，不把它当作余额为零。

**Claude Code**：由官方 [statusLine](https://code.claude.com/docs/en/statusline) 提供 `rate_limits`，一般在会话首次 API 响应后才出现。若没有现有状态栏，可在自己的 Claude Code 设置里配置下面的命令，将路径替换为本机实际位置。已有状态栏时请保留原命令，按需将同一输入另行传给本工具，不要把完整输入写入日志。

```json
{
  "statusLine": {
    "type": "command",
    "command": "pwsh -NoProfile -File \"D:/YunoQuota/Start-Quota.ps1\" -Claude"
  }
}
```

状态栏端只在本机提交过滤后的 5H 和 7D 数值，手机不能写入。重启连接工具后要等待 Claude Code 再次产生有效状态栏读数。查询失败时保留上次采样时间，过期窗口不再用作当前余量。

## 数据与边界

电脑仅在 `%LOCALAPPDATA%\YunoQuota\pairing.dpapi` 保存受 Windows 当前用户保护的连接身份，读数只存内存。手机以 Android Keystore 保护配对码，并使用指定的证书和地址验证 HTTPS。配对码不进备份。来源显示名、私网地址与额度历史属于应用数据，备份请妥善保存。

实现调研：[Codex++ 的额度模块](https://github.com/BigPizzaV3/CodexPlusPlus/blob/abccc39aaa9e436685a573f819295b2f98556ceb/crates/codex-plus-core/src/gateway/quota.rs)使用响应提供的额度和周期查询；[CC Switch 的订阅模块](https://github.com/farion1231/cc-switch/blob/04d62a086c3fc31a286b909b2e9e3767a2f8649e/src-tauri/src/services/subscription.rs)使用已授权的桌面客户端身份。于额只采用公开客户端输出与只读数值转换，没有移植桌面端登录凭据读取逻辑。
