# 验收报告 — 审批留证：漂移用例、审批清单配置覆盖、diff 预览（042）

**Feature**: `042-approval-evidence-and-diff-preview`

**Date**: 2026-12-11

**Branch**: `wychmod/spec-042`

**Scope**: 阶段一待办 §6.3 的三条未勾项（TC-022-03 目标变化真实用例、审批清单配置覆盖、Web 审批抽屉 diff 预览）。

## 结论

三条全部交付并有自动化留证。`mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire **1695**（基线 1683，新增 12 条）、
Failsafe **8**，失败 0、skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`）。
`npm run build`（含 `vue-tsc --noEmit`）零错误，产物已重建入库。**零新增 Flyway 迁移、零新增第三方依赖。**

## 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 通过（格式违规已自动修复后再验证） |
| `mvn -q -B verify -Dowasp.skip=true` | BUILD SUCCESS；Surefire 1695 / 0 失败 / skipped 1；Failsafe 8 / 0 失败 |
| `cd sableos-web/src/main/frontend && npm ci && npm run build` | 通过（`vue-tsc --noEmit` + `vite build`），产物写入 `sableos-web/src/main/resources/static/admin/**` |
| `mvn -B -o test -pl sableos-core -Dtest=ToolExecutorApprovalTest` | 15 条通过，断言未削弱 |
| `mvn -B -o test -pl sableos-tool -Dtest=FileApprovalTargetDriftTest` | 3 条通过 |
| `mvn -B -o test -pl sableos-core -Dtest=ApprovalPreviewTest` | 5 条通过 |
| `mvn -B -o test -pl sableos-boot -Dtest=ApprovalRequiredToolsBindingTest` | 4 条通过 |

测试数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总（不读 `.txt`，`@Nested` 会漏计）。

## 新增用例（12 条）

### US1 — TC-022-03 真实文件漂移（`sableos-tool/.../interaction/FileApprovalTargetDriftTest.java`，3 条）

| 用例 | 钉住的分支 / 常量 |
| --- | --- |
| `sameLengthDriftIsDeniedOnApproval` | 同长度外部改写 → `PRE_EXEC` + `NONE` + `TARGET_DRIFT`；`execute()` 零调用、`casMarkDispatching` 零次、至少一条 `DENIED` 失败审计；磁盘保留外部内容 |
| `differentLengthDriftIsDeniedOnApproval` | 不同长度外部改写，其余断言同上 |
| `driftRepromptsWithFreshTargetWhenPolicyEnabled` | `repromptOnTargetDrift=true` → 重新抛 `RunSuspendException`；旧交互行仍收 `TARGET_DRIFT`；新 `targetVersion` 的写前哈希等于漂移后磁盘内容；新预览指纹等于新绑定串 `#diffSha256` |

与 040 的 `ToolExecutorApprovalTest` 的分工：040 用假解析器返回另一个 `ResolvedTarget` 来钉漂移判定；
本类用真实 `@TempDir` 文件 + 生产 `FileTargetVersionResolver`，覆盖「参数一字未变、写前哈希变了」这条夹具走不到的路径。

### US2 — 审批清单配置覆盖（`sableos-boot/.../interaction/ApprovalRequiredToolsBindingTest.java`，4 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `bindingReplacesDefaultListInsteadOfMerging` | 只配 `edit_file` → 绑定清单**恰为** `{edit_file}`，`requiresApproval(edit_file)=true`、`write_file=false` |
| `emptyListMeansNoToolRequiresApproval` | 空清单 → 默认 7 项一个都不要求审批（证明是覆盖不是叠加） |
| `defaultsRemainWhenUnconfigured` | 未配置 → 仍是默认 7 项 |
| `onlyConfiguredToolSuspendsWhileOthersExecute` | 真实 `ToolExecutor` + 派生策略：`edit_file` 挂起且零执行，`write_file` 直接执行一次 |

### US3 — diff 预览后端（`sableos-core/.../interaction/ApprovalPreviewTest.java`，5 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `previewShowsAddedAndRemovedLinesWithSameFingerprintAsBinding` | 预览含 `-line-2` / `+line-CHANGED`；指纹等于 `UnifiedDiffGenerator.fingerprint` |
| `oversizedPreviewIsTruncatedAndStillFingerprintsTheFullDiff` | 超限 → 以 `TRUNCATION_MARKER` 结尾、`truncated=true`；指纹仍按完整 diff 计算 |
| `credentialsAreRedactedInPreview` | `password=…` → `[REDACTED]`、`redacted=true`，干净片段（`timeout: 30`）仍在 |
| `fingerprintIsComputedFromRawDiffNotRedactedText` | 指纹与脱敏解耦：按原始 diff 算 |
| `previewRoundTripsThroughApprovalPayload` | 载荷往返；旧载荷 / 非法 JSON / null → 空而不抛 |

## 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-core/.../interaction/ApprovalPreview.java`（新增） | 限长 + 脱敏 diff 预览的纯静态计算；`fromPayload` 容错解析 |
| `sableos-core/.../interaction/ApprovalResolution.java`（新增） | 一次解析的产物：绑定目标 + 展示预览 |
| `sableos-core/.../interaction/TargetVersionResolver.java` | 新增默认方法 `resolveForApproval`；**默认方向是「调 resolve()」**，既有实现零破坏 |
| `sableos-core/.../interaction/CompositeTargetVersionResolver.java` | 转调被选中 delegate 的 `resolveForApproval`；兜底路径无预览 |
| `sableos-core/.../filechange/UnifiedDiffGenerator.java` | `TRUNCATION_MARKER` 提为 public；新增 `fingerprintFromDiff`（省一次重复渲染） |
| `sableos-core/.../tool/ToolExecutor.java` | 挂起与重审统一走 `resolveForApproval` + `approvalPayload`；`executeApproved` 拆出 `recheckBeforeDispatch` / `recordApprovedOutcome`（仅为满足 P3C 方法长度门槛，顺序与语义不变） |
| `sableos-core/.../agent/AgentService.java` | `RUN_WAITING` 负载附带预览四字段 |
| `sableos-tool/.../interaction/FileTargetVersionResolver.java` | 一次读盘同时算目标与预览；保留无参构造 |
| `sableos-boot/.../interaction/InteractionProperties.java` | 新增 `toPolicy()`（与 032 `ProviderRecoveryProperties.toPolicy()` 同一先例） |
| `sableos-boot/.../interaction/InteractionConfiguration.java` | 改调 `toPolicy()`；文件解析器注入脱敏器与 `maxDiffPreviewBytes` |
| `sableos-web/.../dto/RunInteractionView.java` | 新增 `diffPreview` / `diffPreviewTruncated` / `diffPreviewRedacted` / `diffFingerprint` |
| `sableos-web/src/main/frontend/src/{types/api.ts,composables/useRunInteractions.ts,i18n/messages/en.ts}` | 类型 / 事件负载字段 / 英文文案 |
| `sableos-web/src/main/frontend/src/components/InteractionDrawer.vue` | 审批分支新增 diff 预览段落：等宽 `<pre>`、逐行增删着色、「预览已截断」「敏感值已隐藏」、指纹；**无 `v-html`** |

## 与任务书的前提差异（以代码为准）

1. **TC-022-03 用例的模块归属**：任务书写的是「`sableos-core` 的交互/审批测试」。实际放在 **`sableos-tool`**——
   真实文件解析器 `FileTargetVersionResolver` 在 `sableos-tool`，而 `sableos-core` 禁止依赖 `sableos-tool`
   （`ArchitectureTest` 红线）。硬放 core 只能自造一份 §5 哈希逻辑，那正好违反「哈希口径单点」（AGENTS §10-C 025-⑤）这条硬约定。
   夹具仍复用既有形态（记录型 `InteractionStore` / 审计器 / 假工具），与 040 的写法一致。
2. **预览不落新列**：复用 `run_interactions.prompt_payload_json`（APPROVAL 上是展示载荷，判定不读它），
   因此**未加 V21**，符合「能不迁就不迁」。
3. **预览字节上限复用 `sableos.filechange.max-diff-preview-bytes`（默认 8192）**，不新增配置键。
4. **`TargetVersionResolver` 的默认方向**：首次实现写成「`resolve()` 默认转调 `resolveForApproval()`」，
   导致 040 的 5 条用例回归（只实现 `resolve()` 的假解析器拿到空目标）。已改为「`resolveForApproval()` 默认转调 `resolve()`」——
   既有实现零语义变化，文件解析器显式覆盖 `resolveForApproval` 才拿得到预览。

## 判定顺序复核

`executeApproved` 的顺序未改：**PRE_TOOL（装了 Hook 时）→ 取消 → 021 授权 → 目标漂移 → 沙箱 → `casMarkDispatching` → 执行 → 回写终态**。
拆出 `recheckBeforeDispatch` 只是搬方法体，分支顺序、原因码常量（`RUN_CANCELLED` / `AUTHORIZATION_REVOKED` /
`TARGET_DRIFT` / `SANDBOX_DENIED`）与既有断言全部一致。`ToolExecutorApprovalTest` 15 条原样通过。

## 已知遗留

- 预览只覆盖 `write_file` / `edit_file` / `multi_edit`；`http_post` / `shell` / `notify` 仍只有 `paramsSummary`
  （它们没有行级 diff 概念），符合 spec 的范围声明。
- 预览是展示辅助，**不参与**批准判定；判定仍只读 `targetVersion` / `paramsHash` / `resolvedTarget` 三列。
- `UnifiedDiffGenerator.TRUNCATION_MARKER` 现在是公开常量，其文本已写进历史载荷，**不得改动**（已在注释中写明）。
- 未改动 `AGENTS.md`、`docs/reports/`、022 的验收报告与 `InteractionPolicy` 默认清单（按任务书要求交回协调者）。
