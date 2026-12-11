# 功能规格 — 工具审计入库前的参数最小化

**Feature**: `048-audit-argument-minimization`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 §6.4 运维面配齐](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#64-运维面配齐) 的未勾项「在工具审计入库前最小化参数」。

## 背景与目标

`tool_invocations.input_json` 目前是**模型入参原文**：`ToolExecutor.audit(...)` 把 `call.argumentsJson()` 原样交给
`ToolInvocationAuditor`，`JpaToolInvocationAuditor.save` 直接 `invocation.setInputJson(inputJson)` 落库。
后果是 `write_file.content`、`edit_file.oldString/newString`、`multi_edit.edits[*]` 的文件正文与替换文本，
以及 `http_post.body` / `notify.content` 里的凭据原值，全部以明文进了审计表；而 `SensitiveDataSanitizer`
只在**事件摘要**（`TOOL_STARTED.argumentPreview`）里用过，从未作用于入库路径。

审批一侧（022 `/ 042`）已有 `ResolvedTarget.paramsSummary`（脱敏摘要）与 `paramsHash`（规范化参数指纹），
但那是**另一条路径**：审批摘要不落 `tool_invocations.input_json`，两条路径的脱敏口径也可能漂移。

本规格交付：**入库前按工具做字段级最小化**（可枚举白名单，不靠启发式），落库内容只保留「对账必需的
目标路径 + 参数指纹 + 操作摘要」，文件正文 / 替换文本 / 凭据原值一律不入库；并让**审批摘要、DB 审计、
查询响应三处**对同一假 token 都不出现原值。

改动只发生在**写入路径与查询投影**，`input_json` 列的语义从「入参原文」收紧为「最小化后的参数摘要 JSON」，
表结构不动（**零新增 Flyway 迁移**），历史行不回填、不改写。

## User Scenarios & Testing

### 用户故事 1 — 审计表里不再出现文件正文与凭据（P1）

作为安全负责人，我需要 `tool_invocations` 这张表即使被整表导出，也不含任何文件正文、替换文本或凭据原值。

**优先级依据** 审计表是「私有可审计」定位的落点（宪章 VI），它本身成为泄露面是最严重的一类缺陷；
且这是本待办的字面要求，其余两条依赖它。

**独立验收** 用假 token `sk-test-SECRET-123` 跑一条 `write_file` 与一条 `edit_file`，直接读库断言。

#### 验收场景（US1）

1. 给定 `write_file`，参数为 `{"path": "...", "content": "<含 sk-test-SECRET-123 的正文>"}`，当调用完成，
   DB 该行 `input_json` 不含 `sk-test-SECRET-123`、也不含正文任何非路径片段，但含 `path` 与 64 位 `paramsHash`。（FR-001 ~ FR-004）
2. 给定 `edit_file`，参数含 `oldString` / `newString`（其中带假 token），当调用完成，DB `input_json`
   不含两段文本、不含 token，仍含 `path` 与 `paramsHash`。（FR-005）
3. 给定 `multi_edit`，`edits` 数组含多条 `oldString` / `newString`，当调用完成，`input_json` 不含任何一条的正文字面，
   但保留条数与 `path`。（FR-006）
4. 给定**未登记**的工具名（未知工具），当调用完成，`input_json` 只含保守白名单字段（工具名 / 指纹 / 键名清单），
   **绝不**原样落库。（FR-008）
5. 凭据类键（`token` / `apiKey` / `password` / `authorization` / `cookie` 等）无论出现在哪个工具的入参里，
   入库值都是 `[REDACTED]`，复用既有 `SensitiveDataSanitizer` 的规则集合。（FR-007）

### 用户故事 2 — 审计仍能对账（P2）

作为运维人员，我不能因为最小化而丢掉「这次调用改了哪个文件、参数是否与审批一致、属于哪次运行」。

**优先级依据** 最小化的反面风险是审计失去对账价值；本故事把「最小化后可对账」变成可断言的约束。

**独立验收** 同一批用例里按 `runId` / `toolCallId` 回查，并对 `paramsHash` 与 022 审批口径做同值比对。

#### 验收场景

1. 给定一次工具调用，当按 `runId` 查询，能取到该行；按 `toolCallId` 也能取到同一行。（FR-009）
2. 给定同一 `(toolName, argumentsJson)`，入库的 `paramsHash` 与 022 `ResolvedTarget.paramsHash` **同值**
   （同一个 `CompositeTargetVersionResolver.paramsHash` 实现）。（FR-010）
3. 给定文件写类工具，入库内容含目标路径（逻辑路径或规范化实路径至少一项），足以定位「改了哪个文件」。（FR-002）
4. 给定一次批准后执行的调用，`tool_invocations.id` 仍能回写 022 交互行（`executionToolInvocationId`）。（FR-011）

### 用户故事 3 — 查询响应也不回显原文（P3）

作为管理台使用者，我通过审计查询接口看到的工具调用摘要，与库里的最小化形态一致；若接口新增字段，也必须已最小化。

**优先级依据** 查询响应当前确实**不暴露** `input_json`（`ToolInvocationAuditView` 无该字段），所以本故事是
防回归 + 补一个显式的「已最小化」标记，优先级低于前两条。

**独立验收** 打真实 HTTP 查询端点，断言响应体不含假 token 原值。

#### 验收场景（US3）

1. 给定已落库的最小化审计行，当 `GET /api/v1/sessions/{id}/audit` 与 `GET /api/v1/audit/traces/{traceId}` 返回，
   响应体不含假 token 原值。（FR-012）
2. 同一响应里的工具项带 `inputMinimized=true` 与 `inputSummary`（只含目标路径 / 指纹 / 计数），
   历史行则是 `inputMinimized=false` + `inputSummary=null`，使调用方知道入参语义已变。（FR-013）
3. 按 `runId` 的审计视图（`/api/v1/runs/{runId}`）与 023 工单下钻同样不含原值。（FR-012）

## Requirements

### 功能需求

#### 最小化（写入侧）

- **FR-001** 写 `tool_invocations.input_json` 之前必须做字段级最小化，规则是**可枚举白名单**（工具 → 允许保留的字段集），
  不得使用「删掉看起来像正文的字段」这类启发式。
- **FR-002** 白名单必须为每个工具保留对账所需的：目标路径（`path` / `url` / `executable` / `channel` 等目标类字段）、
  参数指纹、操作摘要（行数、条目数、argv 摘要等）。
- **FR-003** 入库 JSON 必须带 `paramsHash`（64 位小写十六进制），算法与 022 `CompositeTargetVersionResolver.paramsHash` 完全同一实现。
- **FR-004** 入库 JSON 不得包含 `write_file.content` 的正文。
- **FR-005** 入库 JSON 不得包含 `edit_file.oldString` / `edit_file.newString`。
- **FR-006** 入库 JSON 不得包含 `multi_edit.edits[*].oldString` / `.newString`；可保留 `edits` 条数与 `replaceAll` 摘要。
- **FR-007** 任何工具入参中的凭据类键（`token` / `apiKey` / `api_key` / `secret` / `password` / `passwd` /
  `authorization` / `cookie` / `credential` / `private_key` / `access_key` / `bearer`）**绝不以原值入库**：
  它们不出现在保留字段里，只在 `redactedKeys` 键名清单中出现（即显式的「此处有一个凭据键，值已 `[REDACTED]`」）；
  白名单内的字符串值还要再过一遍 `SensitiveDataSanitizer`，以覆盖「正文被写进 path」「token 被塞进 content」
  这类把秘密放在非凭据键上的情形。
- **FR-008** 未登记工具必须走**保守默认**：只保留工具名、`paramsHash`、顶层键名清单（`argumentKeys`），
  不含任何值——不能因为不认识就原样落库。
- **FR-009** 最小化后仍必须可按 `runId` 与 `toolCallId` 关联（这两列不参与最小化）。
- **FR-010** `paramsHash` 必须与 022 审批口径同值；最小化不得改变指纹输入（指纹始终按**原始** `argumentsJson` 计算）。
- **FR-011** `tool_invocations.id` 仍可回写 022 交互行（`executionToolInvocationId`），回写路径零改动。
- **FR-014** 最小化必须对**所有**审计写入路径生效：`ToolExecutor` 的实际执行 / 未执行 / 拒绝 / 批准后执行，
  以及回退审计（`file_change_rollback`）。实现点放在审计写入的**收口处**（storage 的
  `JpaToolInvocationAuditor.save`），不是逐个调用方各贴一遍。
- **FR-015** 非工具入参的既有审计行必须保持可得：回退审计的 `{runId, changeId}` 经显式白名单规则原样保留
  （它不含凭据，且是回退对账的唯一键）；`inputJson` 为 `null` 的行（授权拒绝快捷命令、恢复期 SKIPPED）
  保持 `null`，不被补成 `{}` 或摘要对象。

#### 查询侧

- **FR-012** 查询响应不得包含入参原文。工具审计视图**只**在行已最小化时回显最小化摘要（目标路径 + 指纹 +
  操作摘要），历史原始行一律不回显任何入参内容。
- **FR-013** 查询响应必须能区分「已最小化的入参」与「历史原始入参」——给工具审计视图加
  `inputMinimized` 布尔与 `inputSummary`（仅最小化行非空）。历史行 `inputMinimized=false`、`inputSummary=null`，
  不谎称已处理，也不借机把旧明文暴露出来。

#### 兼容与结构

- **FR-016** 不新增 Flyway 迁移；`input_json` 列定义不动，只改写入内容。
- **FR-017** 历史行不迁移、不回填、不改写；查询侧对历史行的呈现与今天一致（只是多了标记字段）。
- **FR-018** 不改变 `ToolInvocationAuditor` 的既有方法签名语义（`inputJson` 参数仍表示「该次调用的入参」，
  最小化发生在落库实现内部，或由 core 侧一个显式的最小化器在交给 auditor 之前完成——见 Clarifications）。

### 关键实体

- **最小化参数视图**（不新增表）：`toolName` + `paramsHash` + 保留字段（目标路径 / 计数 / 摘要）+ 被隐藏的键名清单。
- **白名单规则表**（代码内枚举）：`Map<toolName, Set<保留字段>>`，未知工具用 `DEFAULT_UNKNOWN` 规则。
- **审计视图标记**：`ToolInvocationAuditView` 追加的布尔 / 枚举字段，表示该行是否已最小化。

## Success Criteria

- **SC-001** 假 token `sk-test-SECRET-123` 出现在 `write_file.content` / `edit_file.newString` / `manage` 类工具的参数里，
  DB `tool_invocations.input_json` 三处均不含原值。
- **SC-002** 同一批用例里，审批 `paramsSummary`、DB 审计 `input_json`、查询 API 响应**三处**都不含假 token 原值。
- **SC-003** 最小化后的行仍可按 `runId` / `toolCallId` 查回，`paramsHash` 与审批口径同值。
- **SC-004** 未知工具名零原样落库（保守默认）。
- **SC-005** `mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire 测试数 ≥ 基线 1683。
- **SC-006** 零新增 Flyway 迁移、零新增第三方依赖、零新增配置键。

## Clarifications

> 按 `/speckit-clarify` 的思路就地澄清，不阻塞实施。

- **Q：最小化放在哪一层？** core 的 `ToolExecutor` 还是 storage 的 `JpaToolInvocationAuditor`？
  **A：放在 storage 的 `JpaToolInvocationAuditor.save`（落库前最后一道），规则实现在 core 的
  `com.sableos.core.security.ToolAuditArgumentMinimizer`。** 理由：① 「写入路径唯一收口」是待办的字面要求
  （「审计入库前」），storage 的 `save` 是唯一真正写库的点，放在这里不存在漏路径；② 规则本体与
  `SensitiveDataSanitizer` / `CompositeTargetVersionResolver` 同在 core，storage 已依赖 core，方向合法
  （反向依赖才违规）；③ 回退审计的 `{runId, changeId}` 与 `null` 入参在 core 侧已有显式白名单规则
  （`file_change_rollback` → 保留 `runId`/`changeId`），不需要调用方各自判断。
- **Q：2 参 `ToolExecutionAttributes` 等等——为什么不在 `ToolExecutor` 里替换 `inputJson`？** **A：那会漏掉路径。**
  `ToolInvocationFileChangeAuditSink`、`ToolInvocationEvidence`、`CliChannel.recordDeniedShortcut` 三条
  都不经过 `ToolExecutor.audit(...)`，逐个补就是"今天全，明天漏"；收口到 storage `save` 一次覆盖四条。
- **Q：能不能只做「兜底脱敏」而不做白名单？** **A：不能。** 兜底脱敏只挡凭据，挡不住文件正文
  （正文本身不含 token 时规则识别不了）；而正文是待办点名的首要隐藏对象。本规格两层都做：
  白名单决定"什么能留"，`SensitiveDataSanitizer` 决定"留下的东西是否还需再擦一遍"。
- **Q：未知工具怎么办？** **A：只保留 `toolName` / `paramsHash` / `argumentKeys`（键名，不含值）。** 键名本身也可能
  携带秘密（例如 `sk-test-SECRET-123: value` 这种键名），所以键名也过一遍 `SensitiveDataSanitizer`。
- **Q：`ToolInvocationAuditor` 的接口签名要改吗？** **A：不改。** `inputJson` 参数语义仍是「该次调用的入参」，
  最小化是写入实现的内部行为。这样所有实现（含测试桩）零改动，`ToolExecutorApprovalTest` 的断言不受影响。
- **Q：`paramsHash` 算的是原文还是最小化后的内容？** **A：原文。** 审批侧绑定的是模型给出的原始入参，
  指纹必须与审批同源，否则「审批参数 == 审计参数」这条对账就不成立（FR-010）。
- **Q：`multi_edit` 的 `edits` 保留什么？** **A：`edits` 条数与每条的 `replaceAll` 布尔值**，不保留任何文本。
  条数足以对账「改了几处」，文本是正文。
  **049 / N-5 补齐**：实现初版只落了 `editCount`，与本澄清不符；现补 `replaceAllFlags`（布尔数组，无正文）。
  非布尔取值一律折 `false`（与工具侧 `Boolean.TRUE.equals(edit.replaceAll())` 同口径），原值不透传——
  否则 `replaceAll: "<正文>"` 这种模型乱填会把正文从标志位漏进审计。
- **Q：`shell` 的 argv 算不算敏感？** **A：保留，但先脱敏。** argv 是操作摘要（待办原文点名「命令 argv 摘要」），
  同时 argv 是最常见的凭据泄漏载体（`--token=…`），所以经 `SensitiveDataSanitizer` 后再入库；超长按既有上限截断。
- **Q：查询响应要不要把最小化后的 `input` 回显出来？** **A：要，但只回显最小化形态。** 待办原文要求
  「查询响应若当前暴露 `inputJson`，改为暴露最小化后的形态（或明确返回「已最小化」标记）」。当前
  `ToolInvocationAuditView` **不**暴露 `inputJson`，所以两条都做：加 `inputMinimized` 标记 + 在
  `inputSummary` 里回显最小化 JSON（只含目标路径 / 指纹 / 计数摘要）。历史原始行不回显（`inputSummary=null`），
  避免借新增字段把旧明文引出来。
- **Q：历史行怎么办？** **A：不迁移、不回填。** 标记字段按行内容判定：本次改动后写入的行带
  `"minimized": true` 标记（见 plan 的数据形状），历史行没有该键，视图标记为 `false`。**不用时间戳或行号猜**。
  判定要求「`minimized:true` + 非空 `paramsHash` + 非空 `operation`」三键齐全：历史行的内容就是模型原始入参，
  模型完全可能给出 `{"minimized": true}`，只看单键会让读取侧把原始入参当成摘要回显（fail-open）。
  **049 / N-6（边界说明）**：这三键**只是把门槛抬高，不是完整性校验**。三键都来自模型原始入参的同一次最小化输出，
  没有 MAC、没有服务端版本签名，也没有「这一行确实由本进程写过」的密码学证据——它能挡住「历史明文行恰好长得像摘要」
  的误判，**挡不住有写库权限的一方伪造一行三键齐全的摘要**。要真正回答「这行没被篡改」需要签名链或 append-only
  外部账本，属扩展阶段，本规格不引入。
- **Q：最小化规则会不会漏掉未来新增的工具？** **A：不会漏成明文。** 未登记工具走 `DEFAULT_UNKNOWN`（只留键名），
  这是 fail-closed 方向的默认；新工具要增加可见摘要必须显式登记白名单，写入 spec / plan 的同一张表。

## Assumptions

- 白名单字段集在代码里维护（`ToolArgumentMinimizer` 内的不可变 `Map`），不引入配置键——规则属于安全不变量，
  不该被运行时配置放宽（FR-013 的标记也不由配置控制）。
- 最小化只影响**入库内容**；工具执行仍拿到完整原始参数（`executePipeline` 的 `input` 解析路径零改动）。
- 审批摘要（`paramsSummary`）已经过 `SensitiveDataSanitizer`（022 / 042），本规格不改它的生成逻辑，只补
  「用假 token 验证它不含原值」的用例。
- `SensitiveDataSanitizer` 的凭据规则集合已覆盖 `sk-…` / Bearer / 私钥块 / `token|password|api_key` 键值形态，
  本规格复用，不新增正则。
- 查询侧不改分页与授权（018 `AccessAuthorizer`），只改投影。

## 范围之外

- 不清理历史已落库的明文（需要单独的数据订正任务，且会破坏审计不可变性）。
- 不加密 `result_json`（工具结果的最小化是独立议题，不在本待办内）。
- 不改 `llm_calls` 表。
- **不覆盖 `run_interactions.prompt_payload_json`（049 / N-4）**：最小化的范围只是
  `tool_invocations.input_json`。042 的 `diffPreview` 有意选在交互载荷里，**含文件变更行**；它已脱敏但不保证不含业务数据。
  两者口径不同，是有意取舍，不是遗漏——详见 [042 的范围之外](../042-approval-evidence-and-diff-preview/spec.md)。
- 不做前端页面改动（查询响应只加一个标记字段，管理台不需要为此改版；若前端 TS 类型需要补字段，随构建产物一起入库）。
- 不改 022 判定顺序、不改 `paramsSummary` 的生成口径。
