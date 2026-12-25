# MVVM 架构与技术栈

## 架构概览

Pixel Telo 遵循 **MVVM (Model-View-ViewModel)** 架构模式，严格遵守 **Modern Android Development (MAD)
** 指南。

### 分层设计

1. **UI 层 (View)**
    * **框架**: Jetpack Compose (Material3)。
    * **动态主题**: 支持 Material You (Monet) 进行动态取色。
    * **职责**: 渲染 UI 状态并处理用户交互。Activity/Composable 中**严禁包含业务逻辑**。

2. **表现层 (ViewModel)**
    * **组件**: `ViewModel`。
    * **状态管理**: 使用 `StateFlow` 向 UI 暴露不可变状态。
    * **职责**: 持有 UI 状态，处理 UI 事件，并与 Repository 层交互。

3. **数据层 (Repository)**
    * **模式**: Repository 模式。
    * **职责**: 数据的单一事实来源 (Single Source of Truth)。在本地存储 (**Room**) 和远程数据
      (**Retrofit**) 之间进行调度。
    * **组件**:
        * **本地**: Room Database (SQLite)。
        * **远程**: Retrofit + OkHttp。

## 联网查询数据流（官方与自建 Backend）

### 网络 Client 隔离

网络层按用途划分为以下隔离边界：

* **官方离线同步 Client**：固定 Base URL，只创建 `SyncApi`，只供 `SyncRepository` 下载和检查
  `mast.db`；不接收 Backend、Token、Pin 或自建 URL。
* **官方实时查询 Client**：固定 Base URL，创建 `QueryApi` 与 `OfficialFeedbackApi`。反馈 API 与官方
  查询共用该官方网络栈，但不进入自建 Client。
* **官方社区管理 Client**：由官方查询 Client 派生，`officialCommunity` API 使用固定官方地址；关闭重定向、
  连接重试并用一次性请求体阻止隐式重发，call timeout 为 15 秒，不依赖当前活动 Backend。
* **自建实时查询 Client**：由 `SelfHostedQueryClientFactory` 根据已验证配置动态创建，不注册为固定
  Koin Retrofit 单例，也不复用官方 Client 的 Dispatcher、ConnectionPool、Cookie、Authenticator 或
  TLS 状态。示例 Base URL 只使用 `https://mast.example.com/`。

`AppModule` 使用 `officialSync`、`officialQuery`、`officialFeedback` qualifier 明确依赖归属；其中
`officialFeedback` 是官方查询 Retrofit 创建的独立 API 契约。自建 Client 关闭自动 Redirect，Bearer
Token 只发送到与已验证配置完全相同的 scheme、host 和有效端口。

### 手动诊断与进程隔离

* 来电、Directory、通话广播和离线更新只投递结构化事件到有界单线程队列。队列满时丢弃事件。日志轮转和脱敏在后台完成，不改变筛查预算、门禁顺序或联网路由。
* 主进程用已启动 Activity 计数判断前台。异常时同步保存类型、定位帧和脱敏堆栈，后台交回系统。前台报告页运行在非导出的 :crash 进程，跳过 Koin、震动偏好归一化和离线更新调度。两进程以独立文件锁和原子替换维护待报告记录及历史，只清除与操作匹配的崩溃。
* DiagnosticReportViewModel 调用 DiagnosticRepository。用户提交时才构建 ZIP。数据库用只读连接查询固定元数据和计数，Backend 仅投影已初始化的状态，原始异常消息和非受控 logcat 正文不进入报告。
* 主进程使用独立的 officialDiagnostic 限定符，崩溃进程直接调用相同工厂。固定向官方 POST /api/v1/diagnostic-logs，60 秒总超时，禁用重定向、重连和隐式重发。独立上传不读取自建配置，也不会开启实时号码查询。临时包在请求结束时删除。

### Backend Snapshot 与查询链路

* `QueryBackendProvider` 是活动 Backend 的单一事实来源。每次激活都会发布新的不可变
  `QueryBackendSnapshot`，包含 Backend ID、唯一 `activationId`、`QueryApi`、反馈能力和可选自建身份。
* `snapshot()` 只在短锁内读取已构造引用；查询与 source 刷新使用 `QueryBackendLease` 在完整操作期间持有
  对应 Snapshot/Client。普通切换只退役旧 Client，最后一个 lease 释放后才清理 Token 与网络资源；
  安全阻止则立即 revoke/cancel。配置验证、Keystore 和磁盘操作位于独立命令边界。
* 运行期版本、API Version、Instance ID 或身份 Header 校验失败时，Provider 撤销自建 Snapshot、持久化
  `Blocked` 状态，并让后续调用直接得到不可用状态。来电路径对此 **Fail Open**，且不会读取官方
  Snapshot 或再次请求官方实时查询。
* `QueryRepository.queryNumber()` 一次读取 Snapshot 和该 Backend 专属 source 配置，只发送用户启用且
  最近已知可用的 source；实时来电查询不会临时刷新 source 清单。
* 确认存在于系统通讯录的号码最优先放行，其后依次执行号码白名单、号码黑名单、明确国际号码门禁与陌生来电模式（若同时开启「同时放行归属地白名单」，在陌生来电策略前仅通过本地离线归属地库匹配归属地白名单放行，不联网且不覆盖号码黑名单）。门禁通过后按查询模式分流：禁用联网时仅查本地 `mast.db`；未声明 `baseline` capability 的自建 Backend 先查本地 `mast.db` 再查自建；官方 Backend 或声明 `baseline` 的自建 Backend 采用**在线优先请求 + 本地 `mast.db` 并行预读兜底**（断网、超时、服务端错误或来电筛查接近 4.5 秒预算上限时无缝采用本地兜底结果）。`source == "pixel_text_hub"` 始终视为机构身份资料（`shouldBlock = false, PASS_BUT_NOTIFY, isIdentityProfile = true`），优先于社区覆盖但服从本地黑名单规则。
* `SpamNumberRepository` 继续负责黑白名单、本地离线库和最终拦截决策。联网查询沿用用户配置并夹紧到
  1 至 10 秒的超时；所有联网失败统一放行。`NetworkFailureClassifier` 优先按稳定错误码区分参数错误、
  上游限流/超时/不可用、反馈凭据签发失败、内部异常；未知或缺失错误码按 HTTP 状态兜底，另外区分
  认证失败、响应格式不兼容、连接失败及 Backend 不可用。错误体最多解析 4 KiB，不匹配异常正文。
  日志仅记录稳定分类、HTTP 状态、已知错误码、耗时和通过格式校验的官方 `request_id`，不记录自建
  请求标识、响应正文或敏感信息。历史记录、重试、手动测试和 Overlay 共享本地化文案。
* 本地门禁、离线查询和联网后的本地规则使用累计 3 秒预算，超过 100ms 统一记录 warning；超时返回 `LOCAL_TIMEOUT` 并放行。
  系统筛查回调独立管理 4.5 秒响应预算，返回后由进程级作用域完成记录和展示；系统截止记为 `SCREENING_TIMEOUT`。
  两类超时按失败放行展示，不能伪装成网络超时，也不提供跳过本地门禁的仅联网重试。
* `SyncRepository` 只暴露查询结果与完整性状态，独占离线 Room 连接；校验后的候选原子替换旧库。
  用户确认的下载由唯一 WorkManager 任务执行，自动检查不自动下载。详见[同步策略](sync-strategy.md)。
* 查询成功响应中的 `source` 可省略（Mast 使用 `omitempty`），客户端以空字符串兼容；必要的
  `phone`、`is_spam`、`confidence` 仍严格校验，格式错误不伪装成查询成功。

### source 与反馈隔离

* source 配置按 Backend ID 以 JSON Map 保存到 `query_source_configs`。旧
  `query_source_config` 只迁移到 `official`；自建 ID 为规范化 Instance ID 派生的
  `selfhost:<uuid>`，不会继承官方 source。
* `sourceState` 始终归属于当前 Snapshot。Backend 切换先发布目标缓存或空状态，再异步刷新；所有迟到
  发布都要同时通过 Snapshot 引用和 `activationId` 门禁，避免跨 Backend 及 ABA 污染。首页 source
  WarningCard 还会校验 `sourceState.backendId` 与当前 Ready Backend ID，切换窗口不展示旧告警。
* `BackendQueryResponse` 从 Snapshot 派生可信 Backend ID 和反馈能力。自建响应即使返回反馈 Token，
  也会在这一边界被强制清除。
* `BlockedCall`（AppDatabase schema v9）持久化 `queryBackendId`。Repository、首页 UI 与
  `FeedbackActionReceiver` 三层都只允许 `queryBackendId == "official"` 的有效 Token 进入官方反馈 API；
  自建记录固定为 `UNAVAILABLE`。

### 社区上报与查询增强

* `CommunityReportRepository` 统一提交、分页、撤回、删除和身份重建；CR-1 见[设计契约](../plans/2026-10-15-community-reports-app-design.md)。
  只从记录读取已有官方 Token，核对绑定的 `feedbackPhone` 原字符串；云端列表是管理事实来源，不按号码归一化合并记录。
  report 的可空 `invalidated_at` 和 `invalidated` 状态表示管理员作废，展示优先于撤回；未知状态保守保留且禁用动作。
  Model 的 `canWithdraw`／`canDelete` 统一 UI、ViewModel 与 Repository 动作门禁：作废不能撤回，仅已知状态且
  `withdrawn_at` 非空可删除（包括先撤回后作废）；删除不解除设备号码禁投。撤回并发遇到作废的 200 响应按当前状态接收，
  不误报为已撤回。403 `REPORT_DEVICE_BLOCKED` 映射为独立业务失败，只影响当前设备再次上报该号码，
  不污染 Token 消费状态、不触发自动重试、不阻止其他管理操作；来电决策链路不因作废管理契约而改变。
* `ReportDeviceIdentityStore` 在 `noBackupFilesDir` 用 AtomicFile 保存 32 字节随机身份，请求编码为无 padding base64url。
  管理请求与重建互斥，损坏返回显式错误，重建需要确认。ID 不进入 UI、备份、日志或 SavedState。
* AppDatabase v12–v13 保存独立 `reportTokenState`、`reportSubmittedKind`、凭据号码／到期信息与历史快照（`communityStatus`、`communityBlockApplied`、`communityNormalStatus`、`communityDecision`、`providerIsSpam`、`offlineFallbackApplied`）。上报用途与 `FeedbackStatus` 分离；手动重查局部回写查询元数据与原始 `providerIsSpam` 而不覆盖历史来电处置事实。
* 查询可选扩展以 JsonElement 独立容错；自建的 community、expiry、Token 与请求侧 `community_options` 在 Backend 边界严格隔离。`CommunityReportPreferences` 统一维护默认关闭的“拦截社区标记号码”与“信任社区正常标记”两个开关，并支持可选的社区骚扰/正常生效阈值。阈值留空跟随服务端默认，允许 1–10000，纳入官方查询复用键与 `CommunityQueryEpoch` 代次校验，设置变更会清除官方复用并通知 Directory 刷新。
* 手动备份 v8 只导出社区双向历史与离线兜底展示快照，不导出身份、Token、feedbackPhone、到期信息或用途状态，恢复不填充实时缓存。
* `CommunityQueryEpoch` 和接收时单调时间保护共享、Direct、force、手动查询及最终展示，增强有效期最多 60 秒。
  原始查询复用不缓存最终拦截决定。提交／撤回已发送时即使取消或响应丢失，也保守推进代次并移除官方复用，
  不取消原 Provider 查询、不影响自建复用；随后只请求 Directory 刷新，不承诺系统立即刷新。
* `CallReportViewModel` 隔离详情目标和提交代次；`MyReportsViewModel` 按 report_id 管理列表及写操作，
  每页 20 条、最多保留 100 行，刷新或离页撤销旧分页发布；云端列表不落 Room。
* 系统备份与设备迁移排除 `app-database` 及 WAL/SHM/journal，保留其他原有配置备份行为。
  手动备份 v7 只导出社区历史展示，不导出身份、Token、feedbackPhone、到期信息或用途状态，恢复不填充实时缓存。

### 国际号码规则匹配与查询边界

* `PhoneNumberRuleMatcher` 是纯 Kotlin 的号码规则语义单一事实来源，负责新增规则的存储规范、
  有界匹配候选、明确国际号码判定和精确/前缀匹配。明确的 `+国家代码` 与 `00国家代码` 等价；
  没有 `+`/`00` 标记的纯数字号码保留独立格式域，不与明确国际格式互相匹配。
* 号码展示格式由 `PhoneNumberNormalizer.compactFormattedNumber()` 统一清理：移除空白、ASCII 横线/括号和 Unicode 格式控制字符（双向标记、零宽空格等），按码点处理；保留其他字符供校验拒绝，不通过任意提取数字来改变输入含义。
* 新增/编辑号码规则在格式清理后及国家码标准化后校验：必须包含 ASCII 数字，仅允许开头保留一个 `+`；
  不限制号码长度，以兼容服务短号和前缀规则。表单与 Repository 共用校验，DAO 额外过滤
  旧数据或备份中的空/非法号码，防止空前缀全匹配；这些旧记录保留供用户编辑或删除，不自动清理。
* 名单写入返回 `UserListWriteResult`，区分成功、唯一键重复、无效输入及更新目标已不存在；仅实际唯一键冲突提示“已存在”。表单显示具体校验错误，快捷添加失败保留确认框并提示原因，数据库异常不冒充重复。
* `UserListRepository` 的黑名单、白名单 DAO 查询，以及 `HomeViewModel` 历史记录的
  `CurrentListState` 都使用同一匹配器，避免实际来电命中结果与历史 UI 状态分叉。
* `SpamNumberRepository.checkSpam()` 先执行通讯录放行，再执行本地自定义白名单和黑名单规则，
  随后执行明确国际号码门禁。
  未命中的明确非中国国际号码在来电决策路径中直接放行，跳过 `MastDatabase`、Backend Snapshot
  和官方/Self-hosted 实时查询；`forceNetworkQuery` 也不能越过该门禁。
* 中国号码与已确认和多号场景仍由 `PhoneNumberNormalizer` 负责国内查询域的标准化，随后才进入
  `MastDatabase` 和按设置决定的联网查询。Settings 的 Test Intercept 调用与
  `CallScreeningService` 相同的 `checkSpam()` 入口，并遵循相同的查询设置。

### 标签规则匹配

* 每条黑白名单标签规则有独立的 `tagContains` 选项：默认精确匹配，开启后按区分大小写的字面包含匹配；
  不解释正则或通配符，空白关键词不命中。仅匹配离线库或联网识别的标签，不读取手写本地标签。
* 同一名单内精确规则优先，包含规则按关键词长度降序、ID 升序选择，避免多个命中规则的强制拦截状态不确定；
  黑白名单之间的原有优先级不变。同一关键词仍为一条规则，匹配方式通过编辑修改。
* AppDatabase schema v11 新增 `tagContains`，v10→v11 为所有旧规则填入 false；备份格式 v6 携带
  `tag_contains`，旧备份缺省 false，非标签规则恢复时清除此选项。

### 凭据与配置

* `SelfHostedCredentialStore` 使用 Android Keystore AES-GCM 保存 Token 密文；凭据 SharedPreferences
  同时从 Auto Backup 与设备迁移中排除。
* `SelfHostedConfigRepository` 只持久化规范化 URL、TLS 模式、Pin、服务身份、验证时间、阻止原因和
  Backend 指针，不序列化明文 Token。Backend 与 TLS 模式使用稳定磁盘 codec，不依赖 enum 源码名称。
* 新配置先写候选凭据和候选配置，再通过 journal 原子切换活动指针；恢复无法可靠裁决、Keystore
  失效或配置损坏时保持自建选择但阻止联网，要求用户重新完整验证，不自动切回官方。
* 普通存储提交失败保留当前进程旧 Snapshot、Client 与活动选择；journal 仅用于下次启动裁决。
  运行期安全阻止另写 no-backup AtomicFile 哨兵；哨兵未可靠写入时，在任何活动记录提交前先销毁并
  复核 Keystore 主密钥不存在，使 journal 可能引用的全部槽位密文不可恢复。密钥销毁失败时不提交可能
  刷盘受污染活动指针的记录；只有完整重验证和新活动指针提交成功才解除哨兵。
* `SelfHostedPairingParser` 对扫码、粘贴与手动字段采用同一有界校验，导入只建立本地候选，不发起网络请求。
  `MainActivity` 切换独立管理与配对页并隐藏主导航；管理页展示实际 Backend 状态及操作。
  嵌入式 QR 预览仅识别 QR，离开或暂停时释放相机；`CAMERA` 不进入来电必需权限引导。
* Compose/ViewModel 公开状态只保存非敏感草稿。配对输入控件将 Token 一次性移交为 `CharArray`，验证调用的
  `finally` 与 Job 完成回调共同覆盖成功、失败、取消、拒绝及协程体尚未开始即取消的清零路径，不进入
  `mutableStateOf`、StateFlow 或 SavedState。

## 拦截记录分页与联系人解析

* `BlockedCall` 在 AppDatabase schema v8 新增可空的 `province`、`city`，只持久化联网结果中的省份和城市。
* 拦截记录由 Room `PagingSource` 分页加载，`HomeViewModel` 组合黑白名单状态后输出
  `PagingData<BlockedCallListItem>`，不再为 UI 持有全部历史记录。
* `ContactRepository.resolveNames()` 只解析 Paging 当前已加载窗口中的去重号码，依次尝试原始号码、
  去国家码号码和 `PhoneNumberNormalizer.normalizeForLookup()` 的标准号码。
* 联系人姓名仅保存在有界内存缓存中；未命中结果缓存 30 秒，Provider 查询异常不缓存。
  缓存使用代次保护，联系人变化后未完成的旧查询不能回灌已失效结果。
* 页面恢复时重新建立联系人 ContentObserver，兼容首次无权限、后续授权的场景。
* 联系人姓名不持久化、不进入备份，也不进入 `CallScreeningService` 的实时查询链路。
* 实时识别使用独立的 `ContactRepository.isContact()`，只读取默认本地 Directory 中的联系人 ID，
  不要求姓名非空，不复用页面缓存，联系人增删可在下一次识别生效。候选号码使用
  `PhoneNumberRuleMatcher.matchCandidates()` 并保留原始号码；国内查询域额外尝试 `+86` 格式
  （固定电话移除长途冠码 `0`），兼容非中国地区 Contacts Provider 中保存的中国号码。
  明确境外号码不补充中国国家码，国内和多号前缀仍沿用现有标准化。
* 联系人检查（含排队）预算为 200ms，超过 100ms 记录英文 warning；同步 Provider 查询独立调度，
  调用方超时不等待其结束，使用 `CancellationSignal` 异步通知 Provider 取消。
  无权限、异常、超时均视为未确认联系人，继续原识别流程。
* 联系人命中返回 `PASS`，不携带姓名、来源或反馈 token；`forceNetworkQuery` 不能绕过该放行。
  历史记录的显式联网重试 `queryNetwork()` 仍是用户主动操作，保留原行为。

## 本地号码标签

本地号码标签是独立于识别结果和拦截记录的用户备注，使用 AppDatabase schema v10 的
`local_number_labels` 表持久化（Room library 版本由 `gradle/libs.versions.toml` 管理）。每个归一化号码最多一条标签；号码唯一键由
`PhoneNumberNormalizer.normalizeForLookup()` 产生。

* `LocalNumberLabelRepository` 是本地标签的单一事实来源：号码归一化、40 字符校验、
  空标签删除、写入结果和备份恢复冲突规则都集中在此，UI、Directory Provider 和备份
  不得复制实现。
* `SpamNumberRepository` 与 `CheckResult` 不读取本地标签，也不修改 `CheckResult.label`
  语义。识别、拦截、名单、反馈 Token、`ResultType` 和查询耗时保持原链路。
* 本地标签不得写入或覆盖 `BlockedCall.label`。历史记录只按当前 Paging 窗口动态关联，
  清空拦截记录只清窗口映射，不删除标签表。
* `HomeViewModel` 只观察 Paging 当前已加载窗口中的去重号码；显示开关关闭或窗口为空时
  不建立普通展示订阅，并把 `localLabels` 置为空 Map。详情/管理页的单号码编辑观察不受
  该门禁影响。
* 显示开关由进程级 `LocalNumberLabelPreferences` 暴露 `StateFlow`，键
  `show_local_number_labels`，默认关闭。关闭只隐藏 Directory、Overlay 和历史列表的普通
  展示，不影响编辑、统一管理、存储和备份恢复。
* 统一管理页由 `LocalNumberLabelsViewModel` 单次观察全部标签，并从同一集合派生过滤结果与全量是否为空；首个异步结果到达前保留加载态，避免空结果时误隐藏搜索框。
  页面支持按号码/标签搜索、编辑和删除，不提供任意号码新增。设置页以现有 HorizontalPager 的非底部二级页面进入，不增加 `AppDestinations` 项，也不引入 Navigation Compose。
* 备份格式 v5 把本地标签作为第四个独立选择范围。`BackupData.localNumberLabels` 缺省空列表
  以兼容 v1–v4；当前新导出显式写入 `CURRENT_BACKUP_VERSION`（v7）。显示开关不进入备份。未选择该范围时恢复
  不读取、不修改标签表。

## 依赖注入

我们使用 **Koin** 进行依赖注入。

* **Modules**: 为 Network, Database, Repository 和 ViewModel 定义模块。
* **Scopes**: 使用适当的作用域 (Singleton vs Factory/ViewModel)。

## 异步编程

* **Coroutines**: 用于所有异步操作。
* **Flow**: 用于响应式数据流（数据库观察，Service 事件）。
