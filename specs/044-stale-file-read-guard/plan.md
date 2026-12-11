# 实施计划 · 旧文件读取结果与当前文件内容的区分

**Feature** `044-stale-file-read-guard` · **工作分支** `wychmod/spec-044`（worktree `spec-044`）· **日期** 2026-12-11 · **输入** [规格](spec.md)

## Summary

一条主线：**让每次读取自带版本，让组装期只对「这次真要发出去」的结果核验，让过期结论只出现在模型可见副本上。**

1. **记录（写入侧）**：`FileTools.readFile` 成功后把本次读取的 `(path, realPath, 行范围, sha256, size, at, toolCallId)`
   编码成固定标记追加到返回文本尾部。`toolCallId` 由 `ToolExecutor` 通过普通 `ThreadLocal`（`ToolInvocationContext`）
   置入；`FileVersion` 优先取 025 的受保护提交器（保持哈希口径单点），无保护装配时退化为 `FilePaths` 只读快照。
2. **核验（组装侧）**：`PromptBuilder` 在渲染每条 `TOOL` 消息时解析尾部元信息 → **剥离**（机读数据不进上下文）→
   用 `ReadStalenessChecker.statusOf(记录摘要, 当前版本)` 判四态。同一 `realPath` 在一次组装内只读一次盘
   （`BudgetContext` 内的 `HashMap` 缓存）。未装配核验器 → `UNVERIFIABLE`。
3. **呈现（模型可见副本）**：`StaleReadNotice` 给出三条固定中文前缀，`UNCHANGED` 返回 `null`（不加任何文本）。
   只改传给模型的字符串，`Session` / `tool_invocations` 一行不动。

**不新增 Flyway 迁移、不改审计表、不新增依赖、不新增配置键。**

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21、Spring Boot 3.5.16、Maven 多模块；core 不依赖 `sableos-tool`（`ArchitectureTest` 红线） |
| 记录载体 | 工具返回文本尾部 `<!-- sableos:read path=..realPath=..lines=..sha=..size=..at=..call=.. -->`；与 027 的 `<!-- sableos:mem ... -->` 同族但独立前缀 |
| 编码 | 值统一百分号编码（保留 `A-Za-z0-9-._~`），避开 Spring AI 外层 JSON 序列化对引号 / 反斜杠的二次转义 |
| 调用关联 | `ToolInvocationContext`（普通 `ThreadLocal`，**非** `InheritableThreadLocal`），`ToolExecutor.withAgentContext` 置入、`finally` 清除 |
| 版本口径 | 复用 025：`FileVersion` + `FilePaths.sha256`（64 KiB 流式）+ `FilePaths.resolveRealPath` / `normalize`；**不写第二套哈希** |
| 核验端口 | core `ReadStalenessChecker` + `ReadVersionProbe`；生产实现 `SandboxFileReadStalenessChecker`（tool）+ `FileSystemReadVersionProbe`（core），boot 装配 |
| 去重 | `BudgetContext.currentFile(realPath)` 缓存；固定条数路径用局部 `probeCache`。key 为规范化真实路径 |
| 摘要比较 | `MessageDigest.isEqual`（常量时间），避开 findsecbugs 的 `IMPROPER_UNICODE` 与 SpotBugs 的 `UNSAFE_HASH_EQUALS` |
| 测试与门禁 | JUnit 5 + AssertJ + `@TempDir` + `@SpringBootTest` 端到端；Spotless / Checkstyle / P3C / PMD / SpotBugs / CI OWASP |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I. JDK 21 / Boot 3 单体 | 只用 JDK 21 既有 API（`Path`、`Instant`、`ByteArrayOutputStream`），无新运行时依赖 | 四个新类均为纯 JDK 实现，零第三方 import |
| II. 自实现 ReAct | 不触碰 `ReActLoop` / `AgentService` | 只改上下文组装与工具返回，循环结构未动 |
| III. Spring AI 只用一半 | 不引入任何自动 tool 执行 | 元信息由本仓自己追加与剥离 |
| IV. Provider 显式映射 | 未触碰 | 未触碰 |
| V. Tool 单模块 | 生产核验器落在 `sableos-tool`；core 只留端口与接口 | `ArchitectureTest` 通过（core 不 import tool） |
| VI. 审计 day one 落库 | 审计原文保留完整结果（含元信息），组装期只改模型副本 | 端到端用例断言 `tool_invocations.result_json` 仍含原文 |
| VII. Sandbox 接口先行 | 组装期读盘经 `PathBoundaryChecker.verifyRead`（沙箱白名单 ∩ 活动任务工作区） | 权限收回 → `UNVERIFIABLE`，不放大边界 |
| VIII. 范围收敛 | 无新配置键、无新迁移、无前端 | 同左；`PromptBuilder` 只多一个可空构造参数 |
| IX. 每个 user story 可演示 | US1 / US2 / US3 各有独立用例 | 见 tasks.md 与验收报告 |

**判定：通过。** 代码不引入 `synchronized` 包裹阻塞调用、不引入 `InheritableThreadLocal`、不新增 `TaskDecorator`；
跨线程传播仍只经 `RuntimeContextSnapshot`（本规格不新增任何跨线程传播面）。

## Project Structure

### 规格产物

```text
specs/044-stale-file-read-guard/
├── spec.md
├── plan.md
├── tasks.md
└── acceptance-report.md
```

（无 `research.md` / `data-model.md` / `contracts/`：不新增实体表、不新增对外 API，数据形状变化就地写在
「元信息格式」小节。）

### 实施落点

| 模块与路径 | 改动 |
| --- | --- |
| `sableos-core/.../filechange/ReadVersionRecord.java` | 新增：单次读取的版本记录（record） |
| `sableos-core/.../filechange/ReadFileVersionTag.java` | 新增：元信息编解码（`append` / `parse` / `strip`，百分号编码，损坏不剥离） |
| `sableos-core/.../filechange/ReadVersionProbe.java` | 新增：读磁盘当前版本的端口 |
| `sableos-core/.../filechange/FileSystemReadVersionProbe.java` | 新增：复用 `FilePaths` + 可选边界校验的生产探针 |
| `sableos-core/.../prompt/ReadStalenessChecker.java` | 新增：核验端口 + `CurrentFile` + `Verification` 四态 + `statusOf` |
| `sableos-core/.../prompt/StaleReadNotice.java` | 新增：三条固定前缀 + `format` / `stripMeta` |
| `sableos-core/.../tool/ToolInvocationContext.java` | 新增：当前 `toolCallId` 的 `ThreadLocal` |
| `sableos-core/.../tool/ToolExecutor.java` | 改：`withAgentContext(toolCallId, ...)` 置入 / 清除调用标识 |
| `sableos-core/.../prompt/PromptBuilder.java` | 改：12 参构造器（可选核验器）、`modelVisibleToolContent`、`BudgetContext` 去重缓存、固定条数路径同步 |
| `sableos-core/.../prompt/ProviderBackedSessionSummarizer.java` | 改：摘要输入剥离元信息 |
| `sableos-tool/.../builtin/FileTools.java` | 改：`recordVersion` 返回本次 `FileVersion`；`withReadVersion` 追加元信息 |
| `sableos-tool/.../filechange/SandboxFileReadStalenessChecker.java` | 新增：`ReadVersionProbe` → `ReadStalenessChecker` 适配 |
| `sableos-boot/.../filechange/FileChangeConfiguration.java` | 改：装配 `ReadVersionProbe` / `ReadStalenessChecker` 两个 Bean |
| `sableos-boot/.../react/ReactConfiguration.java` | 改：`ObjectProvider<ReadStalenessChecker>` 可选注入 `PromptBuilder` |
| 测试 | core `ReadFileVersionTagTest`（5）/ `PromptBuilderStaleReadTest`（7）/ `ToolExecutorTest` +1；tool `SandboxFileReadStalenessCheckerTest`（6）/ `FileToolsTest` +2（既有断言改用 `bodyOnly()` 剥离）；boot `StaleFileReadEndToEndTest`（1） |

## 元信息格式（不新增实体表，只说明文本形状）

```text
<read_file 原有正文>

<!-- sableos:read path=<enc> realPath=<enc> lines=1-2000 sha=<64 hex> size=<n> at=<ISO-8601> call=<enc> -->
```

- `path`：模型请求的路径原文；`realPath`：`FilePaths.normalize(resolveRealPath(...))` 口径（去重与核验的 key）。
- `lines`：本次返回的行范围（1 起算、含末行）。空文件 / 越界时 `end = start - 1` 或等值，只作诊断用。
- `call`：`ToolInvocationContext.currentToolCallId()`；直接调用工具（无执行器上下文）时为 `-`（解码为 `null`）。
- 解析失败（缺 `realPath`、无终结符等）→ `Optional.empty()` → **原样返回，绝不剥离**，避免静默吞掉文件正文。
- 外层 JSON 编码态（`\n` 两个字符）由 `stripPrefix` 兼容，两种形态都能正确剥离。

## 核验与呈现口径

```text
对每条 TOOL 消息（组装时真正要发出的）：
  1. 不是 read_file → 原样（但仍要经过 render 的角色前缀）
  2. parse(content) 为空（旧会话）→ 原样，不读盘
  3. body = parsed.strippedContent()；record = parsed.record()
  4. checker == null → 返回 body（不核验）
  5. current = probeCache.computeIfAbsent(record.realPath(), checker::currentFile)
  6. verification = statusOf(record.sha256(), current)
  7. notice = StaleReadNotice.format(verification, record.path(), startLine, endLine)
  8. notice == null ? body : body + "\n" + notice
```

### 关键点

- **「原子性」在单元层**：`renderUnit` 仍以 `HistoryUnit` 为单位输出，工具配对结构不变；只换 TOOL 分支的正文。
- **去重键是 `realPath`**：同一路径两次读取 → 两次 `statusOf`，一次 `currentFile`。
- **未变逐字节一致**：`UNCHANGED` 时直接返回 `body`，而 `body` 就是剥离元信息后的原正文；`render` 的角色前缀与
  044 之前一致，因此拼出的文本与改动前相等（有回归用例钉住）。
- **摘要请求同样剥离**：`ProviderBackedSessionSummarizer.render` 的 TOOL 分支包一层 `stripMeta`，
  避免机读元信息进入摘要模型的输入。

## Phase 0：研究结论（就地记录）

- **D-01 记录载体**：选返回文本（方案 ①）。理由见 spec Clarifications 第一条；`sessions.messages_json` 一字不动。
- **D-02 编码**：百分号编码 `key=value`。验证过 Spring AI 的 `AnnotatedToolAdapter` 会对 `String` 返回值再 JSON 序列化，
  但 `%` / `=` / 空格 / `-` 在 JSON 字符串里不转义，标记文本两种形态下同形。
- **D-03 为什么新端口而不是直接用 `FileVersionTracker`**：tracker 按路径保留最新一条；需要「每次读取一份」，故新增
  `ReadVersionRecord` + 文本载体，而**哈希计算复用** `FilePaths.sha256`。
- **D-04 边界**：组装期读盘必须过同一套 `PathBoundaryChecker`（`FileSystemReadVersionProbe` 调 `verifyRead`），
  否则「核验」会成为绕过沙箱的旁路读。
- **D-05 计时常量**：`MessageDigest.isEqual` 比较十六进制摘要，规避 findsecbugs / SpotBugs 两条告警且语义不变。
- **D-06 空文件 / 越界读取也要版本化**：它们同样是「这次读到的内容」（空），后续文件出现内容就应判 `CHANGED`。
- **D-07 失败读取不版本化**：`IllegalArgumentException` 由执行器收成失败结果，没有正文本可供核验。

## Phase 1：设计交付物

- **数据形状**：见「元信息格式」小节；无新表、无新列。
- **契约变化**：
  - `FileTools.readFile` 的返回文本尾部多一段注释（对外可见，但由本仓自有工具产生与消费）。
  - `PromptBuilder` 新增 12 参构造器；11 参委托并传 `null`，既有调用点无需改动。
  - `ToolExecutor.withAgentContext` 增加 `toolCallId` 参数（private，无对外契约变化）。
- **装配**：`FileChangeConfiguration` 产出两个 Bean；`ReactConfiguration` 用 `ObjectProvider` 可选注入，
  保证不装配文件保护的轻量上下文（单测切片）仍能启动。
- **快速验证**：见 tasks.md 的「完成判据」。

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| 元信息被模型看到、浪费上下文 | 送模型前一律剥离（`parse` 成功才剥离）；摘要请求同样剥离 |
| 组装期 IO 拖慢 prompt 组装 | 只核验「本次要发出的」结果；同 `realPath` 只读一次；64 KiB 流式哈希；失败即 `UNVERIFIABLE` 不重试 |
| 核验绕过沙箱 | `FileSystemReadVersionProbe` 先 `boundaryChecker.verifyRead` 再读；拒绝 → 空 → `UNVERIFIABLE` |
| 旧会话被误标 | 无元信息 → 不解析、不读盘、不加标注（有用例） |
| 未变时提示词漂移 | `UNCHANGED` 返回正文本身；逐字节回归用例钉住 |
| 元信息损坏导致正文丢失 | `parse` 失败 → 原样返回；`ReadFileVersionTagTest` 有专门用例 |

## 回滚影响

无迁移、无 schema 变化、无配置变化。回退只需还原 9 个生产文件与 3 个测试文件；已写入的旧结果里多出的尾部注释
对 044 之前的代码是普通文本（旧 `PromptBuilder` 会把它原样送进模型，但只是多一行注释，不影响解析与审计）。
