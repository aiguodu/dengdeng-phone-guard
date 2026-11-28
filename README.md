<div align="center">

# 登登自律管控 · xbAPP Android 客户端

**让家长放心、孩子自律、权限透明的开源 Android 手机时长管控与专注助手**

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Zero 3rd-Party SDK](https://img.shields.io/badge/Dependencies-Zero%203rd--Party%20SDK-brightgreen.svg)](app/build.gradle)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-3DDC84.svg)](app/build.gradle)
[![Release](https://img.shields.io/badge/Release-v1.5.2-orange.svg)](https://github.com/aiguodu/dengdeng-phone-guard/releases)

[免费自助注册](https://b.aidengdeng.cn/register) · [下载安装包 (Releases)](https://github.com/aiguodu/dengdeng-phone-guard/releases) · [功能截图](#-产品界面与核心体验) · [快速上手](#-五分钟快速上手指南) · [高权限代码审计](#-高权限代码审计指南写给开发者与高级用户)

</div>

---

## 💡 为什么做「登登自律管控」？

家庭手机管理常见四大痛点，我们在设计之初就用架构层方案一次性解决：

1. **防沉迷不靠吼，规则自动生效**：按每日总时长限额 + 分应用黑白名单管控，到达上限自动进入“冷却休眠期”，避免亲子拉锯。
2. **严防卸载逃避，留有紧急通道**：结合设备管理器 + 无障碍核心区守护 + 家长短信临时 3 分钟通行码，孩子无法绕过卸载，紧急情况又可一键拨打电话联系家长。
3. **冷却期不是干瞪眼，用「番茄钟」把碎片时间变正向激励**：进入锁屏冷却后，可点击锁定卡右侧**番茄图标**开启经典 `25 / 5 / 15 分钟` 番茄工作法，完成专注可作为与爸妈兑换加时卡的凭证。
4. **微信服务号无缝联动，随时查、即时提醒**：不用额外装第二个“家长端 App”，绑定微信服务号即可收到登录/锁屏/申请提醒，聊天框发送关键词随时打开手机管控页。

> **100% 开源客户端承诺**：手机管控类工具需要无障碍与使用时长等高权限。我们将全部 Android 客户端源码公开于本仓库，[`app/build.gradle`](app/build.gradle) 中 `dependencies {}` 为空 —— **零闭源第三方 SDK、零广告、零埋点、零热更新**，所有网络请求与界面逻辑完全接受开发者及高级用户审阅与自行编译验证。

---

## 📱 产品界面与核心体验

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/main.jpg" alt="设备状态、微信服务号绑定与1-5权限向导主界面" width="210" />
      <br />
      <b>主控制台与 1→5 权限向导</b>
      <br />
      <sub>当日总时长/分应用明细、服务号绑定状态、5 步顺序授权防拦截</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/timeout.jpg" alt="超时冷却全屏锁定与番茄时钟入口" width="210" />
      <br />
      <b>冷却期守护锁定卡</b>
      <br />
      <sub>超时自动锁屏、拨打紧急电话、微信呼叫爸妈、右侧直达番茄钟</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/tomato.jpg" alt="锁定页内置经典番茄时钟" width="210" />
      <br />
      <b>内置经典番茄时钟</b>
      <br />
      <sub>支持专注 25 分 / 短休 5 分 / 长休 15 分，记录当日完成数</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/unlock.jpg" alt="核心设置与卸载守护验证弹窗" width="210" />
      <br />
      <b>防卸载与核心区短信守护</b>
      <br />
      <sub>拦截未授权卸载/关闭权限，家长短信验证可放行 3 分钟调整</sub>
    </td>
  </tr>
</table>

---

## ✨ 核心功能拆解

- **精准分应用使用时长统计（纯系统浮窗不误计时）**  
  基于 `UsageStatsManager` 采集每日应用运行明细与启动次数，自动过滤无桌面图标的纯系统浮窗包（例如系统安全核心弹窗等），保持原前台 App 连续、真实计时，杜绝系统组件异常霸榜。
- **冷却期全屏锁定 + 内置经典番茄时钟**  
  达到当日可用时长或被家长远程锁定后，自动弹出守护锁定卡；支持随时切换**番茄时钟选项卡**（专注 25 分 / 短休 5 分 / 长休 15 分，实时进度条与今日完成计数），完成后可一键返回主锁定卡或凭成果向家长申请加时。
- **多层防卸载与家长 3 分钟临时设置放行**  
  支持设备管理器防卸载保护 + 无障碍系统设置核心区拦截；当需要维护 App 权限或系统更新时，通过家长手机短信验证码即可临时授权 3 分钟正常设置时间。
- **微信服务号实时闭环联动**  
  - App 主页提供一键**关注绑定服务号**入口（亦可由家长在电脑端登登 AI 大屏扫码绑定）；  
  - 孩子端每次登录，若已绑定服务号会自动推送模版消息方便家长直达查看；  
  - 在微信服务号对话框直接回复关键词：**`孩子手机使用`**、**`手机时长`**、**`手机管控`**、**`查看孩子手机`**，即可随时获取管控页面，即使未到冷却时间也能掌握使用情况。

---

## 🚀 免费注册入口与官方下载

### 1. 免费账户注册 & 网页管控入口
- **家长/个人免费自助注册与下载中心**：<https://b.aidengdeng.cn/register>  
  > 无需联系人工开通：输入手机号、设置/确认密码、通过短信验证码校验即可直接注册使用，登录后即可管理绑定设备与时长规则。

### 2. Android 客户端安装包（当前版本 `v1.5.2`）

| 版本 | 适用机型范围 | GitHub Release（附 SHA-256） | 国内高速镜像（火山引擎 TOS） |
| :--- | :--- | :--- | :--- |
| **通用安卓版 (`universal`)** | **绝大多数 Android 8.0+ 手机**<br>华为/荣耀、OPPO/一加/真我、vivo/iQOO、小米/红米、三星、Pixel 等 | [前往 Releases 下载](https://github.com/aiguodu/dengdeng-phone-guard/releases) | [xbAPP-universal-android.apk](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/android/xbAPP-universal-android.apk) |
| **小米 10 专用版 (`mi10`)** | 小米 10 / HyperOS 1.0 专项适配机型 | [前往 Releases 下载](https://github.com/aiguodu/dengdeng-phone-guard/releases) | [xbAPP-umi-hyperos1.0.apk](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/android/xbAPP-umi-hyperos1.0.apk) |
| **小白图文安装指南 PDF** | 全部手机通用（含权限图示与机型兼容表） | [Releases 同款 PDF](https://github.com/aiguodu/dengdeng-phone-guard/releases) | [xbapp-install-guide-v1.5.2.pdf](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/docs/xbapp-install-guide-v1.5.2.pdf) · [仓库内查看](docs/登登自律管控-安装指南与通用支持列表.pdf) |

> 版本规格：两个 Android 版本共享包名 `cn.aidengdeng.xbapp`，`minSdk 26`（Android 8.0+），`targetSdk 33`，`compileSdk 34`。

### 3. 配套桌面端：登登智能体 ChatHub (`v1.0.6`，含内置 Chromium)

| 平台与架构 | 官方高速下载链接 |
| :--- | :--- |
| **macOS Apple Silicon (M 系列 arm64)** | [DD_1.0.6_aarch64_chromium.dmg](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/macos-arm64/DD_1.0.6_aarch64_chromium.dmg) |
| **macOS Intel (x64)** | [DD_1.0.6_x64_chromium.dmg](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/macos-x64/DD_1.0.6_x64_chromium.dmg) |
| **Windows x64** | [DD_1.0.6_x64_chromium-setup.exe](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/windows/DD_1.0.6_x64_chromium-setup.exe) |

---

## ⚡ 五分钟快速上手指南

1. **免费注册账号**：在手机或电脑浏览器打开 <https://b.aidengdeng.cn/register>，使用家长常用手机号完成注册（该手机号同时用于接收解锁短信与微信服务号提醒）。
2. **下载对应版本 APK**：普通机型请选择**通用安卓版 (`xbAPP-universal-android.apk`)**，小米 10 / HyperOS 1.0 可选**小米 10 专用版 (`xbAPP-umi-hyperos1.0.apk`)**。
3. **登录并按 `1 → 5` 顺序授权（最重要！）**：
   - 主页共展示 5 项守护权限：**务必从第 1 项开始顺序开启，最后再开启第 5 项“无障碍守护服务”**；
   - 如果先开无障碍服务，系统保护逻辑可能会在你去开第 1~4 项权限的设置页时提前弹出验证拦截。
4. **绑定微信服务号**：
   - 在 App 主页直接点击**关注绑定服务号**卡片入口扫码关注（也可登录电脑端控制台完成绑定）；
   - 如在手机上找不到入口，或孩子还未达到使用限额但家长想提前查看状态，直接向微信服务号发送 **`孩子手机使用`**、**`手机时长`**、**`手机管控`** 或 **`查看孩子手机`** 即可收到可点击的管理页链接。
5. **日常使用与番茄钟**：
   - 正常使用期间每 15 秒向云端同步时长与策略；到达冷却期后可拨打紧急电话、微信申请加时或切换番茄钟专注学习。

---

## 📋 通用版 (`universal`) 支持机型与系统矩阵

| 品牌 / 系统 | 支持系统版本 | 说明 |
| :--- | :--- | :--- |
| **小米 / Redmi** | MIUI 12 ~ 14 / HyperOS 1.0 ~ 2.0 | Android 10–15 全系列可用，建议开启“后台弹出界面”与“自启动” |
| **华为 / 荣耀** | HarmonyOS 2 ~ 4 / MagicOS 7 ~ 8 | 需手动关闭应用启动自动管理并允许后台活动 |
| **OPPO / 一加 / 真我 realme** | ColorOS 11 ~ 15 | 建议在应用详情中开启“允许自启动”与无限制耗电 |
| **vivo / iQOO** | OriginOS 2 ~ 5 | 建议在 i 管家 / 电池管理中允许高耗电及自启动 |
| **三星 / Google Pixel / 类原生** | One UI / AOSP (Android 8.0 ~ 15) | 仅需放行电池优化“不受限制”与基础 5 项权限即可稳定运行 |

完整小白图文设置步骤（含各品牌截图对照说明）请下载阅读：[docs/登登自律管控-安装指南与通用支持列表.pdf](docs/登登自律管控-安装指南与通用支持列表.pdf)。

---

## 🛡️ 高权限代码审计指南（写给开发者与高级用户）

我们相信“代码可审阅、构建可复现”才是对用户隐私最有力的保障。以下是本客户端与权限、网络、系统行为直接相关的全部核心源码清单：

- **编译依赖清单**：[`app/build.gradle`](app/build.gradle) — 确认 `dependencies {}` 为空，未引入任何第三方闭源 SDK。
- **权限声明与安全配置**：[`app/src/main/AndroidManifest.xml`](app/src/main/AndroidManifest.xml) 与 [`network_security_config.xml`](app/src/main/res/xml/network_security_config.xml) — Release 版本禁止明文 HTTP (`cleartextTrafficPermitted="false"`)，仅与 `https://b.aidengdeng.cn` 通信，且设置 `android:allowBackup="false"` 禁止备份导出会话。

| 源码文件 | 职责说明 |
| :--- | :--- |
| [`AppControlAccessibilityService.java`](app/src/main/java/cn/aidengdeng/xbapp/service/AppControlAccessibilityService.java) | 无障碍前后台监听、禁用应用拦截、冷却期全屏守护悬浮层、内置番茄时钟与防卸载验证 |
| [`UsageTracker.java`](app/src/main/java/cn/aidengdeng/xbapp/tracker/UsageTracker.java) | 基于 `UsageStatsManager` 采集每日应用使用时长，自动跳过无桌面图标的纯系统浮窗包 |
| [`MonitorForegroundService.java`](app/src/main/java/cn/aidengdeng/xbapp/service/MonitorForegroundService.java) | 前台常驻保活服务，每 15 秒同步设备状态与管控策略 |
| [`ApiClient.java`](app/src/main/java/cn/aidengdeng/xbapp/api/ApiClient.java) | 纯 Java `HttpURLConnection` + `org.json` 原生客户端，所有 API 请求明文可查 |
| [`SessionManager.java`](app/src/main/java/cn/aidengdeng/xbapp/api/SessionManager.java) | 本地 Token、设备标识、锁定状态与番茄钟偏好的持久化管理 |
| [`HyperOsAdaptationHelper.java`](app/src/main/java/cn/aidengdeng/xbapp/helper/HyperOsAdaptationHelper.java) | 统一封装通用版与小米系自启动、省电白名单、悬浮窗、无障碍权限检查与跳转 |
| [`GuardDeviceAdminReceiver.java`](app/src/main/java/cn/aidengdeng/xbapp/receiver/GuardDeviceAdminReceiver.java) | 设备管理员接收器（用于防止未授权一键卸载） |
| [`BootReceiver.java`](app/src/main/java/cn/aidengdeng/xbapp/service/BootReceiver.java) | 开机广播接收器，重启后自动恢复守护监控服务 |
| [`MainActivity.java`](app/src/main/java/cn/aidengdeng/xbapp/ui/MainActivity.java) | 主控制台：`1 → 5` 权限引导、微信服务号绑定、今日应用时长及家长短信解锁 |
| [`LoginActivity.java`](app/src/main/java/cn/aidengdeng/xbapp/ui/LoginActivity.java) | 登录页，提供免费注册跳转、微信服务号绑定入口及账号登录 |

> 后端接口已同步部署短信防刷保护：单 IP 滑动窗口限流（5 次/分钟、20 次/小时，超限返回 HTTP 429）与短信验证码连续 5 次输错自动作废机制。

---

## 🛠️ 本地自行编译与签名校验

### 1. 本地编译 Debug 安装包（免签名）
需安装 **JDK 17** 与 **Android SDK (`compileSdk 34`, `build-tools 34.0.0`)**：
```bash
./build_all_apks.sh
# 或直接调用仓库内置 Gradle Wrapper（Gradle 9.6.1）：
./gradlew assembleMi10Debug assembleUniversalDebug --no-daemon
```

### 2. 本地编译签名 Release 安装包
仓库内不存放任何私钥文件。你可以通过环境变量注入自己的 Keystore 进行本地签名构建：
```bash
export ANDROID_KEYSTORE_PATH="/path/to/your-release.jks"
export ANDROID_KEYSTORE_PASSWORD="your-store-password"
export ANDROID_KEY_ALIAS="your-key-alias"
export ANDROID_KEY_PASSWORD="your-key-password"

./build_all_apks.sh --release
```

### 3. 验证 GitHub Release 安装包 SHA-256 哈希
从 [GitHub Releases](https://github.com/aiguodu/dengdeng-phone-guard/releases) 下载对应版本的安装包与 `SHA256SUMS.txt` 后执行：
```bash
shasum -a 256 -c SHA256SUMS.txt
```

---

## 📄 开源协议与安全政策

- 开源协议：[MIT License](LICENSE)
- 安全策略与漏洞反馈：[SECURITY.md](SECURITY.md)
