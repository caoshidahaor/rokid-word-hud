# Rokid Word HUD（单词屏保）

Rokid Glasses 2（RG-glasses2，Android 14，480×380 横向单绿色 HUD）上的桌面词卡/公式卡悬浮应用，包名 `com.zrd.wordhud`。手机 App 未连接且当前在桌面时，点亮屏幕会显示一张词卡；手机连接、进入其它应用或切页时隐藏。应用还包含录制 HUD 与本地音乐播放等实验功能。

> 版本来源：本仓库取自迁移前的旧备份 `备份-20261205-省电优化/源码.zip`（原工程 versionCode 201 / versionName 2.1）。没有采用迁移到 ESP32 书桌屏后的新工程，也不包含迁移说明中指向的其它项目。

## 界面截图

![单词屏保词卡布局参考：480×380 单绿色 HUD 上的单词与释义](docs/screenshots/word-card-reference.png)

词卡布局参考图（480×380，来自旧备份中的界面参考素材）：顶部为时钟、电量与日期，中间词条按比例显示，下方为释义。该图用于展示词卡视觉结构；具体字号、背景与状态栏会随词长、内容类型和固件略有变化。

## 功能

- 桌面常驻词卡：顶部时钟/电量/日期，中间词条或公式，下方释义/备注；按内容自适应字号和行数。
- 词表从 `/sdcard/Download/wordhud.txt` 读取（UTF-8，空行分条，`#` 注释，`[已会] ` 前缀跳过），文件变化后在亮屏时自动重载。
- 内容整行用 `$...$` 包裹时调用 JLaTeXMath 渲染公式。
- 触摸板手势：桌面显示词卡时后滑 3 次将当前词标记为“已掌握”；前滑进入菜单/桌面翻页时隐藏；息屏/亮屏更换词条。
- 单击词卡可播放 `/sdcard/Music` 下的随机音乐并显示进度；再次单击暂停。
- 录制时显示双框 HUD（REC 点、时长、文件大小、CPU/GPU 占用、温度与最高温度条）。
- 低功耗路径：息屏且未播放音乐时停止词卡轮询，亮屏后恢复；该备份还包含环境光感知与渲染优化相关改动。
- 通过无障碍服务、悬浮窗与使用情况访问判断桌面/切页状态。

## 仓库内容

```text
.
├─ AndroidManifest.xml
├─ build.ps1
├─ assets/                           # 图标与公式字体资源
├─ res/
└─ src/com/zrd/wordhud/
   ├─ MainActivity.java / WordService.java / WatcherService.java
   ├─ HudView.java / WordOverlayView.java / RecordingHudView.java
   ├─ WordStore.java / MusicPlayer.java
   └─ AssistClient.java 等
```

不包含：预编译 APK、调试签名密钥、用户词表/已会记录、个人音乐文件、设备序列号或其它真实设备数据。

本开源版本已移除指示灯控制功能：源码不访问 `/sys/class/leds`，也不修改 RGB 指示灯状态；指示灯行为完全由系统管理。

## 外部依赖

公式渲染依赖 JLaTeXMath Android 及其字体资源。原备份压缩包只含源码和 `assets/`，未包含该 JAR；构建前请自行准备兼容版本并放到：

```text
libs/jlatexmath.jar
```

应用需要 `org.scilab.forge.jlatexmath`、`ru.noties.jlatexmath` 相关 API。请从上游/可信构建取得 JAR，并遵守 JLaTeXMath 及其 Android 封装的许可证。`assets/org/scilab/` 下属于 JLaTeXMath 的字体与配置不是本项目原创，适用其上游许可；如上游条款不适用于你的分发方式，请自行替换或移除公式功能。

## 构建

要求 Windows PowerShell、JDK 17、Android SDK（平台 + build-tools）。准备好 `libs/jlatexmath.jar` 后：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
# 输出：.\WordHUD.apk
```

脚本自动探测 SDK/JDK，也支持 `ANDROID_HOME`、`JAVA_HOME`。可使用 `ANDROID_KEYSTORE`、`ANDROID_KEYSTORE_PASS`、`ANDROID_KEY_ALIAS`（可选 `ANDROID_KEY_PASS`）签名；不设置时只在 `build\debug.keystore` 生成临时调试密钥。

## 安装与授权

```powershell
adb install -r .\WordHUD.apk
adb shell appops set com.zrd.wordhud SYSTEM_ALERT_WINDOW allow
adb shell appops set com.zrd.wordhud GET_USAGE_STATS allow
adb shell pm grant com.zrd.wordhud android.permission.READ_EXTERNAL_STORAGE

# 启用无障碍服务（用于监听启动器切页）
adb shell settings put secure enabled_accessibility_services com.zrd.wordhud/com.zrd.wordhud.WatcherService
adb shell settings put secure accessibility_enabled 1

adb shell am start -n com.zrd.wordhud/.MainActivity
```

重装 APK 后无障碍设置可能被系统清除，需要重新启用；不要对应用执行 `am force-stop`，否则系统也可能解绑无障碍服务。

把词表放到眼镜：

```powershell
adb push .\wordhud.txt /sdcard/Download/wordhud.txt
```

词表示例：

```text
serendipity
意外发现珍奇事物的能力

electron
电子；带负电的基本粒子

[已会] present
adj. 当前的，出席的；v. 呈现；n. 礼物
```

## 已知限制

- 项目针对 RG-glasses2 的 480×380 面板与系统服务设计；其它分辨率、Android 版本或 ROM 可能出现布局错位、服务绑定失败或无法隐藏。
- 依赖 `MasterAssistService`、UsageStats、无障碍和系统按键事件等非标准/敏感权限；用户应在了解用途后自行决定是否启用，不使用时可卸载或关闭无障碍服务。
- 录屏/拍照时词卡是否及时隐藏曾存在时序问题；本备份保留当时版本的行为，不保证在所有固件上完美隐藏。
- 部分 IPA 音标扩展字符可能缺少字形；JLaTeXMath 仅支持 LaTeX 子集，`\ce{}`、`\rightleftharpoons` 等可能无法渲染。
- 播放本地音乐、读取词表需要存储权限；Android 14 对旧 targetSdk 的存储行为可能收紧。
- 原备份中的构建脚本只在本机特定 SDK/JDK 路径验证过；本仓库已改为可移植探测，但未在本仓库内重新做完整真机回归。

## 许可

本项目自行编写的源码采用 [MIT License](LICENSE)。JLaTeXMath 及其 Android 封装、字体、Rokid 等第三方组件/名称归各自权利人所有，适用其各自许可证；本仓库只包含旧备份中已有的资源与源码，不包含缺失的 JAR。
