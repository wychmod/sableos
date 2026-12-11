# Tasks — 审批留证：漂移用例、审批清单配置覆盖、diff 预览（042-approval-evidence-and-diff-preview）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-014 拆分。US1 / US2 / US3 可并行写，
> 但 US3 要改 `ToolExecutor` 的挂起载荷，US1 用同一个类做断言，**串行更省冲突**：US2 → US3 → US1。
> 每步跑 `mvn -B -pl <module> test -Dtest=<Class>`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`ToolExecutor.executeInteractive` 的挂起构造（`RunSuspendException` 四个载荷）、
      `executeApproved` 的复检顺序、`FileTargetVersionResolver` 的绑定串口径、`InteractionProperties` 的绑定方式、
      `RunInteractionView` 的字段、`InteractionDrawer.vue` 的审批分支。确认**无新增迁移**、**无新增依赖**。

## 2. US2 — 审批清单配置覆盖（P2，FR-005 / FR-006）

> 先做，因为它给 US1 / US3 提供「策略从配置派生出」的同一入口。

- [x] T002 [US2] `InteractionProperties` 增加 `toPolicy()`：把现有 `InteractionConfiguration` 的
      `new InteractionPolicy(HashSet(...), ...)` 原样搬进来（空清单仍表示「零审批」），`@Bean` 改为调它。行为不变。
- [x] T003 [US2] 新增 `sableos-boot` 的 `ApprovalRequiredToolsBindingTest`：
      `ApplicationContextRunner` + `@EnableConfigurationProperties(InteractionProperties.class)`，
      只配 `sableos.interaction.approval-required-tools=edit_file`。
- [x] T004 [US2] 断言绑定结果**恰为** `{edit_file}`（默认 7 项一个都不在），且 `toPolicy().requiresApproval` 判 `edit_file` 为真、`write_file` 为假。
- [x] T005 [US2] 断言空清单绑定为 `[]` 且 `toPolicy()` 对任何工具都不要求审批（证明「配置即完整清单」而不是叠加默认值）。
- [x] T006 [US2] 行为断言：用 T003 派生出的真实策略驱动真实 `ToolExecutor`（假 `SableTool` 记录调用），
      `edit_file` 抛 `RunSuspendException`、`write_file` 直接执行且 `execute()` 被调用一次。

## 3. US3 — diff 预览（P3，FR-007 ~ FR-012）

- [x] T007 [US3] `UnifiedDiffGenerator.TRUNCATION_MARKER` 由 `private` 提升为 `public static final`（注释已承诺「保证可识别」，
      前端与后端都要据它判定）；不改变标记文本本身。
- [x] T008 [US3] 新增 `com.sableos.core.interaction.ApprovalPreview`：
      `create(displayPath, before, after, sanitizer, maxBytes)` 先 `render`、再 `sanitize`、再 `truncatePreview`；
      `diffFingerprint` 按**原始** diff 计算；`fromPayload(String)` 容错解析既有载荷。
- [x] T009 [US3] `TargetVersionResolver` 增加默认方法 `Optional<ApprovalPreview> preview(String, String)`，默认返回 `empty()`。
- [x] T010 [US3] `FileTargetVersionResolver` 实现 `preview(...)`：复用 `resolve` 的同一次读取与 `displayName`，
      构造器增加 `SensitiveDataSanitizer`（保留无参构造，`FileToolsProtectionTest` 零改动）。
- [x] T011 [US3] `InteractionConfiguration` 的 `FileTargetVersionResolver` 传入 `SensitiveDataSanitizer` bean。
- [x] T012 [US3] `ToolExecutor` 在两个挂起点（首挂起、漂移重审）统一走 `approvalPayload(target, preview)`：
      有预览时输出 `{target 六字段, diffPreview, diffPreviewTruncated, diffPreviewRedacted, diffFingerprint}`，
      无预览时保持原样（裸 `ResolvedTarget` JSON）——`ToolExecutorApprovalTest` 的载荷往返用例不能破。
- [x] T013 [US3] `AgentService.waitingPayload` 补预览四字段，让 `RUN_WAITING` 事件即可展示（不必等一次往返）。
- [x] T014 [US3] `RunInteractionView` 增加 `diffPreview` / `diffPreviewTruncated` / `diffPreviewRedacted` /
      `diffFingerprint`，从 `prompt_payload_json` 解析（解析失败回落为 `null`，不抛）。
- [x] T015 [US3] 后端单测：`ApprovalPreviewTest`（生成 / 截断 / 脱敏 / 指纹）；`sableos-tool` 侧断言
      `preview().diffFingerprint()` 等于 `ApprovalBinding.fromTargetVersionToken(...).approvedDiffSha256()`。
- [x] T016 [US3] 前端 `types/api.ts` 加四个可空字段；`useRunInteractions.interactionFromEvent` 带上它们。
- [x] T017 [US3] `InteractionDrawer.vue` 审批分支渲染预览段落：等宽 `<pre>`、逐行 `+` / `-` 着色、
      「预览已截断」「敏感值已隐藏」提示；**禁 `v-html`**。
- [x] T018 [US3] `cd sableos-web/src/main/frontend && npm ci && npm run build`，产物入库。

## 4. US1 — TC-022-03 目标变化真实文件用例（P1，FR-001 ~ FR-004）

- [x] T019 [US1] 新增 `sableos-tool` 的 `FileApprovalTargetDriftTest`：真实 `@TempDir` 文件 + 生产
      `FileTargetVersionResolver` + 真实 `ToolExecutor` + 记录型 `InteractionStore` / 审计器 / 假 `edit_file` 工具。
- [x] T020 [US1] 同长度外部修改（`line-1` → `line-X`）：批准原请求收 `PRE_EXEC` + `NONE` + `TARGET_DRIFT`，
      `execute()` 零调用、`casMarkDispatching` 零次、至少一条失败审计，磁盘仍是外部内容。
- [x] T021 [US1] 不同长度外部修改（追加一行）：同上四项断言。
- [x] T022 [US1] `repromptOnTargetDrift=true`：改为重新挂起，新 `ResolvedTarget` 的 `targetVersion` 与首次不同且
      反映当前磁盘；旧交互行仍收 `TARGET_DRIFT`，工具零调用。
- [x] T023 [US1] 漂移后 `approvalPayload` 里的预览随新目标刷新（`diffPreview` 非空、`diffFingerprint` 与
      新 `targetVersion` 的 `#` 分量一致）——钉住 FR-011。

## 5. 收尾

- [x] T024 回归：`ToolExecutorApprovalTest`（15 条）、`DefaultInteractionServiceTest`、`DispatchingReconciliationTest`、
      `RunCoordinatorWaitingTest`、`InteractionContractFixTest`、`FileToolsProtectionTest` 全部保持通过，断言强度不削弱。
- [x] T025 `mvn spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿；测试数 ≥ 1683。
- [x] T026 交回协调者：结论与用例数写进 `acceptance-report.md`；不合并、不 push、不改 `AGENTS.md` / `docs/reports/`。

## 完成判据

- US1 / US2 各有自动化用例，失败时能指出是哪一门复检 / 哪一条配置语义回归了；
- US3 至少「生成 + 截断 + 脱敏 + 指纹一致」后端单测，前端 `vue-tsc` 通过；
- 零新增 Flyway 迁移、零新增第三方依赖；
- 全量 `mvn verify` 绿，`npm run build` 零错误且产物入库。
