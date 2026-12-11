# 验收报告 — 048 工具审计入库前的参数最小化

**Feature**: `048-audit-argument-minimization`

**Date**: 2026-12-11

**Branch**: `wychmod/spec-048`

**Input**: [阶段一待办 §6.4 运维面配齐](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#64-运维面配齐)
未勾项「在工具审计入库前最小化参数」。

---

## 1. 结论

**通过。** 三件事都落到了可自动化的证据上：

| 判据 | 结果 |
| --- | --- |
| 假 token 在 DB `tool_invocations.input_json` 里不出现 | ✅ `ToolInvocationArgumentMinimizationTest` + `AuditArgumentMinimizationIT` |
| 假 token 在审批摘要 / 挂起载荷里不出现 | ✅ `AuditArgumentMinimizationIT`（真 `ToolExecutor` + 真 `FileTargetVersionResolver`） |
| 假 token 在查询响应里不出现 | ✅ `AuditArgumentMinimizationIT`（真 HTTP：`/sessions/{id}/audit` 与 `/audit/traces/{traceId}`） |
| 仍可按 `runId` / `toolCallId` 关联 | ✅ 两条关联维度各断言一次 |
| `paramsHash` 与 022 审批口径同值 | ✅ 断言等于 `CompositeTargetVersionResolver.paramsHash` 的返回值 |
| 未知工具不原样落库 | ✅ `ToolAuditArgumentMinimizerTest.unknownToolKeepsKeysOnly` |
| 零新增 Flyway 迁移 | ✅ `git status` 无 `db/migration/**` 变更 |
| 全量门禁绿 | ✅ Surefire 1762（0 失败 / skipped 1）+ Failsafe 8（0 失败），10/10 模块 SUCCESS |

---

## 2. 落点（类名 + 方法）

| 位置 | 内容 |
| --- | --- |
| `sableos-core/.../security/ToolAuditArgumentMinimizer.java`（新增） | 白名单 `RULES` + `minimize(toolName, rawArgumentsJson)` + `isMinimized(inputJson)`；`paramsHash` 复用 `CompositeTargetVersionResolver.paramsHash` |
| `sableos-storage/.../JpaToolInvocationAuditor.java` | `save(...)` 在 `setInputJson` 前调 `minimizer.minimize(...)`；新增 2 参构造 + `withSanitizer(...)` 静态工厂 |
| `sableos-boot/.../react/ReactConfiguration.java` | `toolInvocationAuditor` bean 用 `ObjectProvider<SensitiveDataSanitizer>` 取全容器唯一的脱敏器（storage 模块测试上下文没有该 bean 时退回默认） |
| `sableos-core/.../run/RunAuditReader.java` | `ToolInvocationAuditRecord` 追加 `inputMinimized` / `inputSummary`，保留 12 参兼容构造 |
| `sableos-storage/.../JpaRunAuditReader.java` · `JpaSessionAuditReader.java` | 读到行时按 `isMinimized(...)` 判定（要求 `minimized` + `paramsHash` + `operation` 三键齐全，防止历史行伪造出单键 `minimized:true` 导致原始入参被当摘要回显），`inputSummary` 只在已最小化行回填且再过一次脱敏 |
| `sableos-web/.../api/dto/ToolInvocationAuditView.java` | 追加两字段，保留 10 参兼容构造 |
| `sableos-web/.../api/{AuditQueryApiController,RunApiController,WorkOrderApiController}.java` | 三个映射器补两参 |
| `sableos-web/src/main/frontend/src/types/api.ts` | TS 接口同步（页面零改动） |

## 3. 命令与结果

```bash
mvn spotless:apply
mvn -q -B verify -Dowasp.skip=true
```

见第 7 节（本报告写入时的实测结果）。

## 4. 最小化输出形状

落库的 `input_json` 固定为：

```json
{
  "toolName": "edit_file",
  "paramsHash": "<64 位小写 hex，与 022 同值>",
  "operation": "replace",
  "path": "/ws/app.properties",
  "newStringChars": 15,
  "redactedKeys": ["oldString"],
  "minimized": true
}
```

- `operation` 是语义化动作名；`paramsHash` 恒按**原文**算（审批同源）。
- 计数摘要（`contentChars` / `editCount` / `argumentCount` / `bodyChars`）代替正文。
- 凭据类键（白名单内或外）只记键名，值连同长度都不落库。
- 未登记工具：`operation=unknown` + `argumentKeys`（键名清单，逐个脱敏），**零值**。
- 非法 JSON：`operation=unparsed` + 原文哈希，**不落原文**。
- `input_json` 为 `null` 的审计行保持 `null`。

## 5. 白名单（可枚举）

完整表见 [plan.md 的「白名单表」](./plan.md#白名单表可枚据代码内维护)。摘要：

- **隐藏正文**：`write_file.content`、`edit_file.oldString/newString`、`multi_edit.edits[*]`、
  `http_post.body`、`notify/save_memory.content`、`ask_user.question`、`todo_write.todos[*]`、
  `delegate_task.taskTitle/taskPrompt`、`team_task_create.title/description`、`team_task_update.blockedReason`。
- **保留目标**：`path`、`url`（去 query）、`executable`、`channel`、`skillName`、`refId`、`workOrderId`、
  `scopeId`、`taskId` 等。
- **保留摘要**：`arguments`（argv 逐项脱敏）、`contentChars`、`editCount`、`todoCount`、`argumentCount` 等。
- **显式例外**：`file_change_rollback` 的 `{runId, changeId}` 原样保留（回退对账唯一键，不是模型入参）。

## 6. 下游兼容性核对

| 下游 | 结论 |
| --- | --- |
| `RunSummary`（035 五项计数） | 零影响——不读 `input_json` |
| 管理台审计页（`AuditPage.vue`） | 加字段不破坏；表格不渲染新字段；TS 类型已同步 |
| 025 未覆盖变更探测（`JpaUncoveredChangeDetector`） | 零影响——只读 `tool_name` / `tool_call_id` |
| 025 回退（`file_change_rollback`） | 零影响——`input_json` 由显式规则原样保留 |
| 022 回写 `executionToolInvocationId` | 零影响——主键与查询路径未变 |
| 023 工单下钻（`WorkOrderApiController`） | 只多两个字段 |
| 030 试跑报告（`PreflightReportAssembler`） | 零影响——不读 `input_json` |
| 018 运行审计（`/api/v1/runs/{runId}`） | 只多两个字段 |
| 019 结果引用 / 020 消息契约 | 零影响——与 `tool_invocations.input_json` 无关 |

### 既有测试改动（逐个列出，避免被误读为放宽断言）

| 文件 | 改动 | 理由 |
| --- | --- | --- |
| `sableos-storage/.../ToolInvocationRepositoryTest.java` | `getInputJson()` 从「等于 `{"city":"bj"}`」改为「含 `minimized:true` / `paramsHash`」且「不含 `bj`」 | 原断言钉的是「原文进出」，正是本规格要消除的行为；新断言钉对账字段**并显式断言原文消失** |
| `sableos-core/.../ToolExecutorTest.java` | **零改动** | 最小化在 storage 落库时发生，mock auditor 收到的仍是原始入参 |
| `sableos-core/.../ToolExecutorApprovalTest.java` | **零改动** | 「审计至少一条失败」断言不依赖 `input_json` 内容 |

## 7. 用例数与门禁结果

### 新增用例

| 类 | 模块 | 条数 | 覆盖 |
| --- | --- | --- | --- |
| `ToolAuditArgumentMinimizerTest` | core | 18 | 白名单逐工具、计数摘要、凭据键、argv 脱敏、URL 去 query、未知工具、非法 JSON、null/空白、完整性（全部内置工具已登记）、`isMinimized`/`hasExplicitRule` |
| `ToolInvocationArgumentMinimizationTest` | storage | 7 | 真 SQLite + 真 Flyway：write_file / edit_file / multi_edit / rollback / null 入参 / 历史行不回显 / 历史行伪造 `minimized:true` 仍判未最小化 |
| `AuditArgumentMinimizationIT` | boot | 2 | 整机 + 真端口：write_file / edit_file 三处一致（审批摘要 / DB / 查询响应）+ runId / toolCallId 对账 |

**新增合计 27 条。** 另有 1 条既有用例被收紧（`ToolInvocationRepositoryTest`，见第 6 节）。

### 门禁

```text
$ mvn spotless:apply
$ mvn -q -B verify -Dowasp.skip=true
BUILD SUCCESS
Reactor: 10/10 模块 SUCCESS（core / provider / tool / storage / memory / channel-cli / web / cli / boot）
```

| 指标 | 实测 | 说明 |
| --- | --- | --- |
| Surefire | **1762** 项，0 失败、0 错误、skipped 1 | skipped 1 是 `ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue` |
| Failsafe | **8** 项，0 失败、0 错误 | 与基线一致 |
| 口径 | `python` 汇总 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性（不读 `.txt`） | `@Nested` 全量计入 |
| 本分支基线（去掉本规格新增的 27 条） | **1735** | 见下方说明 |
| 本规格新增 | **+27** | 18 + 7 + 2 |

> **基线口径差异（已核实，非本规格引起）**：`AGENTS.md` §5.3 与任务书写的是「Surefire 1683」，
> 但 `wychmod/spec-048` 这个分支上、**本规格改动之前**的实测值已是 **1735**（042 的 1695 与 046 的 1709
> 之后又叠加了 041 / 042 / 046 之外的其他用例）。因此本报告用「分支基线 1735」作为对照，而 1762 ≥ 1683
> 的任务要求同样成立。差异原因属于文档口径滞后，已在此记录，未改动 `AGENTS.md`（归协调者）。

## 8. 已知遗留与差异

1. **`paramsHash` 每行重算一次**：审计侧不能复用运行期审批时算过的对象（落库内容必须自洽），所以每次写入多做一次
   SHA-256 + 一次规范 JSON 序列化。与既有 `summarizeArguments` 同量级，不引入 IO。若未来成为热点，可在
   `ToolCallRequest` 上缓存，但那是另一个议题。
2. **白名单需随新工具同步扩展**：未登记的工具有安全不可退化的默认（只留键名），但摘要不可读。
   `ToolAuditArgumentMinimizerTest.allBuiltinToolsHaveExplicitRules` 会在新增内置工具时失败，提醒登记。
3. **历史明文不回填**：这是待办未要求的范围（且会破坏审计不可变性），本规格只保证「新写入的最小化、历史行
   不经新增字段被引出来」。若需要清理历史数据，应单独立项。
4. **产物库里的 `static/admin/**` 未变**：本次只改前端**类型**（无页面逻辑），重建后与 HEAD 逐字节一致，
   因此没有提交产物变更（已用 `sha256sum` 对比确认）。
5. **待协调者更新**：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.4 的勾选与 `AGENTS.md` §10 由协调者统一更新，
   本任务未改这两处（避免并行分支冲突）。
