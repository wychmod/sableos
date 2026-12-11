# Implementation Plan: 工具审计入库前的参数最小化

**Branch**: `wychmod/spec-048` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/048-audit-argument-minimization/spec.md`

## Summary

一条主线：**`tool_invocations.input_json` 从「入参原文」收紧为「按工具白名单最小化后的参数摘要」**。

1. **规则本体** 新增 `com.sableos.core.security.ToolAuditArgumentMinimizer`（core，无 IO、纯函数）：
   一张不可变的 `Map<toolName, Set<保留字段>>` 白名单 + `DEFAULT_UNKNOWN` 保守规则；输出一个固定的
   `{toolName, paramsHash, ...保留字段, redactedKeys}` JSON。保留字段值再经既有 `SensitiveDataSanitizer` 擦一遍。
   `paramsHash` 复用 `CompositeTargetVersionResolver.paramsHash`（022 的唯一实现），保证与审批同源。
2. **写入收口** `JpaToolInvocationAuditor.save` 在 `setInputJson` 之前调最小化器。这是唯一真正写库的点，
   `ToolExecutor`、`ToolInvocationFileChangeAuditSink`、`ToolInvocationEvidence`、`CliChannel` 四条路径一次覆盖
   （FR-014）。`inputJson == null` 保持 `null`。
3. **查询投影** `ToolInvocationAuditRecord` 增加 `inputMinimized` / `inputSummary` 两个字段，
   `JpaRunAuditReader` / `JpaSessionAuditReader` 在读出时判定；`ToolInvocationAuditView` 同步加两个字段，
   `AuditQueryApiController` / `RunApiController` / `WorkOrderApiController` 三个映射器补参。历史行
   `inputMinimized=false` 且 `inputSummary=null`（FR-013 / FR-017）。

**零新增迁移、零新增依赖、零新增配置键。**

## Technical Context

**Language/Version**: JDK 21（源码与字节码锁定 21；不用 record pattern / pattern switch，PMD 6.55 按 17 级解析）

**Primary Dependencies**: Spring Boot 3.5.16、Jackson 2（`com.fasterxml.jackson.databind`）；**无新增依赖**

**Storage**: SQLite（默认）+ PostgreSQL 双轨 Flyway（**本规格不新增迁移**，只改 `input_json` 的写入内容）

**Testing**: JUnit 5 + AssertJ + Mockito（core / tool）、`@SpringBootTest` + 真 SQLite + 真 Flyway（storage / boot）

**Target Platform**: 单二进制 fat JAR，Windows / Linux 开发机

**Project Type**: Maven 多模块单体后端 + 管理台 SPA（仅类型定义同步，无页面改动）

**Performance Goals**: 最小化是每工具调用一次的纯内存 JSON 变换（解析 + 字段拷贝 + 一次 SHA-256），
与既有的 `summarizeArguments` 同量级；不含 IO、不额外读盘。

**Constraints**:

- 规则必须是**可枚举白名单**（工具 → 保留字段），禁止启发式
- `paramsHash` 必须与 022 同值：复用 `CompositeTargetVersionResolver.paramsHash`，不复制算法
- `sableos-core` 不得 import `sableos-tool`（`ArchitectureTest` 红线）；白名单里只出现**工具名字符串**
- 不改 `ToolInvocationAuditor` 接口签名（FR-018）
- 历史行不迁移、不回填
- CRLF 净化保持 `value.replaceAll("[\r\n]", "_")` 字面写法

**Scale/Scope**: 3 个用户故事；core 1 个新类 + 1 个记录类型；storage 1 个写入点 + 2 个读取器；web 1 个 DTO + 3 个映射器；前端 1 个 TS 接口；新增测试 27 条（core 18 / storage 7 / boot 2）

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章条款 | 本规格的符合性 |
| --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 只用 JDK 21 既有 API（`JsonNode`、`MessageDigest` 经既有 `sha256`）；无新运行时依赖 |
| II. 自实现 ReAct | ✅ 不触碰 `ReActLoop` / `ToolExecutor` 的执行语义；只改审计写入内容 |
| III. Spring AI 只用一半 | ✅ 不引入任何自动 tool 执行；最小化是纯内存变换 |
| IV. Provider 显式映射 | ✅ 不涉及 |
| V. Tool 三档且只有一个模块 | ✅ 规则按**工具名字符串**枚举，core 不 import `sableos-tool`；MCP 远端工具走 `DEFAULT_UNKNOWN` |
| VI. 审计 day one 落库 | ✅ **强化**：审计仍逐次落库，且落库内容不再自身成为泄露面（本规格正是这条原则的补强） |
| VII. Sandbox 接口先行 | ✅ 不改沙箱；最小化在落库前发生，不改变任何边界校验 |
| VIII. 范围收敛 | ✅ 只在既有 `tool_invocations` 上收紧写入内容，不新增表 / 端点 / 配置 |
| IX. 每个 user story 可演示 | ✅ US1（DB 无明文）/ US2（对账仍成立）/ US3（HTTP 响应无明文）各有独立自动化验收 |

**判定：通过。** 无宪章冲突，Complexity Tracking 为空。

## Project Structure

### Documentation (this feature)

```text
specs/048-audit-argument-minimization/
├── spec.md              # 本规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

（不单独产出 `research.md` / `data-model.md` / `contracts/`：本规格不新增实体、不新增端点、不改表结构；
数据形状变化写在下面的「最小化输出形状」一节，白名单写在「白名单表」一节。）

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── security/ToolAuditArgumentMinimizer.java       # 新增：白名单 + 输出形状 + paramsHash + 二次脱敏
├── run/RunAuditReader.java                        # 改：ToolInvocationAuditRecord 加 inputMinimized / inputSummary
└── security/SensitiveDataSanitizer.java           # 不改（复用其 REDACTED 与规则集合）

sableos-storage/src/main/java/com/sableos/storage/
├── JpaToolInvocationAuditor.java                  # 改：save 在 setInputJson 前调最小化器（唯一写库收口）
├── ToolInvocation.java                            # 不改（列映射不变）
├── JpaRunAuditReader.java                         # 改：toTool 计算 inputMinimized / inputSummary
└── JpaSessionAuditReader.java                     # 改：toTool 同上

sableos-web/src/main/java/com/sableos/web/
├── api/dto/ToolInvocationAuditView.java           # 改：加 inputMinimized / inputSummary
├── api/AuditQueryApiController.java               # 改：toTool 补两个字段
├── api/RunApiController.java                      # 改：toTool 补两个字段
└── api/WorkOrderApiController.java                # 改：toTool 补两个字段

sableos-web/src/main/frontend/src/
└── types/api.ts                                   # 改：ToolInvocationAuditView 加两个字段（无页面改动）

sableos-core/src/test/java/com/sableos/core/security/
└── ToolAuditArgumentMinimizerTest.java            # 新增：白名单逐工具 / 未知工具 / 凭据 / 非法 JSON

sableos-storage/src/test/java/com/sableos/storage/
├── ToolInvocationArgumentMinimizationTest.java    # 新增：真 SQLite 落库断言（US1 / US2）
└── ToolInvocationRepositoryTest.java              # 改：既有两条断言按新形状更新（见「兼容性」）

sableos-boot/src/test/java/com/sableos/boot/
└── AuditArgumentMinimizationIT.java               # 新增：整机 HTTP 三处一致（US3，无 @Tag）
```

**为什么收口在 storage 而不是 `ToolExecutor`**：`tool_invocations` 的写入有四个来源——
`ToolExecutor.audit(...)`、`ToolInvocationFileChangeAuditSink.recordRollback(...)`、
`ToolInvocationEvidence.recordSkipped(...)`、`CliChannel.recordDeniedShortcut(...)`。只用 `ToolExecutor`
补一遍会漏三条，而 `JpaToolInvocationAuditor.save` 是唯一物理写库点，一次覆盖全部。规则本体仍在 core
（storage 已依赖 core，方向合法；core 不引入 storage 类型）。

## 最小化输出形状

落库的 `input_json` 是一个固定形状的对象（键序稳定，便于断言与人工阅读）：

```json
{
  "toolName": "edit_file",
  "paramsHash": "3f8a…（64 位小写 hex，与 022 paramsHash 同值）",
  "targetPath": "C:/ws/notes.txt",
  "operation": "replace",
  "editCount": 1,
  "redactedKeys": ["newString", "oldString"],
  "minimized": true
}
```

各字段含义与生成规则：

| 键 | 何时出现 | 来源 |
| --- | --- | --- |
| `toolName` | 恒有 | 审计行的 `tool_name` 列（已是独立列，这里冗余一份便于 JSON 自解释） |
| `paramsHash` | `inputJson` 非 null 且能计算时 | `CompositeTargetVersionResolver.paramsHash(toolName, rawArgumentsJson)`，**原文**算 |
| 保留字段 | 按白名单 | 见「白名单表」，值经 `SensitiveDataSanitizer` 擦过 |
| `operation` | 白名单声明时有 | 工具语义化的动作名（`write` / `replace` / `replace-all` / `exec` / `http-post` …） |
| `editCount` / `lineCount` / `argumentCount` | 白名单声明时有 | 计数摘要，不含量 |
| `redactedKeys` | 有键被隐藏时 | 被白名单拒绝的顶层键名 + 命中凭据关键字的键名（键名本身也过脱敏） |
| `minimized` | 恒有（本规格后写入的行） | 固定 `true`；读取侧靠它判定「这行是最小化形态」 |

**为什么 `minimized: true` 是行内标记而不是靠时间戳猜**：历史行没有这个键，读取侧判 `false` 即可，
不需要知道本次改动是哪天上线的。迁移到 PostgreSQL 回放时也一致（数据在库里，不在代码里）。

**为什么判定要求「三键齐全」而不是只看 `minimized: true`**：历史行的内容就是模型给我们的原始入参，
模型可以自己写出 `{"minimized": true}`。若读取侧只认这一个键，那种历史行就会被判成「已最小化」，然后
把原始入参当作 `inputSummary` 回显出去——一个由数据本身触发的 fail-open。因此 `isMinimized` 同时要求
`minimized:true`、非空 `paramsHash` 与非空 `operation`（本规格的两种输出形状恒带这三键）。

**为什么 `paramsHash` 用原文算**：审批 022 绑定的是模型给出的原始入参（`ResolvedTarget.paramsHash`），
审计侧要用同一算法、同一输入才能证明「审批参数 == 审计参数」。用最小化后的内容算会得到另一个指纹，
对账就断了（FR-010）。

## 白名单表（可枚举，代码内维护）

> 规则表放在 `ToolAuditArgumentMinimizer` 内的一个不可变 `Map<String, Rule>`。新增内置工具必须在此登记，
> 否则落 `DEFAULT_UNKNOWN`（只留键名，功能上安全但摘要不可读）。

| 工具名 | 保留字段 | 计数 / 摘要 | 说明 |
| --- | --- | --- | --- |
| `write_file` | `path` | `operation=write`、`contentChars` | **隐藏 `content`** |
| `edit_file` | `path` | `operation=replace`、`newStringChars` | **隐藏 `oldString` / `newString`** |
| `multi_edit` | `path` | `operation=multi-replace`、`editCount` | **隐藏 `edits[*].oldString` / `.newString`**，保留每条 `replaceAll` 的布尔汇总 |
| `read_file` | `path`、`offset`、`limit` | `operation=read` | 行范围本身是对账所需（读到哪里） |
| `list_dir` | `path` | `operation=list` | — |
| `grep` | `path`、`pattern` | `operation=grep` | `pattern` 是查询条件、不是文件内容；仍过脱敏 |
| `glob` | `path`、`pattern` | `operation=glob` | 同上 |
| `shell` | `executable`、`arguments` | `operation=exec`、`argumentCount` | argv 按待办要求保留为摘要，**逐项过脱敏**（`--token=…` 这类） |
| `http_get` / `web_fetch` | `url`（去 query 后的 host+path） | `operation=http-get` | query 里的凭据不落库（复用 `stripQuery` 语义） |
| `http_post` | `url`（去 query） | `operation=http-post`、`bodyChars` | **隐藏 `body`** |
| `notify` | `channel` | `operation=notify`、`contentChars` | **隐藏 `content`** |
| `save_memory` | `scope` | `operation=save-memory`、`contentChars` | **隐藏 `content`**（记忆正文） |
| `recall_memory` | `keyword` | `operation=recall-memory` | 关键词过脱敏 |
| `web_search` | — | `operation=web-search`、`queryChars` | 搜索词是操作摘要，不回显原词（可含个人信息） |
| `ask_user` | — | `operation=ask-user`、`questionChars` | 隐藏问题正文 |
| `todo_write` | — | `operation=todo-write`、`todoCount` | 隐藏每项 `content` |
| `read_todos` | — | `operation=read-todos` | 无参 |
| `read_tool_result` | `refId`、`offsetChars`、`maxChars` | `operation=read-tool-result` | 引用 ID 是对账键 |
| `load_skill_body` | `skillName` | `operation=load-skill` | — |
| `discover_tools` | `query`、`limit` | `operation=discover-tools` | — |
| `delegate_task` | `targetProfileName` | `operation=delegate`、`taskTitleChars`、`taskPromptChars` | **隐藏 `taskTitle` / `taskPrompt`** |
| `query_work_order` | `workOrderId` | `operation=query-work-order` | — |
| `team_task_list` | `scopeId` | `operation=team-task-list` | — |
| `team_task_create` | `scopeId`、`scopeType`、`taskId` | `operation=team-task-create`、`titleChars` | **隐藏 `title` / `description`** |
| `team_task_claim` | `taskId`、`expectedVersion` | `operation=team-task-claim` | — |
| `team_task_update` | `taskId`、`expectedVersion`、`status` | `operation=team-task-update` | **隐藏 `blockedReason`** |
| `file_change_rollback` | `runId`、`changeId` | `operation=rollback` | 回退审计的另一形状（见下） |
| **默认（未登记 / MCP 远端）** | **无** | `operation=unknown` | 只留 `toolName` + `paramsHash` + `argumentKeys`（键名清单），**零值** |

**`file_change_rollback` 的例外**：`ToolInvocationFileChangeAuditSink` 写入的 `inputJson` 已经是
`{"runId":…, "changeId":…}` 这种**自造**结构（不是模型入参），不是待办要求隐藏的对象。为保持回退对账
（025 的唯一键），该工具走一条显式的「原样保留 + 脱敏」规则，而不是 `DEFAULT_UNKNOWN`。

**隐藏键名如何报告**：被拒绝的顶层键名汇总进 `redactedKeys`（键名本身过 `SensitiveDataSanitizer`，
因为键名也可能塞秘密），让读审计的人知道「这里曾有一个 `content` 字段，值已隐藏」，而不是看上去像参数根本不存在。

## 字段级判定顺序

```text
minimize(toolName, rawArgumentsJson):
  1. rawArgumentsJson == null         → 返回 null（保持"无入参"语义，不补 {}）
  2. 解析失败（非 JSON 对象）          → 返回 {toolName, paramsHash=原文哈希, operation=unparsed, minimized=true}
                                        —— 不落原文，避免"非法 JSON 直接穿透"
  3. 命中白名单规则                   → 按 Rule 抽取保留字段 + 计数
  4. 未命中                           → DEFAULT_UNKNOWN：只留 toolName / paramsHash / argumentKeys(脱敏后)
  5. 任一保留字符串值 → sanitizer.sanitize(...)   （patch 进正文的秘密在这一步被擦）
  6. 计算 paramsHash（始终基于**原文 rawArgumentsJson**）
  7. 序列化固定键序 → 落库
```

**第 2 条为什么这样做**：既有 `ToolExecutorTest` 有一条「入参非法 JSON」，当前落的是原文 `"{not-json"`。
原文可能含半截 token；落到 `operation=unparsed` + 原文哈希，既不丢「这次调用确实发生了」的事实，
也不把原文写进库。

## 兼容性核对（逐项，写进 acceptance-report）

| 下游 | 依赖什么 | 本规格的影响 |
| --- | --- | --- |
| `RunSummary`（035 五项计数） | `execution_mode` / `tool_call_id` / `success` | **零影响**：不读 `input_json` |
| 管理台审计页（`AuditPage.vue`） | `ToolInvocationAuditView` 的既 10 个字段 | **加字段不破坏**：表格按字段名取值，新增字段不渲染；TS 接口补两字段 |
| 025 未覆盖变更探测（`JpaUncoveredChangeDetector`） | `tool_name` / `tool_call_id` | **零影响**：不读 `input_json` |
| 025 回退（`file_change_rollback`） | 行存在性 + `run_id` / `tool_call_id` | **零影响**；`input_json` 由显式规则原样保留 |
| 022 回写 `executionToolInvocationId` | `tool_invocations.id` | **零影响**：主键未变 |
| 023 工单下钻（`WorkOrderApiController`） | `ToolInvocationAuditRecord` | **只多两个字段**：`inputMinimized` / `inputSummary` |
| 030 试跑报告（`PreflightReportAssembler`） | `success` / `errorMessage` / `executionMode` | **零影响**：不读 `input_json` |
| 018 `/api/v1/runs/{runId}` | `ToolInvocationAuditRecord` | **只多两个字段** |
| 既有测试 `ToolExecutorTest` | `entry.inputJson()` 等于原始 JSON（mock auditor 收到什么） | **零影响**：最小化在 storage 落库时发生，`ToolExecutor` 交给 auditor 的仍是原始入参 |
| 既有测试 `ToolInvocationRepositoryTest` | `getInputJson()` 等于 `{"city":"bj"}`（真 SQLite 往返） | **需要改**：改为断言最小化形状（含 `minimized=true` / `paramsHash` / 无 `city` 值） |
| `SandboxViolationAuditTest` / `ParallelToolDispatcherTest` 等桩 | 只收 `inputJson` 参数、不断言内容 | **零影响** |

> **测试改动的口径**：`ToolInvocationRepositoryTest` 的改动**不是削弱断言**——原来的断言钉的是「原文进出」，
> 那正是本规格要消除的行为；新断言钉的是「最小化后仍含对账字段」并显式断言原文不再出现。改动会在
> acceptance-report 里逐条列出，避免被误读成「为了让测试变绿而放宽」。

## Phase 0：研究结论（就地记录，不单独出 research.md）

- **D-01 收口位置**：storage `JpaToolInvocationAuditor.save`。四条写入路径归一，规则在 core。
- **D-02 白名单是代码，不是配置**：规则属于安全不变量，配置化等于允许运维把白名单放宽成"全部保留"；
  待办要求的是「可枚举的白名单」而不是「可配置的白名单」。
- **D-03 `paramsHash` 复用既有实现**：`CompositeTargetVersionResolver.paramsHash` 已是 022 的唯一实现，
  035 的重复失败判定也复用它。复制第二份会让「审批 / 重复失败 / 审计」三处指纹各算各的。
- **D-04 `minimized` 行内标记**：读取侧判定"是否已最小化"必须靠行内容，不能靠上线时间戳（对历史数据
  不可靠，且 PG 回放时环境时钟不同）。
- **D-05 未知工具 fail-closed 到「只留键名」**：MCP 远端工具名不可预测（`mcp__server__tool`），
  白名单不可能枚举完；保守默认保证「不认识 = 不落值」。
- **D-06 读取侧也要过脱敏**：`inputSummary` 是把 DB 里的 JSON 原样回显，理论上已最小化；但读取侧再过一遍
  `sanitize` 是零成本的纵深防御（`JpaRunAuditReader` 对 `errorMessage` 已有同样先例）。
- **D-07 前端只改类型**：管理台不渲染 `input`，加字段不产生 UI 变化；`vue-tsc --noEmit` 仍要跑，
  否则类型与后端漂移不会被发现。

## Phase 1：设计交付物

- 数据形状：见「最小化输出形状」与「白名单表」。
- 契约变化：`RunAuditReader.ToolInvocationAuditRecord` 与 `ToolInvocationAuditView` 各加两个字段。
  **不破坏 5 字段响应信封**（那是 `ApiResponse`，与 DTO 无关）。
- 前端类型：`ToolInvocationAuditView` TS 接口加 `inputMinimized: boolean`、`inputSummary: string | null`。
- 快速验证：见 tasks.md 的「完成判据」。

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| 最小化后审计可读性下降（看不到入参就查不出问题） | 保留目标路径 / 指纹 / 计数；指纹可比对「同参数重复调用」；失败原因仍在 `error_message` 列 |
| 白名单漏登记新工具 → 摘要退化为「只有键名」 | 这是安全方向；新增工具时在 `ToolAuditArgumentMinimizerTest` 的「全部内置工具都有显式规则」用例里加一行即可被发现 |
| 历史行与新行形状不同，查询侧需要分支 | `inputMinimized` 标记显式区分，读取侧不猜 |
| `paramsHash` 计算引入额外 CPU | 一次 SHA-256 + 一次 JSON canonical 序列化；与既有审批路径同量级（审批已经算过一次，但审计侧不能复用运行期内存对象——落库必须自洽） |
| 非法 JSON 入参的原文不再可得 | 有意取舍：原文可能含半截 token；`operation=unparsed` + 原文哈希保留「发生过非法入参」这一事实 |

## 回滚影响

无迁移、无 schema 变化。回退只需还原 4 个生产类（含新增的 1 个）与 1 个前端类型文件；新写入的
`input_json` 对旧代码是「未知形状的 JSON 文本」——旧代码只要不解析它就不受影响，而旧代码本来就不解析它
（`input_json` 在读取侧从未被反序列化）。历史行不参与任何回退动作。
