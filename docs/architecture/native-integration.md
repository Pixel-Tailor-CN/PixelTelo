# 原生集成策略

Pixel Telo 致力于通过深度集成 Android 系统 API 来提供原生体验，而不是作为一个外挂层存在。

## 1. Directory Provider API

### 目的

将来电显示的标签（例如“骚扰电话”、“快递外卖”、“企业名称”）直接注入到系统的原生拨号器 (Google Phone app)
中。

### 实现

* **Provider**: 实现一个 `ContentProvider`，用于响应系统对来电号码的查询。
* **Permissions**: 需要申请 `READ_CONTACTS` 权限（专门用于 Provider 读取访问）并在
  `AndroidManifest.xml` 中配置元数据。
* **约束**: 这是主要显示方式。
    * **严禁**: 将悬浮窗 (Overlay) 作为默认行为。Overlay 默认关闭，仅作为用户显式启用并授权的可选
      降级展示，不得替代 Directory Provider 的核心地位。

### 本地号码标签组合

* Directory Provider 必须完整执行现有 `SpamNumberRepository.checkSpam()` 识别查询，本地标签
  不得短路、缩短或替代离线/联网查询，也不得回写 `CheckResult`。
* 显示开关开启时，本地标签与识别查询并行读取；本地标签只参与最终 Cursor 展示。
* 组合显示名由 `NumberLabelPresentation.directoryDisplayName()` 生成，格式为
  `本地 · 数据源 · 社区提示`。社区提示为独立可空字段，不回写来源标签。空白标签丢弃；仅有一项时只显示该项。所有 `DISPLAY_NAME` 与自定义
  `LABEL` 字段使用同一个显示名。
* 是否返回 Directory 行与组合显示名分离：
    * 现有识别结果应拦截时，即使组合名为空也必须返回身份记录，显示名回退为原
      `result.label`（允许空字符串）。
    * 仅有本地标签的安全号码（`shouldBlock == false`）可以返回 Directory 身份记录。
    * 离线 `source == "pixel_text_hub"` 且未命中前置名单规则时，作为身份资料放行，
      `CheckResult.isIdentityProfile` 标记其名称可展示；即使没有本地标签，也返回包含机构名称的记录。
    * 官方社区仅提示时，即使没有其他标签也返回身份记录；保留原识别名称。
    * 既不应拦截、又无可展示的身份资料名称、本地标签或有效社区提示时返回空 Cursor。
* 本地标签查询失败按无标签降级，不得中断识别或影响来电侧 `respondToCall()`。

### 验证

* **测试**: 使用特定的测试号码（例如在拨号器搜索栏输入号码），验证 Provider 是否返回了正确的标签。

### 悬浮窗降级展示

* `IncomingCallOverlay` 仅在用户主动开启并授予 `SYSTEM_ALERT_WINDOW` 后显示联网归属地结果。
* 显示方式支持“固定时长”和“显示至通话结束”。固定时长允许配置 3 至 30 秒，默认 6 秒；
  显示至通话结束时由 `CallStateReceiver` 监听 `PHONE_STATE` 回到 `IDLE` 后立即移除悬浮窗，
  并保留 12 小时安全兜底，避免系统未送达广播时悬浮窗永久残留。
* 样式支持默认“卡片”和可选“简洁文本”。简洁文本不显示背景、边框、图标及重复电话号码，
  只居中显示归属地与标签，并通过文字阴影保证基本可读性。
* 本地标签只参与最终 Overlay 展示，不改变 Overlay 触发条件、拦截语义或 `BlockedCall`
  快照。`CallScreeningService` 仅在显示开关、Overlay 开关均开启且允许联网查询时并行读取
  本地标签；拒接来电仍不展示 Overlay。
* Overlay 分别接收 `localLabel` 与数据源标签，不拼接成一行。本地标签使用主强调色，数据源
  标签沿用原样式；两者都有时分两行，单项为空不留空白行。数据源标签仍排除
  `NETWORK_TIMEOUT`。
* 本地标签查询失败只隐藏 Overlay 本地标签，不得进入 Service 外层 `catch` 改变已决定的
  拦截结果，也不影响 `respondToCall()`。
* 悬浮窗控制器由 Koin 以进程级单例提供，使 `CallScreeningService` 与 `CallStateReceiver`
  操作同一个窗口实例；设置页的位置预览仍使用独立实例，避免影响真实来电状态。

### 社区提示时效

* Directory 最终组装和 Overlay 渲染前校验社区代次与 60 秒有效窗口；只清除失效社区部分，保留原来源和本地标签。
* Overlay 两种样式均有独立社区文本行；已显示窗口随代次变化或期限届满移除该行，不延长窗口寿命、不自动开启 Overlay。
* 本机提交／撤回后发送 Directory notifyChange；系统拨号器刷新时机依赖设备，需 Google Pixel 真机验证。

### 通话状态震动

* 设置页“应用功能”提供“通话状态震动”开关，默认关闭，并明确说明 Android 对去电状态的限制。
* `CallStateVibrationController` 仅把 `RINGING → OFFHOOK` 识别为可靠的来电接通，并在该通话
  `OFFHOOK → IDLE` 时识别为挂断；未接、拒接、拦截和去电均不震动。
* 状态保存在 `SharedPreferences` 中，避免 Receiver 重建或重复广播造成重复震动；关闭开关时立即
  清除瞬时状态。
* 功能使用普通 `VIBRATE` 权限以及系统单次震动效果，不需要运行时授权，不启动常驻 Service。
  设备不支持震动或震动调用失败时只记录 warning 日志，不得阻断悬浮窗移除与通话结束反馈流程。
* 启用开关前必须取得 `READ_PHONE_STATE` 运行时权限，权限缺失或被撤销时保持关闭；瞬时状态按
  subscription 隔离，并通过 wall clock 与 elapsed realtime 双重校验清理跨重启状态。等待接听
  状态最多保留 12 小时，已接通状态在同一启动周期内不因超长通话而过期；应用启动时会再次校验
  权限并持久化关闭已经失去权限的开关。

## 2. CallScreeningService

### 目的

识别系统提供的来电与去电，并根据既有规则决定来电是允许、静音还是拒绝。去电继续进入识别链路，不将其过滤掉；系统只对来电消费筛查响应。

### 逻辑流程

1. **来电**: 系统绑定 `CallScreeningService`。
2. **号码标准化与查询**:
    * Service 保留系统提供的原始号码用于界面展示和 `BlockedCall` 记录。
    * 自定义黑白名单由 `PhoneNumberRuleMatcher` 负责存储规范和匹配候选：明确的 `+国家代码` 与
      `00国家代码` 等价，但不带 `+`/`00` 标记的纯数字号码不跨入明确国际格式。`UserListRepository`
      与历史 UI 的 `CurrentListState` 共同使用该匹配器。
    * `PhoneNumberNormalizer` 继续负责中国号码及已确认的中国移动“和多号/一卡多号”在国内查询域的
      标准化（包括去除 `+86`、`0086` 和 `125831`、`125832`、`125833` 前缀）；该域不改变明确
      非中国国际号码的本地规则语义。
    * `SpamNumberRepository.checkSpam()` 最先检查系统本地通讯录，确认是联系人便直接放行，
      即使用户配置了号码黑名单或强制拦截也不拒接；不再查询离线库或网络。检查只读取联系人 ID，
      无权限、异常或超过 200ms 时返回未确认状态；常规模式继续原识别流程，陌生模式不能将此状态当作非联系人。联系人姓名交由系统拨号器显示。
    * 未确认是联系人时，先查本地白名单和黑名单，再执行明确国际号码门禁。未命中的
      明确非中国国际号码直接放行，不打开 `MastDatabase`，也不获取 Backend Snapshot 或调用官方/
      Self-hosted 实时 Backend；`forceNetworkQuery` 不能绕过门禁。
3. **性能约束 (CRITICAL)**:
    * **本地查询**: 目标 **50ms**，超过 **100ms** 无论命中与否记录 warning；联系人、名单、离线库及联网后的本地规则共用累计 **3 秒**硬预算。
      调用方独立等待有界任务，超时不等待非协作 Binder/SQLite 返回，不再消费迟到结果；返回 `LOCAL_TIMEOUT` 并放行，不伪装成网络超时。
    * **网络回退**: 若本地无结果，通过 `QueryRepository.queryNumber()` 发起 v2 联网查询，
      有效超时可在设置中配置（**1 至 10 秒**，默认 5 秒，`withTimeout` 强制执行）。
      所有联网失败均 Fail Open，并按原因分别记录：`NETWORK_TIMEOUT`（超时）、
      `NETWORK_RATE_LIMITED`（HTTP 429）、`NETWORK_SERVER_ERROR`（其他服务响应异常）、
      `NETWORK_CONNECTION_ERROR`（断网、DNS、TLS 或连接失败）及
      `QUERY_SERVICE_UNAVAILABLE`（Backend 未就绪或被安全策略阻止）。历史记录与 Overlay
      使用对应本地化文案，不得把服务端响应正文或异常消息当作标签展示。
    * **source 清单**: 联网查询只读取本地缓存的 source 配置，**严禁在来电主链路内请求
      source 清单**；source 清单与反馈接口的失败不得影响来电放行。
4. **决策**:
    * **放行**: 常规模式下未找到匹配项或号码安全时放行，按原顺序命中的白名单（号码/标签/归属地）放行。陌生模式仅查询号码名单，不依赖标签或归属地识别。
    * **拒绝**: 在黑名单中找到匹配项，或自动识别为骚扰。
    * **常规处理策略与强制规则**：识别为应拦截且未命中强制规则的号码，可选择“正常放行，仅提示”“静音放行”或“直接拒接”。首次来电使用常规策略，重复来电策略可以覆盖它；安全号码、通讯录、白名单与查询失败仍正常放行。
      设置页与 Service 共用 `CallHandlingPreferences`：优先读取 `call_handling_strategy`；没有有效新值时，旧 `notify_only=true` 映射正常放行，false 映射拒接，新安装默认正常放行。读取不写入偏好，用户选择后保存新键并移除旧键。
      每条黑名单规则自带 `forceBlock` 配置，新建默认开启；命中后直接挂断，忽略常规与重复来电策略。v6→v7 迁移时既有标签/归属地黑名单补为 true，既有号码黑名单保持 false。
    * **陌生来电模式**：`CallHandlingPreferences` 单独保存 `stranger_calls_enabled`、首次/重复策略、时间窗口和配置代次，默认关闭；初始策略为首次拒接、3 分钟内重复正常放行。首次与重复均可独立选择正常放行、静音放行或直接拒接。切换模式不迁移或覆盖常规偏好。
      `checkSpam` 仅对来电筛查与模拟检查启用该模式，Directory 和去电显式传入 `applyStrangerPolicy=false`。顺序仍为通讯录、号码白名单、号码黑名单、国际门禁；可靠查询确定为非联系人后直接返回本地候选，跳过离线骚扰库、网络及其标签/归属地/社区规则。强制号码黑名单保持拒接；非强制号码黑名单使用陌生模式策略。通讯录未知时不应用陌生规则，仅保留明确命中的强制号码黑名单。
      候选携带本次查询的独立策略快照，Service 不读取常规首次/重复策略。仅在陌生模式开关或规范化后的策略实际变化时递增配置代次，旧记录立即失效，下一次来电预加载或登记时清理。原值确认保留当前代次。历史继续使用实际拒接/静音/放行类型，普通陌生号码标签为“陌生来电规则”，不冒充网络骚扰标签，也不创建社区反馈凭据。
    * **重复来电策略**：对设定窗口内再次呼入的已标记号码提供“沿用常规策略”“放行但静音”“完全放行”三种策略。“沿用常规策略”保留存储值 `UNCHANGED`，不参与重复来电判断；另外两项分别覆盖常规策略为静音放行或正常放行。
      常规与重复策略产生的新静音记录均为 `PASS_SILENT`，列表和详情显示“已放行 · 静音”，备注注明是否为重复来电；重复完全放行为 `PASS`，普通仅提示为 `PASS_BUT_NOTIFY`。旧 `PASS_BUT_NOTIFY` 历史保持原样，不根据可编辑备注推断是否静音；新增类型仍属于已放行筛选，不计入静默拒接数量。
    * **重复来电记录**：两种模式沿用各自的整型分钟键 `repeat_call_window_minutes` 和 `stranger_repeat_call_window_minutes`，默认 3 分钟，读写限制在 1–1440 分钟。只登记实际来电中非强制的陌生模式候选，或常规模式下应拦截且重复策略非 `UNCHANGED` 的号码。手动检查、Directory 与去电不读取或更新记录。
      `RepeatCallRepository` 按 `PhoneNumberNormalizer.normalizeForLookup()` 归一化号码，以同一模式上一次登记为起点，间隔在 0 到窗口上限之间（含两端）即视为重复。时钟回拨按首次处理，并用新时间重新计时。为避免双卡来电乱序完成时误删其他号码，仅清理时容忍最多 5 秒的未来时间戳，判定窗口不延长。两种模式各自清理窗口外记录，最多保留最近 256 个号码。
      AppDatabase v14 的 `repeat_call_records` 以模式和归一化号码为复合主键，保存最近时间和策略代次（常规 `marked` 固定为 0，陌生 `stranger` 取当前代次）。仅在来电时并行预加载，缓存就绪且陌生策略代次未变时跳过。仅需重复判定的候选等待加载，最多等到筛查开始后 200 ms。主线程先只读判定，在 `respondToCall()` 成功返回后同步登记首次或重复来电，后台串行写入及清理。社区候选撤销、超时、异常回退和响应失败均不登记。进程重启后恢复已落库的有效记录，超时先依赖内存，读取失败时不追加清理任务。记录不参与系统备份、设备迁移或手动备份。
    * Settings 中的 Test Intercept 通过同一个 `SpamNumberRepository.checkSpam()` 决策入口执行，
      不再强制联网，因此与 `CallScreeningService` 使用相同的模式、名单优先级、国际号码门禁和查询设置；只展示规则候选，不推进真实来电的重复计数。
    * **社区拦截**：仅官方 ACTIVE 且独立开关开启时作为新增候选；不设置 forceBlock，仍遵守前置规则、常规处理策略和重复来电策略。
      使用 `INTERCEPT` 保持既有计数。最终 `respondToCall` 前再次校验社区代次和开关，旧增强不能重新拒接。
5. **动作**: `onScreenCall` 立即返回，由后台执行识别；来电进入回调时即注册 **4.5 秒**截止保护，在系统要求的 5 秒以内预留余量。
    * 查询完成、截止回调和服务销毁通过同一个一次响应门禁调用 `respondToCall`；截止不依赖数据库、偏好或 DI 初始化。
    * 系统响应预算耗尽时立即放行并记为 `SCREENING_TIMEOUT`，与 `NETWORK_TIMEOUT`、`LOCAL_TIMEOUT` 分开呈现。
    * 网络查询本身仍保留 1–10 秒设置；独立筛查预算不修改用户设置或共享查询结果复用规则。
    * 如果被拦截，设置 `skipCallLog` 为 `false`（确保拦截记录出现在历史记录中）并设置 `disallowCall` 为
      `true`。
6. **落库**: 系统响应之后，按现有记录策略异步写入 `BlockedCall`，一并保存 v2 响应中的 `querySource` 与
   `feedbackToken`（状态 `PENDING`）；本地命中、黑白名单命中与所有联网失败没有 token，状态保持
   `UNAVAILABLE`。不为反馈或上报扩大记录范围。本地标签不得写入或覆盖 `BlockedCall.label`。
   官方凭据同时保存原响应号码及到期提示；社区查询结论仅作为历史快照。`communityBlockApplied` 按已发送的最终响应写入，
   仅提示、重复放行和手动测试均为 false；响应失败不将拟拒接决定记为实际拒接。撤回不改写已完成的历史处置。
7. **通话结束反馈提醒**: 回调进入时由 `CallPostProcessingCoordinator` 登记不含号码与凭据的通话代次。
   放行记录异步落库后，若所属代次尚未结束则登记记录 ID 和兼容进程重建的持久标记；若 IDLE 已先到达，立即兑现该记录，不把它留到下一通。
   `receiver/CallStateReceiver`（需 `READ_PHONE_STATE`）收到 IDLE 时先封闭窗口，再收集并去重已登记记录与旧持久标记，
   经 `QueryFeedbackNotifier` 复核当前开关、权限、官方归属、Token 和待反馈状态后弹出通知，内容含号码、标签与数据源，提供“结果准确/结果不准确”
   两个按钮；`receiver/FeedbackActionReceiver` 直接提交反馈并把终态写回 Room。被拒接的来电
   不响铃、不提醒。设置项 `feedback_notification`（默认开启）可关闭；标记有效期 2 小时，
   通知或权限缺失时静默跳过，不影响来电链路。

### 服务隔离

`CallScreeningService` 的系统回调只安排异步识别和截止保护，网络与本地查询由 Repository 执行。
数据库写入、本地展示标签读取和 Overlay 展示均位于响应后的后处理链路，不能延迟 `respondToCall()`。
本地标签读取失败只影响展示，不改变已发送的系统响应。

去电查询使用进程级作用域继续识别与后处理，不受 Service 自动解绑取消，也不重复发送框架已自动处理的筛查响应。
来电 Overlay 请求绑定所属通话代次，在请求时、主线程队列执行时和真正添加窗口前复核；已结束或被新通话替代的旧任务不能重新显示。
IDLE 仅移除已过时的来电窗口，迟到的移除操作不能关闭新通话窗口。设置页的手动预览保留原有行为。

系统响应期限依据 [Android CallScreeningService 文档](https://developer.android.com/reference/android/telecom/CallScreeningService)。Pixel 真机时序与 Provider 缓存刷新仍须设备确认。

## 3. Smartspacer 插件（静默拦截数量 Complication）

### 目的

在常规处理策略为“直接拒接”或黑名单规则强制拦截时，来电会被直接挂断且没有任何提醒。通过
[Smartspacer](https://github.com/KieronQuinn/Smartspacer) Complication 在锁屏/AtAGlance
显示“用户不知情时被拦截的来电数量”，点按打开应用。

### 实现

* **SDK**: `com.kieronquinn.smartspacer:sdk-plugin`（mavenCentral），插件本质是导出的
  `ContentProvider`，受 Smartspacer 专属权限保护，应用自身无需新增运行时权限。
* **Provider**: `smartspacer/SilentInterceptComplicationProvider`，注册于 Manifest
  （action `com.kieronquinn.app.smartspacer.COMPLICATION`）。
* **计数口径**: `smartspacer/SmartspacerInterceptRepository`，统计 `resultType` 为
  `INTERCEPT` 或 `BLACK_LIST`（即被直接挂断、用户无感知）且 `blockTime` 晚于基线的记录数；
  `PASS_BUT_NOTIFY`、`PASS_SILENT` 等已放行记录不计入。
* **清零机制**: 基线时间戳存于 `SharedPreferences`。`MainActivity.onResume` 调用
  `acknowledge()` 更新基线（进入应用即视为已知晓），计数归零后 Complication 自动隐藏。
* **刷新推送**: `BlockedCallRepository.insert` 写入静默拦截记录后调用
  `SmartspacerIntegration.notifyChanged()`；该调用仅发送异步通知，不阻塞来电响应路径，
  且用 `runCatching` 包裹（未安装 Smartspacer 时静默跳过）。
