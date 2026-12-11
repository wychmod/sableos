# Tasks — 工具审计入库前的参数最小化（048-audit-argument-minimization）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-018 拆分。三个用户故事共享同一个规则类与同一个落库收口，
> 因此串行推进：US1（入库最小化）→ US2（可对账）→ US3（查询投影）。
> 每步结束都能单独跑 `mvn -B -pl sableos-core,sableos-storage test -Dtest='ToolAudit*'`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`ToolExecutor.audit(...)` 传 `call.argumentsJson()`、`JpaToolInvocationAuditor.save`
      直接 `setInputJson`、`ToolInvocationAuditView` **不含** `inputJson`、`RunAuditReader.ToolInvocationAuditRecord`
      12 字段、四个审计写入来源（`ToolExecutor` / `ToolInvocationFileChangeAuditSink` /
      `ToolInvocationEvidence` / `CliChannel`）、`CompositeTargetVersionResolver.paramsHash` 是 022 唯一实现。
      确认**无新增 Flyway 迁移**。

## 2. US1 — 入库前按工具白名单最小化（P1，FR-001 ~ FR-008、FR-014 ~ FR-016）

- [x] T002 [US1] 新增 `com.sableos.core.security.ToolAuditArgumentMinimizer`：
      `minimize(String toolName, String rawArgumentsJson)` 返回最小化 JSON；`null` 入参返回 `null`。
      固定输出键序：`toolName` / `paramsHash` / 保留字段 / 计数 / `redactedKeys` / `minimized`。
- [x] T003 [US1] 白名单表（不可变 `Map<String, Rule>`）覆盖 spec「白名单表」列出的全部工具；
      `DEFAULT_UNKNOWN` 只留 `toolName` / `paramsHash` / `argumentKeys`（键名过脱敏）。
      **`file_change_rollback` 走显式「保留 `runId` / `changeId`」规则**，不落默认分支。
- [x] T004 [US1] `paramsHash` 复用 `CompositeTargetVersionResolver.paramsHash(toolName, raw)`，
      **始终按原文计算**；非法 JSON 落 `operation=unparsed` + 原文哈希，不落原文。
- [x] T005 [US1] 保留字段的字符串值再经 `SensitiveDataSanitizer.sanitize(...)`；
      凭据类键（`token` / `apiKey` / `password` / `authorization` / `cookie` 等）不进保留集合，
      只出现在 `redactedKeys` 里。
- [x] T006 [US1] `JpaToolInvocationAuditor.save` 在 `setInputJson` 之前调用最小化器；
      `inputJson == null` 保持 `null`（FR-015）。
- [x] T007 [US1] 测试 `ToolAuditArgumentMinimizerTest`：逐工具断言保留字段与隐藏字段、
      未知工具保守默认、`sk-test-SECRET-123` 三类载体（content / newString / path）、非法 JSON、`null` 入参、
      全部内置工具都有显式规则（防漏登记）。

## 3. US2 — 最小化后仍可对账（P2，FR-009 ~ FR-011）

- [x] T008 [US2] 测试 `ToolInvocationArgumentMinimizationTest`（真 SQLite + 真 Flyway）：
      `write_file` 与 `edit_file` 各一条，假 token `sk-test-SECRET-123` 在 content / newString 里；
      断言 DB `input_json` 不含原值、含 `path` 与 `paramsHash`、含 `minimized=true`；
      断言可按 `runId` 与 `toolCallId` 查回；断言 `paramsHash` 与 `CompositeTargetVersionResolver.paramsHash` 同值。
- [x] T009 [US2] 同一测试补：`multi_edit` 多条 edits 不落正文但保留 `editCount`；
      `file_change_rollback` 的 `{runId, changeId}` 原样保留；`inputJson == null` 五行仍为 `null`。
- [x] T010 [US2] 回归：`ToolExecutorApprovalTest` 的「审计至少一条失败」断言不破；
      `ToolExecutorTest` 三条 `inputJson` 断言**保持不变**（最小化在 storage 落库时发生，mock auditor 仍收原文）；
      `ToolInvocationRepositoryTest` 的 `getInputJson()` 断言改为断言最小化形状（改动理由写进 acceptance-report）。

## 4. US3 — 查询响应只暴露最小化形态（P3，FR-012 ~ FR-013、FR-017）

- [x] T011 [US3] `RunAuditReader.ToolInvocationAuditRecord` 加 `inputMinimized` / `inputSummary`；
      保留 12 参兼容构造（旧构造把两者置 `false` / `null`）。
- [x] T012 [US3] `JpaRunAuditReader.toTool` 与 `JpaSessionAuditReader.toTool`：
      按 `ToolAuditArgumentMinimizer.isMinimized(...)` 判定（`minimized` + `paramsHash` + `operation`
      三键齐全，防历史行伪造单键）；`inputSummary` 只在已最小化行回填，
      且回填值再过一遍 `SensitiveDataSanitizer`（纵深防御）。
- [x] T013 [US3] `ToolInvocationAuditView` 加两个字段；`AuditQueryApiController` / `RunApiController` /
      `WorkOrderApiController` 三个映射器补参；前端 `types/api.ts` 同步。
- [x] T014 [US3] 测试 `AuditArgumentMinimizationIT`（整机 + 真端口 + 真 SQLite，**不打 `@Tag("integration")`**）：
      跑一条 `write_file` 与一条 `edit_file`（假 token），断言
      ① DB `input_json` 不含原值；② 审批 `paramsSummary` 不含原值；③
      `GET /api/v1/sessions/{id}/audit` 与 `GET /api/v1/audit/traces/{traceId}` 不含原值且带
      `inputMinimized=true`；④ 仍可按 `runId` / `toolCallId` 查到该次调用。

## 5. 验收与文档

- [x] T015 `mvn spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿（Surefire 1762 / Failsafe 8）；
      测试数按 `target/surefire-reports/TEST-*.xml` 汇总。**本分支实测基线是 1735，不是任务书里的 1683**
      （见 acceptance-report 第 7 节的口径说明），1762 = 1735 + 27。
- [x] T016 产出 `acceptance-report.md`：三处一致的逐项证据、用例数与命令、既有测试改动清单与理由、
      下游核对结论（`RunSummary` / 审计页 / 025 回退 / 023 下钻）、已知遗留。
- [x] T017 交回协调者：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.4 的勾选与落点、`AGENTS.md` §10
      由**协调者统一更新**（本任务不改这两处，避免并行分支冲突）。

## 完成判据

- US1 / US2 / US3 三组用例各自可独立演示；
- 假 token `sk-test-SECRET-123` 在 DB / 审批摘要 / 查询响应三处均不出现原值；
- 最小化后的行仍可按 `runId` / `toolCallId` 关联，`paramsHash` 与 022 同值；
- 未知工具零原样落库；
- 全量门禁绿、零新增迁移、零新增依赖；
- 不修改 `AGENTS.md`、`docs/reports/`、`static/admin/**`（前端只改源码类型，构建产物若因类型变化需要重建则一并入库，
  但页面零改动）。
