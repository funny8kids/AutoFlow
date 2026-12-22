<div align="center">

# AutoFlow

**把 Android 手机变成可编程的自动化终端**

[![Build APK](https://github.com/funny8kids/AutoFlow/actions/workflows/android.yml/badge.svg)](https://github.com/funny8kids/AutoFlow/actions/workflows/android.yml)
[![Emulator Smoke](https://github.com/funny8kids/AutoFlow/actions/workflows/emulator-smoke.yml/badge.svg)](https://github.com/funny8kids/AutoFlow/actions/workflows/emulator-smoke.yml)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![minSdk](https://img.shields.io/badge/minSdk-26-3DDC84)](https://developer.android.com/)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

<br/>

**⚡ 本地优先 · 🔋 自适应省电 · 🧩 118 / 214 / 88 能力矩阵 · 🎨 Material 3**

[功能全景](#核心能力) · [界面预览](#界面预览) · [执行架构](#执行架构) · [快速开始](#快速开始) · [下载 Release](https://github.com/funny8kids/AutoFlow/releases/latest)

</div>

---

<p align="center">
  <img src="docs/assets/banner.svg" alt="AutoFlow Banner" width="100%" />
</p>

## AutoFlow 是什么

AutoFlow 是一个本地优先的 Android 自动化引擎：用 **触发器（When）→ 条件（If）→ 动作（Do）** 把手机上重复的操作编排成可复用、可分享、可自动执行的宏。

它面向希望完全掌控设备自动化的用户，同时提供现代 Material 3 界面、AI 辅助生成、动作块、变量系统与分级权限能力。

> **一句话理解：** 你可以让它“连上公司 WiFi 就静音”“电量充满就提醒拔充电器”“每天 23:00 进入睡眠模式”——AutoFlow 负责把这些想法变成可靠运行在手机上的自动化流程。
>
> AutoFlow 是独立实现项目，与 MacroDroid 及其他同类产品无关联，不包含任何第三方代码或资源。

## 界面预览

<p align="center">
  <img src="docs/assets/dashboard.svg" alt="AutoFlow Dashboard" width="360" />
</p>

<p align="center"><sub>首页控制台：运行状态、核心指标、快捷操作与权限健康一览</sub></p>

## ✨ 亮点速览

| ⚡ 自适应省电 | 🧩 可视化编排 |
|---|---|
| 不再固定 3 秒空转轮询；按触发器需求与屏幕状态动态调度，灭屏自动降频 | 触发器、条件、动作三段式编辑，支持 `if/else`、循环、动作块与变量 |
| **🛡 分级权限** | **🎨 商业级界面** |
| 公开 API → 通知 → 无障碍 → Shizuku → Root，逐级降级并明确提示 | Material 3 深浅色/AMOLED、品牌启动页、首页控制台、统一通知图标 |
| **🤖 AI 生成** | **🔐 本地优先** |
| 一句话生成单个宏或模板包，提示词由注册表动态生成，不写死能力 | 宏与变量只存本机；API Key 不上传；备份采用 AES-GCM 加密 |

## 核心能力

| 能力 | 说明 |
|---|---|
| **118 个触发器** | 时间、电量、网络、应用、通知、短信/通话、传感器、蓝牙、NFC、日历、天气、天文等 |
| **214 个动作** | 界面、设备控制、网络、文件、应用、UI 交互、流程控制、图片处理、Root/Shell 等 |
| **88 个约束** | 时间/星期/日期、电量/温度、网络/WiFi、前台应用、声音/亮度、存储/内存、权限状态等 |
| **组合逻辑** | 触发器 OR 组合、约束 AND/OR 切换、`if/else`、`loop/breakLoop`、动作块最多 5 层嵌套 |
| **动作块** | 可复用子流程，支持 JSON 参数注入，宏之间可互相调用并带递归保护 |
| **变量系统** | 局部/全局变量、字典、数组、魔法文本 `{lv=name}` / `{v=name}` |
| **AI 生成** | 默认接入 DeepSeek：一句话生成宏或模板包，模型列表动态拉取 |
| **内置模板** | 9 个实用模板（睡前静音、到公司静音、低电提醒、充满提醒、充电问候等） |
| **桌面入口** | 桌面小组件、应用内快捷面板、悬浮连点器 |
| **备份恢复** | AES-GCM + PBKDF2 加密导出/导入全部宏与全局变量 |
| **分级权限** | 公开 API → 通知使用权 → 无障碍 → Shizuku → Root，逐级降级并给出明确提示 |

## 性能与省电设计

AutoFlow 的后台服务采用**自适应轮询调度**，不会固定高频唤醒设备：

| 触发器类型 | 调度策略 |
|---|---|
| 应用切换 / 音乐播放 | 亮屏且启用时每 3 秒；灭屏自动停用，亮屏广播立即唤醒 |
| 日历事件 | 30 秒 |
| 流量统计 | 5 分钟 |
| 天气 / 紫外线 / 降水 | 15 分钟，按坐标分组请求 |
| 空气质量 | 30 分钟 |
| 定位服务 / 勿扰 / 无障碍 / 漫游 | 30 秒 |
| 无轮询类触发器 | 休眠 5 分钟，仅保留保活心跳；宏配置变化时立即唤醒 |

其他优化：

- 天气、空气质量、日历查询全部在 IO 线程执行，不阻塞主线程
- 定时/循环闹钟使用精准调度并支持触发后重排；删除或禁用宏时自动取消遗留闹钟
- 传感器、ContentObserver、广播接收器仅在存在对应已启用宏时注册
- 阈值类触发器使用边沿/单次触发，避免重复执行造成耗电
- 启动时同步加载宏数据，保证开机广播和系统事件不会读到空列表

## 界面与体验

- 完整 Material 3 深浅色 / AMOLED 纯黑色板与统一形状、字体层级
- 品牌启动页、沉浸式状态栏、系统栏图标明暗随主题切换
- 首页控制台：运行状态、核心指标、快捷工具、权限状态卡片
- 模板库：卡片式模板预览，一键安装
- 宏编辑器：三段式结构、动作层级缩进、运行/停止横幅、参数表单自动生成
- 设置页：外观、权限快捷入口、能力分级、备份恢复、AI 配置
- 统一通知图标与可点击的保活通知

## 权限说明

AutoFlow 只在你主动启用相关能力时使用对应权限：

| 权限 | 用途 |
|---|---|
| 通知使用权 | 通知接收/移除/内容触发 |
| 无障碍服务 | 点击、滑动、输入、读屏等 UI 交互 |
| 使用情况访问 | 应用切换/离开应用触发器 |
| 短信 / 通话 / 联系人 | 短信、来电、通话记录相关触发器与动作 |
| 日历 | 日历事件触发器、创建/查询日程 |
| 位置 | WiFi 名称、定位变化、天气坐标、日出日落 |
| 蓝牙 | 蓝牙连接/A2DP 触发器 |
| 勿扰权限 | 静音/振动模式切换 |
| 悬浮窗 | 连点器悬浮球 |
| Root / Shizuku | 可选的特权 Shell 动作 |

## 发布版本

最新 Release 会随 `main` 分支构建自动更新，APK 可直接在 GitHub Releases 下载：

[![Latest Release](https://img.shields.io/github/v/release/funny8kids/AutoFlow?display_name=tag&sort=semver)](https://github.com/funny8kids/AutoFlow/releases/latest)

## 快速开始

### 三步上手

1. 从 [Releases](https://github.com/funny8kids/AutoFlow/releases/latest) 下载 APK 安装
2. 打开 App，按引导开启无障碍/通知等需要的权限
3. 从模板库安装一个模板，或在首页点击「新建自动化宏」开始编排

### 环境要求

- JDK 17
- Android SDK 35（compileSdk 35，minSdk 26）
- Gradle 8.9（通过 `./gradlew` 自动下载）

### 本地构建

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash ./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

### 本地测试

```bash
# JVM / Robolectric 单元测试 + Compose UI 冒烟（37 项）
bash ./gradlew testDebugUnitTest

# 构建真机/模拟器冒烟测试 APK
bash ./gradlew assembleDebugAndroidTest
```

### 模拟器冒烟测试

仓库内置 GitHub Actions workflow [emulator-smoke.yml](.github/workflows/emulator-smoke.yml)：

1. 启动 API 34 x86_64 Android Emulator
2. 安装 debug APK 与 instrumentation APK
3. 自动授予运行时权限并启用通知/无障碍服务
4. 启动 App，验证：跳过引导 → 首页 → 模板库 → 新建宏编辑器 → 返回首页
5. 检查 `logcat` 无崩溃/ANR，并确认后台 `AutoFlowService` 正常运行
6. 上传截图、logcat、instrumentation 输出作为构建产物

本地有真机或模拟器时也可以手动运行：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.autoflow.app/.MainActivity
adb logcat | grep -E "AndroidRuntime|AutoFlow"
```

## CI / CD

| Workflow | 触发 | 内容 |
|---|---|---|
| [android.yml](.github/workflows/android.yml) | push main / PR / tag / 手动 | 单元测试、构建 debug APK、上传产物，tag 时发布 Release |
| [emulator-smoke.yml](.github/workflows/emulator-smoke.yml) | push main / PR / 手动 | 构建 APK + 在 Android 模拟器上执行 instrumentation 冒烟、抓日志与截图 |

## 执行架构

<p align="center">
  <img src="docs/assets/architecture.svg" alt="AutoFlow Architecture" width="100%" />
</p>

从系统事件到动作落地，`Registry` 定义能力元数据，`TriggerManager` 负责监听与调度，`MacroEngine` 负责约束、控制流与动作执行，`ActionExecutors` 负责把每个动作真正落到设备上。

## 项目结构

```
app/src/main/java/com/autoflow/app/
├── core/
│   ├── Model.kt            Macro / TriggerSpec / ActionSpec / ConstraintSpec / Variable
│   ├── Registry.kt         118 触发器 + 214 动作 + 88 约束的元数据注册表
│   ├── MacroEngine.kt      执行引擎：控制流、动作块、约束、递归保护
│   ├── MacroStore.kt       一宏一 JSON + 原子写 + 并发锁
│   ├── Templates.kt        9 个内置实用模板
│   ├── VarStore.kt         全局变量持久化
│   ├── Backup.kt           AES-GCM 加密备份
│   ├── Capability.kt       权限能力分级
│   └── ai/                 DeepSeek 客户端与配置
├── platform/
│   ├── ActionExecutors.kt  动作/约束执行器
│   ├── TriggerManager.kt   系统监听、闹钟、传感器、广播调度
│   ├── AutoFlowService.kt  前台保活 + 自适应轮询
│   ├── AutoAccessibilityService.kt  无障碍 UI 交互
│   ├── AutoNotificationListener.kt  通知监听
│   ├── AutoFlowOverlayService.kt    连点器悬浮球
│   ├── ShellRunner.kt      Root / Shell 执行
│   └── QuickWidgetProvider.kt 桌面小组件
└── ui/
    ├── Theme.kt            Material 3 色板 / 字体 / 形状
    ├── UiCommon.kt         通用卡片、徽章、状态组件
    ├── AppRoot.kt          导航 / 首页 / 宏列表
    ├── MacroEditorScreen.kt
    ├── TemplatesScreen.kt
    ├── SettingsScreen.kt
    ├── AiScreen.kt
    ├── AutoClickerScreen.kt
    └── ...
```

核心设计：**注册表驱动一切**。新增一个触发器/动作/约束时，只需在 `Registry.kt` 注册元数据并在 `ActionExecutors.kt` 或 `TriggerManager.kt` 添加实现，编辑表单、参数校验、AI 提示词和模板校验会自动生效。

## 测试与质量

| 测试 | 覆盖 |
|---|---|
| `StartupTest` | Application 初始化、MainActivity 冷启动、Dashboard 渲染 |
| `UiSmokeTest` | 宏编辑器、快捷面板、动作块、变量、备份、设置、AI、模板、引导、连点器页面渲染 |
| `EngineTest` | if/else、loop、breakLoop、变量、约束 AND/OR |
| `RunControlTest` | 删除/禁用/停止全部时中断运行中的宏 |
| `MagicTest` | 魔法文本解析 |
| `RegistrySanityTest` | 注册表 type 唯一、名称非空、参数键不重复 |
| `TemplatesSanityTest` | 模板引用的触发器/动作/约束及参数键全部有效 |
| `EmulatorSmokeTest` | 真机/模拟器：冷启动、引导跳过、首页、模板页、编辑器、返回、后台服务 |

## 路线图

- [x] v2.28.0 自适应轮询省电、商业级 Material 3 UI、模拟器冒烟 CI
- [ ] v3.0 模板市场 / 单宏分享 / 多设备同步
- [ ] 更多系统级触发器（通知点击、蓝牙扫描、日历时区增强）
- [ ] 可编程动作块参数类型与调试器

## 数据与隐私

- 宏与全局变量只保存在应用私有目录
- AI API Key 只保存在本机 SharedPreferences，不会上传到任何 AutoFlow 服务器
- 天气/空气质量调用公开 Open-Meteo API；外网 IP 查询调用 ipify
- 加密备份使用用户提供的密码进行 PBKDF2 派生 + AES-GCM 加密

## 贡献

欢迎提交 Issue 和 PR。提交前请确保：

```bash
bash ./gradlew testDebugUnitTest assembleDebug
```

涉及 UI 或启动流程的改动，请同时确认 `Emulator Smoke` workflow 通过。

## License

[MIT](LICENSE)
