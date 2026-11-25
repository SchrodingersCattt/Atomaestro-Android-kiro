# 隐私政策草稿(简体中文)

> **草稿 / DRAFT** — 起草日期:2026-11-13。**非法律文件**,未经法务或开发者审阅,不可直接发布。
> 仅记录从仓库源码及配置中**已确认**的数据处理方式;无法确认的内容以 **[待审阅]** 标出。本草稿不主张"绝对隐私"。

## 1. 责任主体与联系方式

- 开发者/运营主体:[待填写: 名称]
- 联系方式:[待填写: 邮箱/地址]
- 生效日期:[待填写]  最近更新:[待填写](草稿起草日期 2026-11-13)

## 2. 已确认的事实(依据)

| 事实 | 依据 |
| --- | --- |
| **源码** manifest 中未声明任何 `<uses-permission>`,包括 `INTERNET` | `app/src/main/AndroidManifest.xml`(注释:"No permissions … fully offline") |
| **最终签名 APK(合并后 manifest)**:`aapt dump permissions`(Android build-tools 36.0.0,由用户独立运行)显示只声明并使用一项权限 `dev.mattervis.android.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`,protectionLevel 为 0x2(signature),属库生成的应用自有签名级权限;**未观察到** `INTERNET` 或存储权限 | 用户对最终签名 APK 的 `aapt` 输出。仅为权限检查,**不是**完整组件审计,**未**在真机验证 |
| 文件通过系统文档选择器打开(`ACTION_OPEN_DOCUMENT`)和保存(`ACTION_CREATE_DOCUMENT`),仅在您选择文件时访问该文件 | `MainActivity.kt` |
| 打开的 CIF 会被复制到应用缓存目录 `cacheDir/cif` 下的临时文件供分析使用,并在替换、失败、退出等情形下删除 | `SessionViewModel.kt`、`CifInput.kt`、`SessionController.kt` 中的 `delete()` 调用 |
| 分析由应用内置的 Python(Chaquopy)在设备本地运行 | `PythonCifBackend.kt`、`app/src/main/python/bridge.py` |
| 分析前,`app/src/main/python/cif_validation.py` 在本地读取该临时 CIF 副本做完整性检查(只读,不修改文件,不联网) | `cif_validation.py`、`bridge.py`(经源码阅读;**[待审阅]** 未在真机运行验证) |
| 导出的 CIF 仅写入您通过系统界面选择的位置;应用不删除目标文档 | `MainActivity.kt`、`README.md` |
| 在 `app/src/main` 中未发现应用自有的网络访问、广告、统计、崩溃上报 SDK 代码;声明的 AndroidX/Material/Kotlin 依赖中不含此类 SDK | 源码搜索与 `app/build.gradle.kts`(仅搜索了 `app/src/main`;**[待审阅]** 见 4 节) |
| 源码中未发现读写 `SharedPreferences` 或 `filesDir` 的应用代码 | 源码搜索(`getSharedPreferences`、`filesDir` 无匹配)。**注意**:下一行的会话恢复副本使用的是 `noBackupFilesDir`,不是 `filesDir` |
| **会话恢复副本(新增)**:为在系统终止进程后重建会话,应用在 `noBackupFilesDir/session`(应用私有存储)保留**一份**本地记录:① 所打开 CIF 的纯文本副本(上限 64 MiB;`.cif.gz` 保存的是解压后的内容);② 在可能时,保存旧版本"提交主要组分"的结果 JSON(snapshot + CIF,上限 32 MiB),以及最近一次生成的候选结构 JSON(上限 16 MiB);③ 一个小的 `meta.json`(记录标识、源文件显示名(截断至 256 字符)、字节数)。**不**保存源文档的 SAF URI(因此不保留 URI 访问权限)、导出目标位置或任何视图状态。文件未加密,也无校验和 | `SessionStore.kt`、`SessionController.kt`、`SessionViewModel.kt`、`README.md`(经源码阅读;**[待审阅]** 未在真机验证) |

## 3. 我们处理哪些信息(草稿文案)

- **您选择的 CIF 文件内容**:仅在您主动打开文件时读取,在设备本地解析和显示。根据现有代码,应用本身不会将其上传到开发者服务器(在最终签名 APK 的权限检查中未观察到网络权限)。
- **您导出的 CIF 文件**:仅在您选择"导出"并指定位置后写入该位置。
- **临时文件**:为分析而在应用缓存目录创建的 CIF 临时副本,应用会尝试删除;若应用被强制终止,残留文件的清理时机 **[待审阅: 核实 `CifInput.kt` 启动时清理逻辑的实际覆盖范围]**。
- **本地会话恢复副本**:为了在系统终止应用进程后能重新显示您上次打开的结构,应用会在设备本地的应用私有目录 `noBackupFilesDir/session` 中保留**一份**记录(同一时间只有一份):您所打开 CIF 的文本副本(最大 64 MiB;`.cif.gz` 为解压后的内容)、在可能时包含"提交主要组分"的结果(最大 32 MiB),以及记录元数据。这些文件**未加密**,仅依赖应用私有存储的系统隔离。应用**不**保留源文档的 SAF URI 或访问权限,不修改您的原始文件。该副本不会被应用上传(同上,未观察到网络权限)。
  - **清除时机**:打开另一个 CIF 时,旧记录**保持不变**,直到新文件完整加载、校验并成功保存新记录后才被替换;新文件加载失败或被取消时,旧会话与旧记录均保留(若新会话的恢复副本无法保存,会刻意保留旧记录并警告);用户主动退出应用(ViewModel 被清除,如结束 Activity)时清除;记录被判定为无效(`Invalid CIF`)或损坏/不一致时删除。
  - **例外**:若记录**尚未被成功恢复**(恢复进行中、因非损坏证据的原因失败、或等待重试),退出时**不会**删除,因为用户从未看到过该会话。该记录会保留到恢复成功、被另一个 CIF 替换、或应用数据被清除/应用被卸载。
  - **重试与警告**:恢复因可能的临时原因失败(Python 启动、内存压力、I/O 错误、未归类的分析错误)时,保留记录,显示错误及"Retry recovery"操作,下次启动再次尝试。若无法保存恢复副本(写入失败、空间不足、超过大小上限),应用仍可正常使用当前会话,但会持续显示警告:系统关闭应用后需重新打开 CIF;若已提交的结果未能保存,警告会提示"立即导出 CIF";成功导出后警告清除。
  - **已知限制**:保存的提交结果缺失、损坏或无法解析时,仅恢复源文件,丢弃提交结果,需重新提交才能导出;未通过大小/一致性检查的记录会被丢弃(不会显示部分会话);无校验和或加密;**图层、无序分组选择、显示模式(Unit cell / As loaded)和相机视角均不会恢复**,恢复后回到默认值。
  - 上述行为**均未在真机上验证**;系统级"清除缓存/数据"、厂商任务清理和备份/恢复的实际表现 **[待审阅: 未验证]**。
- 我们**不**主动收集账号、位置、联系人、设备标识符或支付信息:代码中未发现相关逻辑。**[待审阅]** 须在最终发布构建上复核。

## 4. 备份与设备迁移(manifest / 备份规则实际允许的内容)

Manifest 设置 `android:allowBackup="true"`,并引用:

- `res/xml/backup_rules.xml`(`fullBackupContent`,适用于 Android 11 及以下的自动备份):
  `<include domain="file" path="."/>` + `<exclude domain="file" path="no_backup/"/>`,即允许备份应用 `files/` 目录(`no_backup/` 除外)。
- `res/xml/data_extraction_rules.xml`(Android 12+):`cloud-backup` 与 `device-transfer` 均仅包含 `sharedpref` 域(排除 `device.xml`),**未包含 `file` 域**。

据此可确认:

1. 备份规则**不包含**缓存目录(`cacheDir`,CIF 临时副本所在位置)——Android 自动备份默认不备份缓存。**[待审阅: 以 Android 当前官方文档为准]**
2. 备份规则允许备份 `files/` 与 SharedPreferences,但**未发现应用代码向这些位置写入内容**,故当前预期无应用数据进入备份。这是对源码的推断,**[待审阅]**:Chaquopy 运行时或第三方库可能在 `files/` 或 SharedPreferences 中写入内容(如 Python 资源提取缓存),**尚未在真机上核实实际目录内容**。
3. `fullBackupContent` 与 `dataExtractionRules` 对 `file` 域的处理不一致(旧系统包含、Android 12+ 不含),可能是模板默认值而非有意设计 **[待审阅: 开发者决定是否关闭备份或收紧规则;本草稿未改动任何配置]**。
4. **会话恢复副本的位置**:`noBackupFilesDir/session`(即 `no_backup/` 下)。按 Android 文档,`noBackupFilesDir` 因其位置而被排除在自动备份之外,且 `backup_rules.xml` 也显式排除 `no_backup/`;`data_extraction_rules.xml` 未包含 `file` 域。据此**预期**该副本不会进入备份或设备迁移,但这是基于平台约定的推断:**未检查**任何设备或云备份的实际内容,本草稿对云端/系统/厂商行为不作绝对保证 **[待审阅: 未在真机验证]**。
5. 若系统备份开启,备份目的地与处理方由设备厂商/Google 等系统服务决定,不受本应用控制;不同厂商(如小米、华为)的云备份行为 **[待审阅: 未测试]**。

## 5. 第三方组件

应用包含 Python 依赖 NumPy、NetworkX、Click、MatterVis、MolCrysKit 以及 Chaquopy 运行时库等,见 `03-third-party-inventory.md`。**[待审阅]** MatterVis 的传递依赖及其代码是否有任何联网行为:本草稿仅确认源码 manifest 无 `uses-permission`、最终签名 APK 的 `aapt` 权限输出中无 `INTERNET`(仅一项应用自有签名级权限);应用被安装时 Android 会阻止无 `INTERNET` 权限的应用联网,但这属于平台行为 **[待审阅: 未在真机测试验证]**。

## 6. 数据共享、保留与删除

- 向第三方共享:根据已确认事实,应用自身不发送数据 **[待审阅]**。
- 保留:除缓存中的临时副本外,应用还会在本地保留**一份**会话恢复副本(CIF 文本及可能的提交结果,见第 3 节),直至被替换、主动退出清除,或(未成功恢复时)保留到恢复成功、被替换、清除应用数据或卸载。您导出的文件由您自行管理和删除。
- 您可清除应用数据或卸载应用以清除其本地数据(包括恢复副本)。系统备份中是否残留数据 **[待审阅]**。

## 7. 儿童、跨境、适用法规

[待审阅: 未评估。须由开发者/法务根据发布地区(如中国大陆的个人信息保护法要求、各商店审核规则、Google Play 数据安全表单)确定,本草稿不作法律判断。]

## 8. 政策变更

[待填写: 变更通知方式]

## 待办摘要

- [ ] 确认主体名称与联系方式
- [x] 最终签名 APK 的 `aapt dump permissions` 已由用户运行:仅一项应用自有签名级权限,无 `INTERNET`/存储权限(见第 2 节)
- [ ] 完整合并 manifest 的组件审计(activity/service/receiver/provider 等)——**未做**
- [ ] 备份(第 4 节)与隐私审阅仍为开放项
- [ ] 真机检查备份内容(`adb shell bmgr` 等)——**未做**
- [ ] 会话恢复副本(`noBackupFilesDir/session`)的真机行为:进程终止后恢复、重试、清除、备份排除——**未验证**
- [ ] 数据安全表单/隐私政策需如实披露本地恢复副本(第 3 节)——**待审阅**
- [ ] 法务审阅
