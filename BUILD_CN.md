# NSG 网络识别 1.3.0 中文独立构建指南

本说明适用于从独立源码归档 `NSG-Network-ID-1.3.0-source.zip` 解压后的任意干净目录执行完整测试、Lint 检查、APK 构建、模拟器回归验证与自主签名。

---

## 一、环境前提与依赖说明

1. **JDK**：JDK 17 或更高版本（推荐 JDK 21；工程 `sourceCompatibility` / `targetCompatibility` 为 `JavaVersion.VERSION_17`）。
2. **Android SDK**（设置环境变量 `ANDROID_HOME`）：
   - `platforms;android-37`（与 `app/build.gradle` 中 `compileSdk = 37` 对应）
   - `platforms;android-34`（用于 `tools/smoke/run.py`、`tools/flow/run.py` 与 `tools/ab/run-ab.py` 的 `app_process` 字节码编译）
   - `build-tools;36.0.0`（含 `d8.jar`、`aapt`、`apksigner.jar`）
3. **本地库与构建工具**：
   - 源码包已自带 `gradlew`、`gradlew.bat`、`gradle/wrapper/` 与 `libs/libxposed-api-102.jar`。
4. **网络或本地 Gradle 缓存要求**：
   - 首次在全新机器构建时，Gradle 需要联网解析 Android Gradle Plugin（AGP）、AndroidX/编译工具及 `junit:junit:4.13.2`；若需完全离线构建，请提前准备包含相同依赖的本地 Gradle 缓存并通过 `GRADLE_USER_HOME` 指定。
5. **可选模拟器/宿主检查依赖**（仅运行 `tools/` 脚本时需要）：
   - Python 3.8+、`adb` 与 Android 14（API 34）模拟器（如只读模式启动的 AVD）。

---

## 二、目录校验（解压后核对）

确保源码目录包含以下内容且不包含任何 `.signing/`、私钥、口令或个人本机路径配置（`local.properties`）：

- `gradlew` / `gradlew.bat` 与 `gradle/`
- `settings.gradle`、`build.gradle`、`gradle.properties`
- `app/`、`core/`、`libs/libxposed-api-102.jar`
- `tools/check_host.py`、`tools/smoke/`、`tools/flow/`、`tools/ab/`、`tools/sign-release.ps1`
- `README.md`、`BUILD_CN.md`

---

## 三、标准测试、Lint 与打包命令（Windows PowerShell）

打开 PowerShell 进入源码根目录，确保 `ANDROID_HOME` 已指向有效 Android SDK：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

预期产物与报告位置：
- **单元测试报告**：`app/build/reports/tests/testDebugUnitTest/index.html` 与 `app/build/test-results/testDebugUnitTest/*.xml`
- **Lint 检查报告**：`app/build/reports/lint-results-debug.html` 与 `app/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt`
- **Debug 安装包**：`app/build/outputs/apk/debug/app-debug.apk`
- **未签名 Release 安装包**：`app/build/outputs/apk/release/app-release-unsigned.apk`

> 注意：源码包中不附带作者发布私钥 `.signing/`。如需同签覆盖原作者发布的正式版，必须由持有原 `.signing/network-id.p12` 密钥库与口令的环境执行签名；自行构建请使用下文自签方式（不可用新密钥覆盖原签名安装包）。

---

## 四、APK 签名与验证流程

### 方式 A：使用原作者既有的 `.signing/` 密钥材料（仅限持密环境）

将既有的 `.signing/` 放到工程根目录后执行：

```powershell
.\tools\sign-release.ps1
```

### 方式 B：生成自己的发布密钥并签名

```powershell
.\tools\sign-release.ps1 -CreateKey
```

脚本会在本机工程目录下生成 `.signing/network-id.p12` 与受 Windows DPAPI 加密的 `.signing/network-id.dpapi`，输出签名成品：
`app/build/outputs/apk/release/NSG-Network-ID-1.3.0.apk`。

### 校验签名与安装包元数据

```powershell
& "$env:ANDROID_HOME\build-tools\36.0.0\apksigner.bat" verify --verbose --print-certs .\app\build\outputs\apk\release\NSG-Network-ID-1.3.0.apk
& "$env:ANDROID_HOME\build-tools\36.0.0\aapt.exe" dump badging .\app\build\outputs\apk\release\NSG-Network-ID-1.3.0.apk
Get-FileHash -LiteralPath .\app\build\outputs\apk\release\NSG-Network-ID-1.3.0.apk -Algorithm SHA256
```

---

## 五、宿主预检与只读 Android 14 模拟器回归验证

1. **宿主 APK 静态预检**（需提供本地 NSG 安装包，不安装、不执行宿主代码）：
   ```powershell
   python tools/check_host.py path\to\NSG.apk
   ```

2. **启动只读 Android 14 模拟器（不影响真实手机）**：
   ```powershell
   & "$env:ANDROID_HOME\emulator\emulator.exe" -avd <你的Android14_AVD> -no-window -no-audio -no-snapshot-save -read-only
   ```

3. **宿主绑定烟雾测试 & Xposed 流测试**：
   ```powershell
   python tools/smoke/run.py --serial emulator-5554 path\to\NSG.apk
   python tools/flow/run.py --serial emulator-5554 --apk app\build\outputs\apk\release\NSG-Network-ID-1.3.0.apk
   ```

4. **基于对照探针的 A/B `app_process` 复现**：
   ```powershell
   python tools/ab/run-ab.py --serial emulator-5554 --probe130 app\build\outputs\apk\release\NSG-Network-ID-1.3.0.apk
   ```
   （脚本会将纯探针与桩测试类独立编译为无业务实现的临时 DEX，与指定 APK 一并加载运行并校验连续两次执行输出完全确定一致。）
