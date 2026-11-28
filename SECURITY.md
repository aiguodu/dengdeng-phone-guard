# Security Policy / 安全策略

## 1. 高权限透明声明（为什么开源客户端源码）

登登自律管控（xbAPP）是一款面向家庭与青少年自律管理场景的 Android 工具。为实现应用使用时长统计、分应用限额拦截、防卸载保护与锁屏番茄钟功能，本应用需要向系统申请较高权限（无障碍服务、使用情况访问权、悬浮窗、设备管理器）。

正因涉及高权限，我们将 **Android 客户端 100% 源码公开**，接受所有开发者与家长用户的代码审查与可重复构建验证：

- **零第三方闭源 SDK**：`app/build.gradle` 中 `dependencies {}` 为空，未引入任何第三方广告、埋点、热更新、推送或行为分析 SDK。
- **纯原生网络栈**：所有云端交互仅通过 Android 标准库 `java.net.HttpURLConnection` 与 `org.json` 完成（详见 `ApiClient.java`）。
- **HTTPS 强制传输（Release）**：通过 `app/src/main/res/xml/network_security_config.xml` 全局禁用明文 HTTP 流量（仅 `debug` 变体放行 `10.0.2.2` / `127.0.0.1` / `localhost` 供本地调试）。
- **禁止云端备份泄露凭据**：`AndroidManifest.xml` 已设置 `android:allowBackup="false"`，防止设备备份导出本地会话 Token。
- **签名发布可校验**：GitHub Releases 提供由专用 Release Keystore 签名的安装包及 `SHA256SUMS.txt`，本地编译产物与签名指纹透明可验。

## 2. 服务端接口安全防护

针对公开客户端源码中可见的 API 接口，服务端已配套实施：
- 登录、绑定、时长同步及远程管控接口均使用用户级 Bearer Token（JWT）鉴权；
- 短信验证码发送接口实施**单手机号 60 秒频控 + 单 IP 滑动窗口限流（5 次/分钟、20 次/小时，超限返回 HTTP 429）**；
- 短信验证码实施**连续 5 次校验失败自动作废**策略，防止 6 位验证码穷举。

## 3. 漏洞反馈与负责任披露

如果你在使用或审计代码过程中发现任何安全隐患或隐私问题，请：
1. **切勿公开利用**生产环境的短信、登录或管控接口进行压测、脚本探测或数据抓取。
2. 通过 GitHub 仓库的 **Security Advisories (Private vulnerability reporting)** 提交复现细节，或提交 Issue 说明问题模块与复现条件。
3. 请勿在本仓库 Issue / PR 中附带真实手机号、生产账号密码、短信验证码、Token 或 Keystore 凭据。
