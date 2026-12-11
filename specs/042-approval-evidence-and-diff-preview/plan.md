# Implementation Plan: 审批留证：漂移用例、审批清单配置覆盖、diff 预览

**Branch**: `feature/backlog-spec-kit` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/042-approval-evidence-and-diff-preview/spec.md`

## Summary

三件事，一条主线是「让审批这件事可被看见、可被回归」：

1. **TC-022-03 真实文件用例**：在 `sableos-tool` 用真实临时文件 + 生产 `FileTargetVersionResolver` 与真实
   `ToolExecutor`，走「挂起 → 改盘 → 批准原请求」，断言 `TARGET_DRIFT` / 零执行 / 零派发 / 失败审计 / 磁盘保留外部修改，
   以及 `repromptOnTargetDrift=true` 时的新审批携带最新目标。
2. **审批清单配置覆盖**：`InteractionProperties` 增设 `toPolicy()`（与 032 `RecoveryProperties.toPolicy()` 同一先例），
   让「配置 → 策略」成为可单测的一步；再用 `ApplicationContextRunner` 绑定 `sableos.interaction.approval-required-tools=edit_file`
   证明绑定即完整清单；最后用派生出的真实策略驱动 `ToolExecutor`，断言 `edit_file` 挂起、`write_file` 直接执行。
3. **diff 预览**：新增 `ApprovalPreview`（core，纯静态计算，无 IO）复用 `UnifiedDiffGenerator.render` +
   `truncatePreview` + `SensitiveDataSanitizer`；`ToolExecutor.executeInteractive` 在文件类写工具挂起时把
   `{target, diffPreview, diffPreviewTruncated, diffPreviewRedacted, diffFingerprint}` 写进 `prompt_payload_json`；
   `RunInteractionView` 解析出该结构对外返回；`InteractionDrawer.vue` 渲染预览段落。**零新增迁移**。

## Technical Context

**Language/Version**: JDK 21（源码与字节码锁定 21，禁非 21 特性；不用 record pattern / pattern switch，PMD 6.55 按 17 级解析）

**Primary Dependencies**: Spring Boot 3.5.16、Jackson 2（`com.fasterxml.jackson.core`）、Vue 3.5 + Vite 6 + vue-tsc 2（仅前端）；**无新增依赖**

**Storage**: SQLite（默认）+ PostgreSQL 双轨 Flyway（**本规格不新增迁移**，复用 `run_interactions.prompt_payload_json`）

**Testing**: JUnit 5 + AssertJ + Mockito（`sableos-tool`）、`ApplicationContextRunner`（`sableos-boot`）、`vue-tsc --noEmit`

**Target Platform**: 单二进制 fat JAR，Windows / Linux 开发机

**Project Type**: Maven 多模块单体后端 + 管理台 SPA（构建产物入库）

**Performance Goals**: 预览生成只在挂起瞬间发生一次；单次 diff 计算受 025 既有 LCS 上限（1,000,000 格）与 32 MiB 目标上限约束；不引入额外 IO

**Constraints**:
- 预览必须限长（默认 8192 字节，复用 `sableos.filechange.max-diff-preview-bytes`）且脱敏
- 预览**不参与**批准判定（判定仍只看 `targetVersion` / `paramsHash` / `resolvedTarget`）
- 前端禁 `v-html`
- 不改 022 判定顺序；不改 `InteractionPolicy` 默认清单
- `sableos-core` 不得 import `sableos-tool`（`ArchitectureTest` 红线）

**Scale/Scope**: 3 个用户故事；后端 3 个生产类改动（`InteractionProperties`、`ToolExecutor`、`RunInteractionView`）+ 1 个新类（`ApprovalPreview`）+ 前端 2 个文件

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章条款 | 本规格的符合性 |
| --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 只用 JDK 21 既有 API（`Files.readAllBytes`、`Path.of`）；无新运行时依赖 |
| II. 自实现 ReAct | ✅ 不触碰 `ReActLoop`；只在 `ToolExecutor` 挂起点补载荷 |
| III. Spring AI 只用一半 | ✅ 不引入任何自动 tool 执行；预览是纯内存计算 |
| IV. Provider 显式映射 | ✅ 不涉及 |
| V. Tool 三档且只有一个模块 | ✅ 预览复用 `sableos-core/filechange` 的既有工具类；`sableos-tool` 只读它 |
| VI. 审计 day one 落库 | ✅ 新增用例继续断言失败审计；预览走 `run_interactions` 既有列，不新建旁路存储 |
| VII. Sandbox 接口先行 | ✅ 不改沙箱；预览生成前不落盘、不读沙箱外路径（解析器已过边界校验） |
| VIII. 范围收敛 | ✅ 只在既有 022/025 能力上补预览，不新增治理面 |
| IX. 每个 user story 可演示 | ✅ US1 / US2 / US3 各有独立自动化验收；US3 有前端可见效果 |

**判定：通过。** 无宪章冲突，无需简化说明（Complexity Tracking 为空）。

## Project Structure

### Documentation (this feature)

```text
specs/042-approval-evidence-and-diff-preview/
├── spec.md              # 本规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

（不单独产出 `research.md` / `data-model.md` / `contracts/`：本规格不新增实体、不新增端点，
数据形状变化就地写在 spec 的 Clarifications 与 plan 的「数据形状」小节。）

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── interaction/ApprovalPreview.java            # 新增：限长 + 脱敏 diff 预览的纯静态计算
├── cross-module 契约不变（TargetVersionResolver / ResolvedTarget / RunInteraction）

sableos-boot/src/main/java/com/sableos/boot/interaction/
├── InteractionProperties.java                  # 改：新增 toPolicy()（配置 → 策略的单一步骤）

sableos-core/src/main/java/com/sableos/core/tool/
├── ToolExecutor.java                           # 改：文件类写工具挂起时在载荷里带预览

sableos-web/src/main/java/com/sableos/web/api/dto/
├── RunInteractionView.java                     # 改：解析 prompt_payload_json 的预览字段对外返回

sableos-web/src/main/frontend/src/
├── types/api.ts                                # 改：RunInteractionView 增加预览字段
└── components/InteractionDrawer.vue            # 改：渲染预览段落（无 v-html）

sableos-tool/src/test/java/com/sableos/tool/interaction/
├── FileApprovalTargetDriftTest.java            # 新增：US1（真实文件）
└── ApprovalPreviewTest.java                    # 新增：US3 后端（生成 / 截断 / 脱敏 / 指纹）

sableos-boot/src/test/java/com/sableos/boot/interaction/
└── ApprovalRequiredToolsBindingTest.java       # 新增：US2（配置绑定 + 策略覆盖语义 + 执行行为）
```

**为什么 US1 在 `sableos-tool` 而不是任务书写的 `sableos-core`**：真实文件用例必须用生产解析器
`FileTargetVersionResolver`（`sableos-tool`），而 `sableos-core` 不能依赖 `sableos-tool`（`ArchitectureTest` 红线）。
core 侧没有可用的文件解析器实现，硬放 core 只能自造一份哈希逻辑——那正好违反「哈希口径单点」这条硬约定（AGENTS §10-C 025-⑤）。
详见 spec 的 Clarifications 第一条。

## 数据形状（不新增实体，只说明载荷变化）

`run_interactions.prompt_payload_json` 在 APPROVAL 上的内容从「裸 `ResolvedTarget` JSON」变为：

```json
{
  "toolName": "edit_file",
  "logicalTarget": "notes.txt",
  "resolvedTarget": "C:/ws/notes.txt",
  "targetVersion": "file:C:/ws/notes.txt@<preHash>#<diffSha>",
  "paramsHash": "<sha256>",
  "paramsSummary": "写入 C:/ws/notes.txt",
  "redacted": false,
  "diffPreview": "--- a/notes.txt\n+++ b/notes.txt\n@@ -1,3 +1,3 @@\n line-1\n-old\n+new\n line-3\n",
  "diffPreviewTruncated": false,
  "diffPreviewRedacted": false,
  "diffFingerprint": "<diffSha，与 targetVersion 的 # 分量同值>"
}
```

- 兼容性：旧断点（重启后恢复）读的是 `targetVersion` / `paramsHash` / `resolvedTarget` 三列，不读这个 JSON；
  解析失败时 `RunInteractionView` 回落为「无预览」，不报错。
- QUESTION 的载荷仍是 `InteractionQuestionPayload`，不受影响。

## 预览生成口径

```text
文件类写工具（write_file / edit_file / multi_edit）挂起时：
  1. 由 FileTargetVersionResolver 解析出 ResolvedTarget（已有，含 targetVersion）
  2. ApprovalBinding.fromTargetVersionToken 反解出 (realPath, preVersionHash, diffSha)
  3. before = 当前磁盘内容（不存在则 null）
     after  = 复用 FileEditTransformer 由参数算出的写后全文
  4. diff = UnifiedDiffGenerator.render(displayName, before, after)
  5. sanitized = sanitizer.sanitize(diff)            ← 先脱敏，再截断
  6. preview = UnifiedDiffGenerator.truncatePreview(sanitized.text(), maxPreviewBytes)
  7. truncated = preview.endsWith(TRUNCATION_MARKER)  ← 由长度比较判定，不靠字符串探测
  8. diffFingerprint = UnifiedDiffGenerator.fingerprint(displayName, before, after)  ← 与第 3 步入参同源
```

**关键点**：`diffFingerprint` 必须与 `targetVersion` 的 `#diffSha256` **同值**，否则审批人看到的 diff 与批准绑定的
diff 不是同一份。用「同一 `(displayName, before, after)` 三元组调两次」保证，由 US3 的单测钉死。

**为什么先脱敏再截断**：反过来可能把一段凭据截成两半，半截凭据未必命中脱敏正则。先脱敏能保证任何进入预览的文本都已过一遍。
代价是脱敏后的长度与 `fingerprint` 的输入不同——所以 `diffFingerprint` 按**原始** diff 计算，而不是脱敏后的预览。

**谁生成**：`ToolExecutor` 在挂起前调用一个静态方法。核心计算（重算写后全文、渲染、脱敏、截断）放在
`sableos-core/interaction/ApprovalPreview`，**但它需要 `FileEditTransformer`（在 `sableos-tool`）**——所以拆分：
`ApprovalPreview` 只做「给定 before/after 与路径 → 预览结构」，`sableos-tool` 侧负责「算 after」。见下节。

> 实现细化（与上面的结构图一致）：`ApprovalPreview.of(displayName, before, after, sanitizer, maxBytes)` 是纯函数；
> 算 `after` 的逻辑已经在 `FileTargetVersionResolver.afterContent` 里。为避免把 `sableos-tool` 的变换逻辑搬进 core，
> 预览的**注入点**改为在 `ToolExecutor` 里通过一个新增的小接口取值——见下一节的「装配」与 tasks 的 T010。
> 若评审认为引入接口过重，可退化为「在 `sableos-tool` 的 `FileTargetVersionResolver` 里就把预览算好并随
> `ResolvedTarget` 之外的载荷带出」；两种都满足 FR-007 ~ FR-011，选后者更少改动。

## 装配决策（避免 core → tool 依赖）

`ToolExecutor` 在 core，必须生成预览，但「从工具参数算出写后全文」的变换器在 `sableos-tool`。
两条路都合规，选定第二条：

1. ~~在 core 定义 `ApprovalPreviewProvider` SPI，由 `sableos-tool` 实现，boot 装配~~
   —— 多一个接口 + 一个装配点，且预览与 `ResolvedTarget` 的解析是同一份输入，拆开反而多一次文件读。
2. **在 `sableos-tool` 的 `FileTargetVersionResolver` 里生成预览**，通过 `ResolvedTarget` 的旁路通道带出：
   新增 `TargetVersionResolver` 的默认方法 `Optional<ApprovalPreview> preview(...)`——core 定义，tool 实现，
   `ToolExecutor` 只调用接口。**选这条**：没有新 Bean、没有装配变化，`resolve()` 已经在读文件算 after，
   预览直接复用同一次读，不多一次 IO。

`TargetVersionResolver.preview(toolName, rawArgumentsJson)` 的默认实现返回 `Optional.empty()`，
因此 `HttpTargetVersionResolver` / `ShellTargetVersionResolver` / `NotifyTargetVersionResolver` 与
`CompositeTargetVersionResolver` 的兜底路径**零改动、零行为变化**；`CompositeTargetVersionResolver` 只转调被选中的 delegate。

## Phase 0：研究结论（就地记录，不单独出 research.md）

- **D-01 真实文件用例的模块归属**：放 `sableos-tool`。`ArchitectureTest` 禁止 core 依赖 tool，且哈希口径单点要求复用生产解析器。
- **D-02 配置覆盖怎么测**：`InteractionProperties` 现在没有 `toPolicy()`，配置值到策略的转换藏在
  `InteractionConfiguration` 的 `@Bean` 方法里，只能起整个 Spring 上下文才能测。抽 `toPolicy()` 后可以用
  `ApplicationContextRunner` 只绑属性（`@EnableConfigurationProperties`），既快又不依赖整个运行时。
  **这是生产代码的唯一非预览改动**，且是纯提取，行为不变（`InteractionConfiguration` 改为调用它）。
- **D-03 预览的截断判定**：`truncatePreview` 的标记是私有的（`TRUNCATION_MARKER`）。不改它——在 `ApprovalPreview`
  里用「`preview.length() > maxBytes` 且 diff 长度 ≠ preview 长度」判定，或更直接：比较 `preview` 是否以标记结尾，
  标记文本由 `UnifiedDiffGenerator` 暴露为公共常量。**选暴露常量**：注释已写明「截断后追加固定标记，保证可识别」，
  把它从 `private` 提到 `public static final` 才让「可识别」对外成立（前端与后端都能据此判定）。
- **D-04 脱敏作用域**：`SensitiveDataSanitizer` 已能命中 `password=…` / `sk-…` / Bearer / 私钥块。预览只是把
  diff 文本丢给它，不需要新正则。脱敏发生在**截断之前**。
- **D-05 不改判定顺序**：预览在 `executeInteractive`（挂起前）生成，`executeApproved` 一行不动。
- **D-06 前端**：`InteractionDrawer.vue` 用 `<pre>` + 文本节点渲染，逐行给 `+` / `-` 着色（CSS 类名按行首字符判定），
  禁 `v-html`；截断时显示「预览已截断」，脱敏时显示「敏感值已隐藏」。

## Phase 1：设计交付物

- 数据形状：见上文「数据形状」小节（不新增表 / 不新增列）。
- 契约变化：`RunInteractionView` 增加 5 个字段（`diffPreview`、`diffPreviewTruncated`、`diffPreviewRedacted`、
  `diffFingerprint`、`previewMaxBytes`）。**新增字段不破坏 5 字段响应信封**（那是 `ApiResponse`，与 DTO 无关）。
- 前端类型：`RunInteractionView` TS 接口同步加 5 个可空字段。
- 快速验证：见 tasks.md 的「完成判据」。

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| 预览让审批载荷超过 `prompt_payload_json` 的可用体积 | `maxPreviewBytes` 默认 8192，可用 `sableos.filechange.max-diff-preview-bytes` 下调；载荷总量约 10 KB 量级，SQLite `TEXT` 无实际限制 |
| 大文件 diff 计算耗时（LCS 上限 1,000,000 格） | 025 既有退化路径（全量替换单块）已在 `UnifiedDiffGenerator` 里；预览只是多渲染一次，与提交时同一成本 |
| `TargetVersionResolver` 增加默认方法影响既有实现 | 默认实现返回 `Optional.empty()`，四个既有解析器与组合器零改动；`ToolExecutorApprovalTest` 的 15 条用例不动断言 |
| 前端预览误把 diff 当 HTML 渲染 | 只走文本节点，`v-html` 在项目里是禁用项 |

## 回滚影响

无迁移、无 schema 变化。回退只需还原 4 个生产文件与 2 个前端文件；`prompt_payload_json` 里多出来的键
对旧代码是未知字段（APPROVAL 载荷本来就没有解析器读它），不影响重启恢复与对账。
