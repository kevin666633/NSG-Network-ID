# NSG 网络识别（NSG Network ID）

[![Version](https://img.shields.io/badge/version-1.1.9-blue)](#)
[![Android](https://img.shields.io/badge/Android-6.0%2B%20(API%2023)-green)](#)
[![LSPosed](https://img.shields.io/badge/Xposed%20API-102-orange)](#)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

一款独立的 **LSPosed 模块**（包名 `com.nsgmod.networkid`），用于为 **Network Signal Guru（NSG，`com.qtrun.QuickTest`）** 识别当前驻留小区的设备商、共享状态与 5G 关键配置。

- 整个目录可独立复制与构建，**不依赖 NSG Tweaks**。
- 无桌面图标，不包含 Tweaks 的翻页、搜索、表格或主题改动。
- 仅读取 NSG 数据接口，**不修改 NSG 原生信令解码内容**，也不在信令列表底部或信令详情弹窗中插入额外内容。

> 本项目基于 [h3nnes/nsg-tweaks](https://github.com/h3nnes/nsg-tweaks) 中的独立模块 `nsg-network-id` 二次开发，沿用其 MIT 许可证。

---

## 目录

- [功能特性](#功能特性)
- [识别规则概览](#识别规则概览)
- [安装与使用](#安装与使用)
- [兼容性](#兼容性)
- [目录结构与自行构建](#目录结构与自行构建)
- [复查其他 NSG 安装包](#复查其他-nsg-安装包)
- [注意事项](#注意事项)
- [许可证](#许可证)

---

## 功能特性

### 1. 4G / 5G 设备商识别
- **4G LTE**：支持识别华为、中兴、爱立信、诺基亚、诺基亚/鼎桥、三星。
- **5G NR（SA / NSA）**：支持识别华为、大唐、中兴、爱立信、诺基亚（华为与大唐并列时显示 `华为/大唐`，特征较少时标注 `疑似`）。
- **依据可查**：详情弹窗直接列出当前命中的具体 4G / 5G 识别依据，支持实时测试与日志回放。

### 2. 共建共享与广播 PLMN
- 解析 LTE/NR **SIB1** 及切换重配中的 **`dedicatedSIB1-Delivery`** 广播 PLMN 列表（自动剔除 `npn-IdentityInfoList` 专网条目）。
- 严格按以下两对 PLMN 判定共享：
  - 同时包含 **`46000` + `46015`**（移动 / 广电）→ `是否共享：是`
  - 同时包含 **`46011` + `46001`**（电信 / 联通）→ `是否共享：是`
  - 其他 `460` 开头 PLMN → `是否共享：否`
  - 境外 / 非 `460` PLMN → 不显示该项

### 3. 5G 配置与国内异网漫游
- **双工与配比**：自动计算 TDD 上下行配比（如 `8:2`、`7:3`），详情页附带周期与时隙/符号明细；FDD 小区显示 `双工制式：FDD`。
- **网络能力**：支持识别 **下行 1024QAM**、**高铁专网**、**DSS（动态频谱共享）**。
- **国内 5G 异网漫游**：自动识别国内 8 组异网漫游 PLMN 并在横幅与详情页提示漫游方向。

### 4. 实时 5G 采集与 10 秒确认机制
- 实时 5G（SA / NSA）首次使用或清除缓存后，引导先开关一次飞行模式以获取完整入网信令。
- 重新驻留 5G 后进入 **10 秒整合窗口**：
  - 期间命中特征即**先按现有证据展示初步结果与依据**，不再空白干等。
  - **顶部横幅不显示倒计时**（未匹配到特征前显示 `采集中`，匹配后直接显示设备商）。
  - **详情弹窗显示 `(Xs后确认)` 与剩余秒数提示**，满 10 秒后自动去掉倒计时并确认结果。
- 切换基站后仍按现有信令判断并展示，同时在详情页提示：`提示：已切换基站，结果不一定准确，请重新开关飞行模式。`
- **4G LTE 与日志回放**直接识别，不受飞行模式门控限制。

### 5. 多信令整合、隔离与稳定性
- **多条信令去重整合**：自动合并同一小区的多条 `RRCReconfiguration` 与拆分的能力查询消息，避免单条信令漏特征（详情页依据仅展示命中的特征本身，不刷屏显示重配条数）。
- **防串扰与防覆盖**：按物理小区（`ARFCN + PCI`）建档并结合 `cellIdentity` 与消息序号校验，降低同频同 PCI 冲突及回看旧信令导致的误覆盖；NR-SA 模式下不回退复用旧 LTE 共享状态。
- **自动重置**：切卡、切换数据源、回放倒退或开启飞行模式时自动重建识别状态。
- **防并发崩溃**：对 NSG 的 `DataSource.printDetail` 调用进行加锁串行化，并在用户手动点开信令详情时暂停后台扫描，避免并发解码引发闪退。

### 6. 轻量展示与快捷控制
- **顶部横幅**：在 NSG 顶部小区信息（`cgi_fragment`）下方插入一行摘要，展示 `设备方`、`tdd配比`、`是否共享`、`异网漫游`；无结果时不占用显示空间。
- **详情弹窗**：点击顶部识别条，或打开右上角 **⋮ → 网络识别**（普通模式、高级模式均支持）即可查看完整信息与依据。
- **横幅开关**：弹窗内可随时关闭/开启「显示顶部识别条」（默认开启，独立持久化保存）；关闭后后台仍继续识别，可随时从菜单查看。
- **清除缓存**：仅清空当前识别记录并按当前位置重新扫描，不会删除 NSG 日志或设置。

---

## 识别规则概览

### 4G LTE（SIB2 PUCCH 功控偏移 `Format 1 / 1b / 2 / 2a / 2b`）

| `deltaF` 组合 | 识别结果 |
| --- | --- |
| `0 / 3 / 1 / 2 / 2` | 华为 |
| `2 / 3 / 1 / 2 / 2` | 中兴 |
| `0 / 3 / 0 / 0 / 0` | 爱立信 |
| `2 / 3 / -2 / 0 / 0` | 诺基亚 |
| `0 / 1 / 0 / 0 / 0` | 诺基亚/鼎桥 |
| `0 / 1 / 2 / 2 / 2` | 三星 |

### 5G NR（多信令加权评分）

综合 `SIB1`、`UECapabilityEnquiry`、`RRCSetup`、`RRCResume`、`RRCReconfiguration` 中的多项特征累计得分：
- 最高分 `≥ 3` 且领先第二名 `≥ 2` → 直接输出对应设备商。
- 最高分 `≥ 1` 且严格大于第二名 → 输出 `疑似<设备商>`。
- 华为与大唐并列最高分 → 输出 `华为/大唐`。

主要参考特征：
- **华为**：能力查询最大载波数 / SUL 频段（如 n80/n81/n83）、SIB1 配置 SUL、RRC Setup PUCCH 偏移（`f2=1, f3=3`）、`p0-nominal=-100`（及 `p0-NominalWithGrant=-74`）、`msg1-FrequencyStart`（`8/11/13`）。
- **大唐**：`ims-EmergencySupport`、`useFullResumeID`、能力查询最大载波数且无 SUL、RRC Setup PUCCH 偏移（`f3=6`，其余为 `0`）、`p0=-100/-74`。
- **中兴**：`p0` 组合（`-76` 与 `-96/-100/-104`）、RRC Setup PUCCH 偏移（`f1=-6, f2=7`）、`msg1-FrequencyStart`（`1/2/4`）、SIB1 `ranac`、能力查询频段组合。
- **爱立信**：`pdcch-DMRS-ScramblingID = PCI + 1008`、MFBI 频段（`n14+n28` / `n41+n90`）、`omitEN-DC=true`、RRC Setup 无 PUCCH 功控、PUSCH 完全补偿路损（`alpha1` 及低 `p0`）、SR 使用 PUCCH 资源 31、PUCCH 资源集（集 0 `0-7` / 集 1 `8-9`）、ZP-CSI-RS 编号（`12/13/16-23`）、Beta 偏移（`8/10/7`）、SRS 配置（`comb2` / 位置 4 / `seqId 0`）、MAC 参数组合、SSB 单波束、仅非周期 CSI 且未开 `timeRestriction`、允许 RRC 分段。
- **诺基亚**：`p0=-110/-100`、能力查询含 `n26/n65`、允许 RRC 分段。

### 国内 5G 异网漫游 PLMN

| PLMN | 漫游方向 | PLMN | 漫游方向 |
| --- | --- | --- | --- |
| `46050` | 中国移动 → 中国电信 | `46031` | 中国移动 → 中国联通 |
| `46051` | 中国广电 → 中国电信 | `46032` | 中国广电 → 中国联通 |
| `46021` | 中国电信 → 中国移动 | `46060` | 中国电信 → 中国广电 |
| `46022` | 中国联通 → 中国移动 | `46061` | 中国联通 → 中国广电 |

---

## 安装与使用

### 环境要求
- **Android**：6.0 及以上（`minSdk = 23`）
- **Xposed 框架**：支持 **libxposed API 102** 的 LSPosed
- **宿主应用**：Network Signal Guru（`com.qtrun.QuickTest`）

### 安装步骤
1. 安装 `NSG-Network-ID-1.1.9.apk`（同签名旧版可直接覆盖升级；模块无桌面图标）。
2. 在 LSPosed 中启用 **「NSG 网络识别」**，作用域仅勾选 **Network Signal Guru（`com.qtrun.QuickTest`）**。
3. 如同时安装了带网络识别功能的 Tweaks 集成版，请先在 NSG 的 **设置 → 实验** 中关闭「NSGMod: 网络识别」，或停用旧模块；不含识别功能的 Tweaks 可正常共存。
4. 强行停止 NSG，重新打开并开始测试或回放日志即可。

### 常见横幅状态
- `请开关飞行模式`：实时 5G 尚未执行飞行模式重入网（或切基站后暂未匹配到任何特征）。
- `飞行中,请关闭`：当前处于飞行模式，等待关闭。
- `等待5G入网`：已关闭飞行模式，等待重新驻留 5G 小区。
- `采集中`：处于飞行后 10 秒窗口内，尚未匹配到设备商特征（点开详情可看剩余秒数）。
- `未识别`：10 秒窗口结束仍未匹配到设备商特征，可再次开关飞行模式重试。

---

## 兼容性

模块按 `HeaderCGIFragment` 更新方法签名、视图层次和 `DataSource` 接口动态匹配宿主，**不按 NSG 版本号硬编码放行**；仅在 `cgi_fragment` 之后、`viewpager` 之前插入顶部横幅，未找到合适位置时仍可通过右上角菜单查看。

以下 NSG APK 在原有 1.1.0 兼容检查中通过了结构检查与 Android 14 模拟器验证（`1.1.9` 真机验证请以实际安装设备为准）：

| NSG APK | 更新方法 | 普通 / 高级模式菜单回调与布局 |
| --- | --- | --- |
| 4.8.8 | `c` | 通过 |
| 4.8.9 | `b` | 通过 |
| 4.8.12 | `b` | 通过 |
| 4.8.15 | `b` | 通过 |
| 4.8.17 | `b` | 通过 |

> 如宿主大幅变更数据接口或布局结构，模块可能无法显示。排查问题可查看 Logcat 标签 `NSGNetworkId`。

---

## 目录结构与自行构建

```text
nsg-network-id/
├── app/     # 独立 LSPosed 模块入口、清单、资源与签名构建配置
├── core/    # 核心解析、识别引擎、飞行模式门控、扫描器、UI 与单元测试（与 nsg-band-hook 共享）
├── libs/    # libxposed-api-102.jar
└── tools/   # 宿主兼容检查、模拟器烟雾测试、流测试与签名脚本
```

### 构建与测试（Windows PowerShell）

环境参考：JDK 21、Android SDK Platform 37、Build Tools 36.0.0。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

- 调试包：`app/build/outputs/apk/debug/app-debug.apk`
- 发布包默认未签名；如有已有签名材料，执行 `.\tools\sign-release.ps1`（输出至 `app/build/outputs/apk/release/NSG-Network-ID-1.1.9.apk`）。
- 首次自行签名可运行 `.\tools\sign-release.ps1 -CreateKey`，密钥将保存在本机 `.signing/`（口令由 Windows DPAPI 保护，请注意妥善保管且勿提交至仓库）。不同签名不能覆盖安装。

---

## 复查其他 NSG 安装包

需安装 Python 3 与 Android SDK（后两项需提前启动 Android 14 模拟器并安装 SDK Platform 34，序列号按本机替换；脚本不会安装宿主）：

```powershell
python tools/check_host.py NSG.apk
python tools/smoke/run.py --serial emulator-5586 NSG.apk
python tools/flow/run.py --serial emulator-5586
```

---

## 注意事项

- 识别结果基于空口信令广播与配置特征推断，受各地运营商策略、基站版本与软参差异影响，**仅供参考**。
- 共建共享仅识别同频多 PLMN 广播（MOCN）中的指定组合，不代表物理共址/铁塔共享关系。

---

## 许可证

本项目基于 [MIT License](LICENSE) 开源，源自 [h3nnes/nsg-tweaks](https://github.com/h3nnes/nsg-tweaks)（保留原版权声明）。
