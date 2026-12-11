# 功能规格 — 审批留证：漂移用例、审批清单配置覆盖、diff 预览

**Feature**: `042-approval-evidence-and-diff-preview`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 §6.3 对话页](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md) 三条未勾项（TC-022-03 目标变化用例、审批清单配置覆盖、Web 文件审批抽屉的 diff 预览）。

## 背景与目标

022 交付了「批准后执行前复检」，025 交付了受保护文件提交器与统一 diff 生成器，但三处留证仍缺：

1. **TC-022-03 没有真实文件用例**。040 已用 Mockito 夹具钉住 `TARGET_DRIFT` 三态与重审，
   但它的漂移是「让解析器返回另一个 `ResolvedTarget`」，不是「审批等待期间磁盘上的文件被另一个操作改了」。
   真实的漂移链路上还有 025 的规范绑定串（`file:<实路径>@<写前哈希>#<diffSha>`）参与，
   夹具覆盖不到「写前哈希随磁盘变化」这条路径。
2. **审批清单的配置覆盖没有断言**。`sableos.interaction.approval-required-tools` 决定哪些工具需要审批，
   但现有测试只断言过一次「清单相等」，没有证明「配置即完整清单」（换掉默认值而不是叠加），
   也没有在真实配置绑定下证明 `write_file` 不进审批、`edit_file` 进审批。
3. **Web 审批抽屉看不到将要发生什么**。`InteractionDrawer.vue` 只展示 `paramsSummary`；
   批准一个 `edit_file` 时，审批人看不到增删行。025 的 `UnifiedDiffGenerator` 已经能算 diff 与指纹，
   但没有接到审批展示面上。

本规格交付：一条真实文件的 TC-022-03 自动化用例、审批清单配置覆盖的绑定与行为断言、
以及**限长 + 脱敏**的 diff 预览（后端生成 + 前端展示，零新增迁移）。

## User Scenarios & Testing

### 用户故事 1 — 磁盘在等待期间被改，批准原请求必须被拦下（P1）

作为审批人，我在等待期间批准的是「我看到的那次改动」，如果文件在此期间被别的操作改过，批准就不能生效。

**优先级依据** TC-022-03 是 022 验收报告里唯一还缺真实场景留证的一条，且直接关系数据安全。

**独立验收** 用真实临时文件 + 生产解析器 `FileTargetVersionResolver`：挂起 → 改盘 → 批准原请求。

**验收场景**

1. 给定 `edit_file` 审批已挂起，当等待期间磁盘文件被改成**同长度**内容后批准原请求，
   交互行收 `PRE_EXEC` + `NONE` + `TARGET_DRIFT`，工具 `execute()` 零调用、零 `DISPATCHING`、至少一条失败审计。（FR-001、FR-003）
2. 同场景改为**不同长度**的修改，结论相同。（FR-001）
3. 两种情形下磁盘都必须保留等待期间的修改（拒绝路径零写入）。（FR-002）
4. 当 `repromptOnTargetDrift=true` 时，批准原请求应改为**发起新审批**：新 `ResolvedTarget` 反映当前磁盘内容，
   旧交互行仍收 `TARGET_DRIFT`，工具零调用。（FR-004）

### 用户故事 2 — 配置里的审批清单就是完整清单（P2）

作为运维人员，我希望把 `approval-required-tools` 改成只剩 `edit_file` 之后，`write_file` 真的不再需要审批。

**优先级依据** 配置语义错（叠加而非覆盖）会让「收紧审批范围」失效，属于治理缺陷。

**独立验收** 在隔离的 Spring 配置绑定上下文里只配 `edit_file`，再用派生出的策略驱动真实 `ToolExecutor`。

**验收场景**

1. 给定 `sableos.interaction.approval-required-tools=edit_file`，绑定的清单恰为 `{edit_file}`，
   默认的 7 项（`notify` / `shell` / … / `http_post`）一个都不在。（FR-005）
2. 同一策略下，`edit_file` 进入挂起，`write_file` 创建新文件时直接执行、不挂起；两工具均已授权、目标合法。（FR-006）
3. 把清单配成空，则没有任何工具需要审批（证明是覆盖不是叠加）。（FR-005）

### 用户故事 3 — 批准前看得见 diff，敏感值看不见（P3）

作为审批人，我要在按下「批准」之前看到这次改动的增删行；太长的预览要有明确截断提示，敏感值必须被隐藏。

**优先级依据** 可用性与安全性提升，但不改变既有判定顺序与拒绝语义。

**独立验收** 后端单测钉住「生成 + 截断 + 脱敏 + 指纹一致」，前端由 `vue-tsc` 证明类型与渲染分支。

**验收场景**

1. 文件类写工具（`write_file` / `edit_file` / `multi_edit`）挂起时，审批载荷带限长 diff 预览与 diff 指纹。（FR-007）
2. 预览超限时被截断，并带可识别的截断标记与 `truncated=true`；未超限时 `truncated=false`。（FR-008）
3. 正文里的凭据形态（如 `password=…`）在预览中显示为 `[REDACTED]`，并置 `redacted=true`。（FR-009）
4. 预览的 diff 指纹与 025 审批绑定串里的 `#diffSha256` 一致；`requestId` 与预览在同一载荷里，前端可绑定到当前请求。（FR-010）
5. 等待期间目标漂移并重新发起审批时，新 `requestId` 的预览反映**当前**磁盘内容，而不是旧快照。（FR-011）

## Requirements

### 功能需求

- **FR-001** 真实文件 `edit_file` 审批挂起后，同长度与不同长度两种磁盘修改，批准原请求都判 `TARGET_DRIFT`。
- **FR-002** 漂移拒绝路径的磁盘内容必须仍是**等待期间被外部修改后**的内容，零写入。
- **FR-003** 漂移拒绝路径：`tool.execute()` 零调用、零 `DISPATCHING`、至少一条失败审计，交互行收 `PRE_EXEC` + `NONE`。
- **FR-004** `repromptOnTargetDrift=true` 时改为重新抛 `RunSuspendException`，携带按当前磁盘重算的 `ResolvedTarget`；旧交互行仍收 `TARGET_DRIFT`。
- **FR-005** `approval-required-tools` 是**完整清单**：配置值替换默认值，空清单即零审批；Spring 绑定链路上可验证。
- **FR-006** 仅配 `edit_file` 时，`edit_file` 挂起、`write_file` 新建文件直接执行（两者均已授权且目标合法）。
- **FR-007** 文件类写工具挂起时生成限长 diff 预览（复用 025 `UnifiedDiffGenerator`），挂在审批载荷上。
- **FR-008** 预览按字节上限截断，保留 025 的固定截断标记，并以 `truncated` 标志对外可见。
- **FR-009** 预览先经 `SensitiveDataSanitizer` 脱敏再截断，`redacted` 标志对外可见。
- **FR-010** 预览关联 diff 指纹（`UnifiedDiffGenerator.fingerprint`），与 025 绑定串 `#diffSha256` 同一口径；与 022 `paramsHash`（整套参数指纹）分工明确。
- **FR-011** 漂移重审时预览按新的磁盘快照重算（新 `requestId` 新预览）。
- **FR-012** 不新增 Flyway 迁移：预览复用 `run_interactions.prompt_payload_json` 既有列。
- **FR-013** 不改 022 判定顺序（021 授权 → 022 审批 → PRE_TOOL → 实时复检 → 审计 → POST_TOOL）。
- **FR-014** 前端**禁止 `v-html`**：预览以文本节点渲染。

## Success Criteria

- **SC-001** TC-022-03 有真实文件自动化用例，同长度 / 不同长度两分支都断言 `TARGET_DRIFT` 与零执行。
- **SC-002** 审批清单配置覆盖有 Spring 绑定断言与 `ToolExecutor` 行为断言。
- **SC-003** diff 预览有「生成 + 截断 + 脱敏 + 指纹一致」单测，漂移重审刷新预览有用例。
- **SC-004** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1683（Surefire）。
- **SC-005** `npm run build`（含 `vue-tsc --noEmit`）零错误，产物入库。
- **SC-006** 零新增 Flyway 迁移、零新增第三方依赖。

## Clarifications

> 按 `/speckit-clarify` 的思路就地澄清，不阻塞实施。

- **Q：真实文件用例放哪个模块？** 任务书写的是 `sableos-core`，但生产文件解析器 `FileTargetVersionResolver` 在
  `sableos-tool`，而 core 禁止 import tool 类型（`ArchitectureTest` 红线）。**A：以代码为准，放 `sableos-tool`**；
  core 侧不复制一套文件哈希逻辑。差异已写入 `acceptance-report.md`。
- **Q：diff 预览落在哪一列？** 新增迁移成本高。**A：复用 `run_interactions.prompt_payload_json`**，
  APPROVAL 的载荷从「裸 `ResolvedTarget` JSON」升级为「`target` + 预览字段」的对象；该列在 APPROVAL 上只作展示用，
  判定读的仍是 `targetVersion` / `paramsHash` / `resolvedTarget` 三列。
- **Q：预览的字节上限从哪来？** 不新增配置键。**A：复用 `sableos.filechange.max-diff-preview-bytes`（默认 8192）**，
  与 025 的变更记录预览同口径。
- **Q：`diffFingerprint` 与 022 `paramsHash` 是什么关系？** **A：分工不同**——`paramsHash` 是整套工具入参的规范哈希
  （任何参数改动都变），`diffFingerprint` 只覆盖文件绑定（写前哈希 + 渲染出的 diff），它就是 025 绑定串里的
  `#diffSha256` 分量；两者都比，任一不符都判漂移。
- **Q：预览需要新表吗？** **A：不需要。** 载荷随交互行落库，查询时由 `RunInteractionView` 解析；不建旁路表。

## Assumptions

- 预览只对文件类写工具生成；`http_post` / `shell` / `notify` 仍只有 `paramsSummary`（它们没有「行级 diff」概念）。
- 预览是**展示辅助**，不参与任何批准判定；判定仍只读三列（`targetVersion` / `paramsHash` / `resolvedTarget`）。
- 文件体积上限沿用 025（32 MiB），超限目标在审批阶段即不可解析，不生成预览。
- 前端仍只消费 `RunInteractionView`，不新增端点。

## 范围之外

- 不补 TC-022-06（已有 `InteractionRestartReconciliationIT`）。
- 不改 `InteractionPolicy` 的默认 7 项清单（只验证配置覆盖语义）。
- 不做语法高亮 / 行内折叠等 diff 渲染增强；预览是等宽纯文本。
- 不把完整文件正文落库（预览是截断后的 diff，不是原文）。
- **已知遗留（049 / N-4，与 048 口径的交叉说明）**：`diffPreview` 落在
  `run_interactions.prompt_payload_json`，预览**含文件变更行**（`+` / `-` 行原文），经
  `SensitiveDataSanitizer` 脱敏后按 `sableos.filechange.max-diff-preview-bytes` 截断——脱敏只保证
  「不出现已识别的凭据形态」，**不保证预览不含业务数据**（业务文本本身不含 token 时规则认不出来）。
  048 的「审计入库最小化」范围只覆盖 `tool_invocations.input_json`，**不覆盖**本列。若某部署要求审批留痕零业务正文，
  需另行评估「预览只在响应期生成、不落载荷」的方案，不在本规格范围。
