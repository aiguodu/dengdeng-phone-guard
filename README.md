# 登登自律管控（xbAPP）Android 客户端

[![Android CI & Release](https://github.com/aiguodu/dengdeng-phone-guard/actions/workflows/android-build.yml/badge.svg)](https://github.com/aiguodu/dengdeng-phone-guard/actions/workflows/android-build.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

面向家庭与个人自律场景的轻量级 Android 手机使用时长管理与防沉迷客户端。支持分应用时长统计、冷却期全屏守护锁、锁定页内置番茄时钟、微信服务号实时消息提醒及远程控制。

本仓库仅包含 **Android 客户端开源源码** 与 **GitHub Actions 自动构建工作流**，方便开发者和高级用户直接审阅每一行权限代码并自行编译验证。

> **零第三方 SDK 承诺**：查看 [app/build.gradle](app/build.gradle) 可确认 `dependencies {}` 为空 —— **没有任何闭源第三方 SDK、广告、统计打点或热更新插件**，全部功能仅由 Android 原生 API 实现。

---

## 一、免费注册入口与官方下载

### 1. 免费注册与官网下载中心
- **家长/用户免费自助注册与下载页**：<https://b.aidengdeng.cn/register>  
  （支持免登录手机号 + 短信验证码自助注册并设置密码，注册即可登录 App 与家长控制台）
- **GitHub Releases 下载（附 `SHA256SUMS.txt`）**：<https://github.com/aiguodu/dengdeng-phone-guard/releases>

### 2. Android 客户端安装包（当前版本 `v1.5.2`）

| 版本 | 适用设备 | 官方高速下载（TOS） | 说明 |
| :--- | :--- | :--- | :--- |
| **通用安卓版 (`universal`)** | **绝大多数 Android 8.0+ 手机**（小米/红米、华为/荣耀、OPPO/一加/真我、vivo/iQOO、三星、Pixel 等） | [xbAPP-universal-android.apk](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/android/xbAPP-universal-android.apk) | 清爽通用卡片 UI，内置常见品牌自启/保活引导 |
| **小米 10 专用版 (`mi10`)** | 小米 10 / HyperOS 1.0 专项适配 | [xbAPP-umi-hyperos1.0.apk](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/android/xbAPP-umi-hyperos1.0.apk) | 保留小米 10 专项权限与 HyperOS 适配逻辑 |
| **新手安装指南 PDF** | 所有用户 | [xbapp-install-guide-v1.5.2.pdf](https://auto-vod.tos-cn-guangzhou.volces.com/releases/xbapp/v1.5.2/docs/xbapp-install-guide-v1.5.2.pdf) | 仓库内同步备份：[docs/登登自律管控-安装指南与通用支持列表.pdf](docs/登登自律管控-安装指南与通用支持列表.pdf) |

> 注：两个 Android 版本使用相同包名 `cn.aidengdeng.xbapp`，`minSdk 26`（Android 8.0+），`targetSdk 33`，`compileSdk 34`。

### 3. 配套桌面端：登登智能体 ChatHub (`v1.0.6`，含内置 Chromium)

| 平台架构 | 下载链接 |
| :--- | :--- |
| **macOS Apple Silicon (M1/M2/M3/M4, arm64)** | [DD_1.0.6_aarch64_chromium.dmg](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/macos-arm64/DD_1.0.6_aarch64_chromium.dmg) |
| **macOS Intel (x64)** | [DD_1.0.6_x64_chromium.dmg](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/macos-x64/DD_1.0.6_x64_chromium.dmg) |
| **Windows x64** | [DD_1.0.6_x64_chromium-setup.exe](https://auto-vod.tos-cn-guangzhou.volces.com/releases/chathub/v1.0.6/windows/DD_1.0.6_x64_chromium-setup.exe) |

---

## 二、快速上手指南

1. **注册账号**：打开 <https://b.aidengdeng.cn/register> 输入手机号、设置密码并获取短信验证码完成免费注册。
2. **下载安装**：按机型选择上方的 `通用安卓版` 或 `小米 10 专用版` 安装并登录。
3. **按 1 → 5 顺序授权（关键！）**：
   - 进入 App 主页面后，请**严格按照页面上的 `1 → 5` 步骤依次授权**，**将“无障碍服务”留到最后一项再开启**；
   - 原因：若提前开启无障碍守护，部分系统设置界面或测试保护逻辑可能会在你尚未完成其它权限配置时提前拦截设置页。
4. **绑定微信服务号（实时接收动态 & 随时查看管控）**：
   - 可直接在 App 内点击**关注绑定微信服务号**入口（或登录电脑端登登 AI 大屏扫码绑定）。
   - 绑定完成后，在手机端每次登录或触发管控提醒时都会收到服务号消息通知；
   - 在微信服务号聊天框发送关键词：**`孩子手机使用`**、**`手机时长`**、**`手机管控`**、**`查看孩子手机`**，即可随时获取手机管控页入口，不受孩子端是否达到冷却时间限制。
5. **冷却期锁屏与内置番茄时钟**：
   - 当手机进入冷却锁屏状态时，点击锁定卡片右上角的**番茄图标**即可进入经典**番茄时钟**专注模式（倒计时专注/休息），随时可返回主锁定卡。

---

## 三、主要支持设备与系统范围（通用版 `universal`）

- **Android 版本**：Android 8.0 ～ Android 15（API 26 ～ 35），推荐 Android 10 及以上系统获得最稳定的无障碍与使用统计体验。
- **主流兼容品牌**：
  - **小米 / Redmi**（MIUI 12 ～ 14、HyperOS 1.0 / 2.0）
  - **华为 / 荣耀**（HarmonyOS 2 ～ 4、MagicOS 7 / 8）
  - **OPPO / 一加 / 真我 realme**（ColorOS 11 ～ 15）
  - **vivo / iQOO**（OriginOS 2 ～ 5）
  - **三星 / Google Pixel / 摩托罗拉**（One UI、类原生 AOSP）
- 各品牌具体的后台保活、自启动、无障碍防回收设置细节，请直接查阅 [docs/登登自律管控-安装指南与通用支持列表.pdf](docs/登登自律管控-安装指南与通用支持列表.pdf)。

---

## 四、核心代码与高权限审计指南（写给开发者与高级用户）

我们理解手机管控类 App 申请的权限非常敏感。你可以按下方清单直接逐文件审阅核心逻辑：

| 模块 | 源码路径 | 核心职责与隐私边界说明 |
| :--- | :--- | :--- |
| **无障碍守护与番茄锁屏** | [AppControlAccessibilityService.java](app/src/main/java/cn/aidengdeng/xbapp/service/AppControlAccessibilityService.java) | 监听前台窗口切换、拦截超额/禁用应用、系统防卸载保护、锁定全屏悬浮卡及内置番茄时钟 |
| **应用时长采集与浮窗过滤** | [UsageTracker.java](app/src/main/java/cn/aidengdeng/xbapp/tracker/UsageTracker.java) | 基于系统 `UsageStatsManager` 统计每日各应用时长，自动过滤无桌面图标的纯系统浮窗包，保持原前台 App 连续计时 |
| **前台保活与策略同步** | [MonitorForegroundService.java](app/src/main/java/cn/aidengdeng/xbapp/service/MonitorForegroundService.java) | 15 秒周期同步设备策略与当日使用数据，触发锁屏冷却与微信通知 |
| **纯原生网络请求** | [ApiClient.java](app/src/main/java/cn/aidengdeng/xbapp/api/ApiClient.java) | 仅用 `HttpURLConnection` 与 `org.json` 与 `https://b.aidengdeng.cn` 通信，无任何第三方网络库 |
| **本地会话与状态缓存** | [SessionManager.java](app/src/main/java/cn/aidengdeng/xbapp/api/SessionManager.java) | 维护登录 Token、设备标识、策略缓存与番茄钟偏好设置 |
| **权限与网络安全配置** | [AndroidManifest.xml](app/src/main/AndroidManifest.xml) | 声明所需权限，`allowBackup="false"`，关联 [network_security_config.xml](app/src/main/res/xml/network_security_config.xml)（Release 版禁止明文 HTTP） |
| **多品牌权限适配助手** | [HyperOsAdaptationHelper.java](app/src/main/java/cn/aidengdeng/xbapp/helper/HyperOsAdaptationHelper.java) | 提供统一的多品牌自启动、电池优化、无障碍权限状态检查与跳转 |
| **设备管理器接收器** | [GuardDeviceAdminReceiver.java](app/src/main/java/cn/aidengdeng/xbapp/receiver/GuardDeviceAdminReceiver.java) | 可选设备管理员激活/停用回调，辅助防止误卸载 |
| **主界面与设置向导** | [MainActivity.java](app/src/main/java/cn/aidengdeng/xbapp/ui/MainActivity.java) | 展示 `1 → 5` 权限配置向导、今日使用状态、家长短信临时解锁与服务号绑定入口 |
| **登录与注册引导页** | [LoginActivity.java](app/src/main/java/cn/aidengdeng/xbapp/ui/LoginActivity.java) | 支持账号密码登录、微信服务号绑定快捷入口及免费注册页跳转 |

---

## 五、本地源码编译与签名校验

### 环境要求
- JDK 17
- Android SDK（`compileSdk 34`、`build-tools 34.0.0`）
- 仓库自带 Gradle Wrapper（`./gradlew`，Gradle `9.6.1`）

### 1. 编译 Debug 安装包（无需签名配置）
```bash
./build_all_apks.sh
# 或直接使用 Gradle Wrapper：
./gradlew assembleMi10Debug assembleUniversalDebug --no-daemon
```
产物将生成于仓库根目录：`xbAPP-universal-android.apk` 与 `xbAPP-umi-hyperos1.0.apk`。

### 2. 编译签名 Release 安装包
仓库内不存放任何签名密钥。请通过环境变量传入你自己的 Keystore：
```bash
export ANDROID_KEYSTORE_PATH="/path/to/your-release.jks"
export ANDROID_KEYSTORE_PASSWORD="your-store-password"
export ANDROID_KEY_ALIAS="your-key-alias"
export ANDROID_KEY_PASSWORD="your-key-password"

./build_all_apks.sh --release
```

### 3. 校验 GitHub Release 安装包哈希
从 [GitHub Releases](https://github.com/aiguodu/dengdeng-phone-guard/releases) 下载对应版本的 `SHA256SUMS.txt` 与 APK 后，在本地终端执行：
```bash
shasum -a 256 -c SHA256SUMS.txt
```

---

## 六、开源协议

本项目基于 [MIT License](LICENSE) 开源。安全相关说明与负责任披露规范请参见 [SECURITY.md](SECURITY.md)。
