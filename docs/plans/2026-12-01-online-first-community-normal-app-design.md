# 在线优先来电决策与社区「标记正常」：App 设计方案

**日期**：2026-12-01（2026-12-02 增补 V2 冻结与官方 V3 接口演进）

**状态**：已完成代码落地与本地构建静态验证，待服务端迁移部署及 Pixel 真机验收（关联 Issue #20）

**适用项目**：Pixel Telo Android App

## 1. 背景与目标

在旧有“本地离线库优先、命中即不联网”流程下，命中 `mast.db` 的来电不会请求官方查询接口，因而无法获得官方 `feedback_token`，用户面对离线库误标号码（如正常验证码/服务专线被第三方标为广告推销）时无法向社区反馈；同时，离线库无法在不污染默认离线数据的前提下按用户开关动态反映社区状态。

本方案将联网模式升级为**「在线优先（服务端三重处理）+ 本地离线库并行兜底」**，并在现有社区「标记骚扰」基础上对称增加独立的**「标记正常」**能力：

1. **版本演进与向下兼容**：官方服务端完全冻结既有 `/api/v2/query` 与 `/api/v2/community/reports/*` 契约保障旧版客户端零破坏兼容，新版官方在线优先三重决策与社区双向投票统一承载于新增 **`/api/v3/*`** 接口；`GET /api/v2/sources` 与 `POST /api/v2/query/feedback` 保持不变。
2. **统一强凭据边界**：「标记骚扰」与「标记正常」100% 强制要求官方在线查询签发的有效 `feedback_token` 与 `device_id`，不引入任何免凭据上报通道，不削弱现有防重放、限流、作废与设备禁投机制；命中 `pixel_text_hub` 权威身份时服务端不签发第三方 `feedback_token`。
3. **默认禁用社区干预**：社区「拦截骚扰」与「信任正常放行」两个开关在客户端均**默认关闭**，仅在用户显式开启后随官方 `POST /api/v3/query` 请求传入 `community_options` 参与服务端合成决策。
4. **离线库退居纯净兜底**：`mast.db` 保持唯一一份纯净离线库，Schema 零变更；断网、超时或服务端异常时 0ms 切换并行预读的本地离线库结果，纯离线模式（开启“禁用联网查询”）行为完全保留。
5. **自建服务完整兼容**：自建服务端维持 `api_version = 2`（`POST /api/v2/query`）不变，并按声明的 `capabilities` 智能分流——声明 `"baseline"` 的新版自建实例同样采用在线优先 + 手机离线兜底；未声明 `"baseline"` 的 Vercel 或旧版自建实例自动保留手机本地离线库前置检查，全程严格维持自建与官方的实时查询隔离。

本文件位于公开仓库，仅描述客户端行为、公开协议契约（V3 / CR-2）、自建兼容边界及验证要求；社区计票阈值、对抗公式、服务端表结构与管理端实现由服务端独立维护。

相关事实来源：

- [MVVM 架构](../architecture/mvvm-structure.md)
- [同步策略](../architecture/sync-strategy.md)
- [社区骚扰上报 App 方案](2026-10-15-community-reports-app-design.md)
- [自建实时查询客户端设计](2026-08-08-self-hosted-query-client-design.md)
- `app/src/main/java/vip/mystery0/pixel/telo/data/repository/SpamNumberRepository.kt`
- `app/src/main/java/vip/mystery0/pixel/telo/service/TeloCallScreeningService.kt`

---

## 2. 已确认的核心产品规则

1. **查询模式收敛**：不增加额外的“本地优先”档位；未开启「禁用联网查询」即采用新流程，开启「禁用联网查询」则仅查询本机 `mast.db`，不发起任何网络请求。
2. **本机个人规则始终最高**：系统通讯录、本地号码白名单、本地号码黑名单、明确国际号码门禁、陌生来电模式，以及联网返回后的本地归属地黑白名单、本地标签黑白名单，优先级始终高于服务端与社区结论。
3. **社区开关默认关闭且显式传递**：
   - `block_spam`（拦截社区标记的骚扰号码）：默认 `false`。
   - `trust_normal`（放行社区标记为正常的号码）：默认 `false`。
   - 仅当活动 Backend 为 `official` 时，App 调用专属 `OfficialQueryV3Api`（`POST /api/v3/query`）并携带 `community_options`；自建 Backend 继续调用纯 v2 `QueryApi`（`POST /api/v2/query`）且不发送 `community_options`，设置页将两个社区开关置灰并保留原配置值，切回官方后自动恢复。
4. **双向社区上报均需官方 Token**：
   - 「标记骚扰」与「标记正常」统一走 `POST /api/v3/community/reports`，请求体携带 `{ device_id, feedback_token, kind: "spam" | "normal" }`，不采集任何自由文本、本地标签、通讯录或通话内容。
   - 仅当该记录原始查询结论为骚扰（`provider_is_spam == true`）或当前社区骚扰生效（`community.status == "active"`）时，才展示并允许提交「标记正常」。
   - 同一安装对同一号码最多同时持有 1 张有效社区票（`spam` 与 `normal` 互斥）；若已投另一方向，须先在「我的上报」撤回原记录后才能改投。
5. **断网兜底与存量记录补领凭据**：
   - 在线请求因断网、超时或服务端故障降级为本地 `mast.db` 兜底命中时，记录无 `feedback_token`；在官方查询模式下，来电详情页提供「联网重查」入口，用户主动重查取得官方 `feedback_token` 后即可解锁「标记正常 / 上报骚扰 / 质量反馈」。
6. **统一「我的上报」管理**：沿用现有 `MyReportsScreen` 二级页（不新增底部导航项），调用 `/api/v3/community/reports/list`、`/withdraw`、`/delete`，按记录 `kind`（`spam` / `normal`）展示方向标签与对应社区生效状态，共用撤回、删除与安装身份恢复流程。上报或标记正常均不自动修改本机黑白名单或本地号码标签。

---

## 3. 来电决策优先级与并行离线兜底

### 3.1 完整决策顺序

```text
阶段 1：本机前置门禁（共享 3 秒本地预算，命中直接返回，不联网）
  1. 系统通讯录命中 → PASS 放行
  2. 本地号码白名单命中 → WHITE_LIST 放行
  3. 本地号码黑名单命中 → BLACK_LIST 拦截（遵循陌生模式未知联系人保护与 forceBlock）
  4. 明确非中国国际号码 → PASS_BUT_NOTIFY 放行
  5. 陌生来电模式（已开启时）→ 按陌生策略直接处置

阶段 2：按设置与 Backend 能力分流
  ├─ A. 已开启「禁用联网查询」（且非手动强制联网）
  │    └─ 仅查本机 mast.db（标签黑名单 → 标签白名单 → pixel_text_hub 身份放行 → 其余 INTERCEPT；未命中放行）
  ├─ B. 活动 Backend 为自建，且未声明 "baseline" capability（如 Vercel 部署或旧版自建）
  │    └─ 先查本机 mast.db；命中直接按离线规则返回，未命中再请求自建 POST /api/v2/query（失败 Fail Open）
  └─ C. 活动 Backend 为官方（POST /api/v3/query），或声明了 "baseline" capability 的新版自建（POST /api/v2/query）
       ├─ 并行启动：① 在线查询请求  ② 后台预读本机 mast.db 暂存内存（不提前返回）
       ├─ 在线成功：
       │    1. 本地归属地白名单 → 放行
       │    2. 本地归属地黑名单 → 拦截
       │    3. 本地标签黑名单（匹配响应 tag，优先于社区正常放行）→ 拦截
       │    4. source == "pixel_text_hub" → PASS_BUT_NOTIFY 放行并标记 isIdentityProfile = true
       │    5. 本地标签白名单（响应为骚扰时匹配）→ 放行
       │    6. 按服务端三重合成结论（结合客户端社区代次二次复核）返回拦截或放行
       └─ 在线失败（超时 / 断网 / 5xx / 限流 / Backend 阻塞）：
            ├─ 若后台预读的 mast.db 已命中 → 0ms 切换离线结果（标注离线兜底来源，保留事后联网重查入口）
            └─ 若 mast.db 未命中或不可用 → 维持既有 Fail Open 及精确 ResultType.NETWORK_* 错误分类
```

### 3.2 筛查预算与超时协调

- 保留用户可配置的 **1–10 秒（默认 5 秒）** 实时网络超时设置上限，不修改 `networkTimeoutMs()` 范围。
- 入站来电筛查受 `TeloCallScreeningService` 的 **4.5 秒硬预算**约束：当用户配置超时大于剩余筛查预算（如 5–10 秒）且网络在筛查截止前（预留末尾收尾窗口）仍未返回时，优先消费已并行完成的本地 `mast.db` 预读结果完成拦截/身份展示，避免已知离线骚扰号码因等待网络被降级为 `SCREENING_TIMEOUT` 漏拦。
- 渐进升级兼容：若服务端返回无标记正常结果（`is_spam == false && tag.isBlank()`），且并行预读的本地 `mast.db` 命中 `source == "pixel_text_hub"`，客户端用本地机构名称补齐 `isIdentityProfile = true` 展示。

---

## 4. 公开协议契约（官方 V3 / CR-2，冻结 V2）

### 4.1 官方在线查询 `POST /api/v3/query`

请求体（仅由客户端在 `official` Backend 下通过 `OfficialQueryV3Api` 发送；自建固定使用 `POST /api/v2/query` 的 `{ number, sources }`）：

```json
{
  "number": "9510222",
  "sources": ["sogou", "360"],
  "community_options": {
    "block_spam": false,
    "trust_normal": true
  }
}
```

响应体：

- `source == "pixel_text_hub"` 时：`is_spam = false`，`tag` 为机构名称，服务端不签发第三方 `feedback_token`（客户端将其归一为 `null`），并映射 `isIdentityProfile = true`。
- 非权威身份命中时：`feedback_token` 始终基于服务端原始 Provider 查询结论签发，不因 `community_options` 改写而污染质量反馈归因。
- `community` 对象：
  - `status`: `"active" | "inactive" | "unavailable"`（社区骚扰状态）
  - `normal_status`: `"active" | "inactive" | "unavailable"`（社区正常状态）
  - `decision`: `"none" | "block_by_spam" | "allow_by_normal"`（服务端结合 `community_options` 得出的社区采纳动作）
  - `provider_is_spam`: `boolean`（原始 Provider 骚扰结论，供客户端在开关瞬时切换/撤回失效时本地回退复核，以及判断「标记正常」资格）

自建 Backend 边界继续强制无 `officialQueryV3Api` 且清除 `feedback_token`、`feedback_token_expires_at` 与 `community`。

### 4.2 官方 V3 社区投票与管理接口

沿用固定官方管理网络栈（关闭重定向、关闭连接重试、`isOneShot = true`、15 秒超时、`Cache-Control: no-store`）：

| 方法与路径 | 请求字段 | 成功响应 |
| --- | --- | --- |
| `POST /api/v3/community/reports` | `device_id`, `feedback_token`, `kind`（`"spam"` \| `"normal"`） | `report`, `created` |
| `POST /api/v3/community/reports/list` | `device_id`, `cursor?`, `limit?` | `items`, `next_cursor` |
| `POST /api/v3/community/reports/withdraw` | `device_id`, `report_id` | `report` |
| `POST /api/v3/community/reports/delete` | `device_id`, `report_id` | `status: "deleted"` |

`report` 字段：

- `kind`: `"spam" | "normal"`；未知值按未知类型只读保守展示。
- `community_normal_status`: `"active" | "inactive" | "unavailable"`；缺失时按 `"unknown"` / `"unavailable"` 处理。

新增稳定业务错误码（在 CR-1 错误码基础上补充）：

| HTTP / code | 客户端行为 |
| --- | --- |
| 409 `REPORT_TARGET_NOT_SPAM` | 提示该号码当前未被识别为骚扰，无需标记为正常 |
| 409 `REPORT_DIRECTION_CONFLICT` | 提示当前设备已将该号码标记为另一方向，引导前往「我的上报」先撤回原记录 |

限流冷却将 `submit_normal` 与 `submit` 独立维护，互不阻塞列表、撤回与删除。

### 4.3 自建服务能力标识（维持 `api_version = 2`）

`GET /api/selfhost/v1/info` 的 `capabilities` 数组支持可选 `"baseline"` 标识：

- `VerifiedSelfHostedConfig.capabilities` 已持久化该列表；`QueryBackendSnapshot` 派生布尔属性 `serverBaselineSupported`。
- 包含 `"baseline"`：表示自建实例已在服务端启用官方基线库并支持短号与 `pixel_text_hub` 身份记录，客户端走阶段 2 分支 C（在线优先请求 `POST /api/v2/query` + 手机 `mast.db` 并行兜底）。
- 不包含 `"baseline"`（如 Vercel 无状态部署或旧版自建）：客户端走阶段 2 分支 B（先查手机 `mast.db`，未命中再请求自建 `POST /api/v2/query`），无需强制旧自建实例立即升级。

---

## 5. 客户端分层与存储改动范围

- `data/preferences/CommunityReportPreferences`：新增 `trustNormalEnabled: StateFlow<Boolean>`（默认 `false`）。
- `data/remote/QueryApi`、`data/query/QueryBackend`、`QueryBackendProvider`、`CommunityQueryMetadata`：
  - 分离自建纯 v2 `QueryApi`（`POST /api/v2/query`）与官方专用 `OfficialQueryV3Api`（`POST /api/v3/query`），由 `QueryBackendSnapshot` 构造期强校验隔离；
  - `QueryBackendSnapshot` 暴露 `serverBaselineSupported`，并将空字符串 `feedback_token` 归一为 `null`；
  - 解析 `normal_status`、`decision`、`provider_is_spam`，并在 `QueryReuseKey` 中纳入 `(blockSpam, trustNormal)`，保证 60 秒查询复用窗口内切换任一社区开关立即隔离旧缓存；
  - `currentCommunityResult()` 同时覆盖“撤回/关开关取消 `block_by_spam`”与“撤回/关开关恢复原始 `provider_is_spam` 拦截”。
- `data/repository/SpamNumberRepository` & `service/TeloCallScreeningService`：
  - 实现阶段 2 三分支路由、并行预读本地 `mast.db` 兜底及筛查预算截止前的离线备胎切换；
  - 放行类社区结果（`allow_by_normal`）展示原识别标签 + 社区正常提示，不覆盖本地号码标签或联系人名称。
- `data/remote/OfficialCommunityReportApi`、`CommunityReportRepository`、`viewmodel/CallReportViewModel`：
  - 全部指向 `/api/v3/community/reports*`，通过 `kind` 提交骚扰或正常投票，核对绑定号码；
  - 区分记录可执行的社区动作（可上报骚扰 / 可标记正常 / 需先联网重查获取官方凭据 / 不可用原因）。
- `AppDatabase` / `BlockedCall`（`MIGRATION_12_13`）：
  - 新增可空/默认值列保存 `communityNormalStatus`、`communityDecision`、`providerIsSpam`、`offlineFallbackApplied` 及上报方向状态，兼容历史记录读取；
  - 手动备份（v8）仅纳入非敏感历史展示快照（社区正常展示状态与离线兜底标记），继续排除 `device_id`、`feedbackToken`、`feedbackPhone`、到期时间及消费状态。
- `ui/`（`CallDetailContent`、`CommunityReportSection`、`MyReportsScreen`、`InterceptBehaviorPreferences`）与长期文档：同步交互文案与在线优先 + 离线兜底说明。

---

## 6. 发布顺序与验证标准

### 6.1 推荐多端发布顺序

1. **升级 `pixel-telo-mast-selfhost`**：发布修复 `<7` 位短号校验、`baseline` 中 `pixel_text_hub` 非骚扰身份映射及声明 `"baseline"` capability 的新版本（维持 `api_version = 2`，旧版通过客户端分支 B 保持兼容）。
2. **升级官方 `pixel-telo-mast` 与 `pixel-admin`**：上线数据库迁移 `000015`、冻结既有 `/api/v2/*` 接口不变、上线 `POST /api/v3/query` 与 `/api/v3/community/reports*` 及管理端正常票治理（旧版 App 继续走冻结的 `/api/v2/*` 零影响）。
3. **发布新版 `PixelTelo` App**：官方流量切换至 `/api/v3/*`，启用在线优先 + 并行离线兜底、社区「标记正常」及设置开关。

### 6.2 客户端验证要求

按 [AGENTS.md](../../AGENTS.md) 执行 `./gradlew :app:assembleDebug`（Windows 使用 `.\gradlew.bat`）与受影响的 `lint`，并在设备场景核对：

1. 通讯录、本地号码黑白名单、国际号码门禁、陌生模式、本地归属地与标签黑白名单优先级高于社区正常/骚扰。
2. 默认状态下两个社区开关均为关闭；开启 `trust_normal` 后，官方在线命中“第三方骚扰 + 社区正常生效”时放行并展示提示，关闭后立即恢复拦截（含 60 秒查询复用窗口内切换）。
3. 官方在线命中骚扰记录自带 `feedback_token`，可直接提交「标记正常」；未标骚扰记录仅提供「上报骚扰」；命中 `pixel_text_hub` 权威身份记录不签发 `feedback_token`；同设备对同号码双向提交正确提示冲突，撤回后可改投且立即失效本地查询复用与刷新 Directory。
4. 断网、超时及超过筛查预算前的弱网场景能 0ms 切换并行预读的本地 `mast.db` 兜底（已知骚扰不漏拦，`pixel_text_hub` 正常展示）；网络恢复后点击「联网重查」可写回官方 `feedback_token` 并解锁「标记正常」。
5. 开启「禁用联网查询」完全不发起网络请求；自建服务无 `"baseline"` capability（如 Vercel / 旧版）先查本机 `mast.db`，有 `"baseline"` capability 走在线优先 + 本地兜底（均请求自建 `POST /api/v2/query`），且均不向官方发送号码或 `community_options`。
6. Pixel 真机确认 `TeloDirectoryProvider` 标签组合展示与缓存刷新；检查日志、HTTP 请求与备份文件不泄露 `device_id`、`feedback_token` 或完整号码。
