# Tasks — 旧文件读取结果与当前文件内容的区分（044-stale-file-read-guard）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-013 拆分。顺序是「先立协议 → 再写入 → 再核验 → 再装配 → 最后端到端」，
> 因为写入侧与核验侧共享 `ReadFileVersionTag` 的格式约定。每步跑 `mvn -B -pl <module> test -Dtest=<Class>`。

## 1. 开工与核对（H0）

- [x] T001 核对基线：`PromptBuilder` 的两条组装路径（`build` 固定条数 / `buildWithBudget` 预算）、
      `HistoryUnit` 的配对语义、`FileTools.readFile` 的返回形态、025 的 `FileVersion` / `FilePaths.sha256` /
      `FileVersionTracker` 分工、`ToolExecutor.withAgentContext` 的上下文置放位置、`AnnotatedToolAdapter`
      对 `String` 返回值的 JSON 再序列化行为。确认**零新增迁移、零新增依赖、零新增配置键**。

## 2. 协议层 — 元信息编解码（FR-001 / FR-002 / FR-008）

- [x] T002 新增 `com.sableos.core.filechange.ReadVersionRecord`：`path` / `realPath` / `startLine` / `endLine` /
      `sha256` / `sizeBytes` / `readAt` / `toolCallId`，附 `hasVersion()`。
- [x] T003 新增 `com.sableos.core.filechange.ReadFileVersionTag`：`MARKER = "<!-- sableos:read "`、
      `TERMINATOR = " -->"`；`append` 追加 `"\n" + 标记`；`parse` 按**最后出现位置**定位并要求 `realPath` 非空；
      `strip` 仅在可解析时剥离。
- [x] T004 编码用百分号编码（保留 `A-Za-z0-9-._~`），规避外层 JSON 序列化对引号 / 反斜杠的二次转义；
      `stripPrefix` 同时兼容纯文本 `\n` 与外层编码态的 `\\n`。
- [x] T005 新增 `ReadFileVersionTagTest`（5 条）：往返（空格 / 中文 / 反斜杠）、JSON 编码态、无元信息原样、
      损坏不剥离、正文里出现同样的注释文本时只认尾部那段。

## 3. 写入层 — 每次读取绑定自己的版本（FR-003 / FR-009 / FR-012）

- [x] T006 新增 `com.sableos.core.tool.ToolInvocationContext`：普通 `ThreadLocal` 的 `currentToolCallId` /
      `setToolCallId` / `clear` / `replace` / `restore`；**不用 `InheritableThreadLocal`**。
- [x] T007 `ToolExecutor.withAgentContext` 增加 `toolCallId` 参数，执行前置入、`finally` 清除
      （与既有 `ToolExecutionContext` 同一恢复纪律）。
- [x] T008 `FileTools.recordVersion` 改为返回本次 `FileVersion`：受保护装配走 `committer.inspect` + `versionTracker.record`；
      无保护装配走 `fileSystemVersion`（`FilePaths` 只读快照，**不另写哈希**）。
- [x] T009 `FileTools.readFile` 所有成功分支（正文 / 空文件 / 越界）统一经 `withReadVersion` 追加元信息；
      失败读取不版本化。
- [x] T010 `FileToolsTest` 增加 2 条（元信息存在且正文剥离后逐字节一致、执行器上下文里的 `toolCallId` 被带出）；
      既有精确相等断言改用 `bodyOnly()`（`ReadFileVersionTag.strip`）比较。
- [x] T011 `FileEditLocatorTest` 的精确读取断言同样改用 `strip` 后比较，断言强度不变。
- [x] T012 `ToolExecutorTest` 增加 1 条：执行期间可读到 `toolCallId`，执行后立即清除。

## 4. 核验层 — 端口与四态（FR-004 / FR-005 / FR-006 / FR-010）

- [x] T013 新增 `com.sableos.core.filechange.ReadVersionProbe`（`Optional<FileVersion> currentVersion(realPath)`）
      与 `FileSystemReadVersionProbe`：复用 `FilePaths.resolveRealPath` / `sha256` / `existsNoFollow`，
      可选先过 `PathBoundaryChecker.verifyRead`；非普通文件 / IO 失败 / 越界 → 空（不当作未变）。
- [x] T014 新增 `com.sableos.core.prompt.ReadStalenessChecker`：`CurrentFile(exists, sha256)` 工厂
      `deleted` / `present` / `unverifiable`；`Verification` 四态；`statusOf` 用 `MessageDigest.isEqual` 比较摘要。
- [x] T015 新增 `com.sableos.tool.filechange.SandboxFileReadStalenessChecker`：`ReadVersionProbe` → `ReadStalenessChecker`。
- [x] T016 新增 `SandboxFileReadStalenessCheckerTest`（6 条）：三态、缺版本、边界拒绝、非普通文件、工厂语义、
      路径记录不同但摘要一致仍判未变。

## 5. 呈现层 — 只改模型可见副本（FR-004 / FR-005 / FR-007 / FR-008 / FR-011 / FR-013）

- [x] T017 新增 `com.sableos.core.prompt.StaleReadNotice`：三条固定前缀 + `format(verification, path, start, end)`，
      `UNCHANGED` 返回 `null`；`stripMeta` 委托 `ReadFileVersionTag.strip`。
- [x] T018 `PromptBuilder` 新增 12 参构造器（`ReadStalenessChecker` 可空），11 参委托并传 `null`；加 `@SuppressFBWarnings` 说明。
- [x] T019 `BudgetContext` 增加 `stalenessChecker` 与 `stalenessCache`，`currentFile(realPath)` 按路径去重（同路径一次组装只读一次盘）。
- [x] T020 `renderUnit` 的 TOOL 分支改走 `annotatedToolContent` → `modelVisibleToolContent`：先剥离元信息，
      只核验 `read_file`，只在 `CHANGED` / `DELETED` / `UNVERIFIABLE` 时追加说明；压缩用正文改为剥离后的内容。
- [x] T021 固定条数路径 `build()` 经 `renderForModel` 做同样处理（局部 `probeCache` 去重）；`render()` 的 TOOL 分支也剥离元信息。
- [x] T022 `ProviderBackedSessionSummarizer.render` 的 TOOL 分支剥离元信息（摘要输入不带机读数据）。
- [x] T023 新增 `PromptBuilderStaleReadTest`（7 条）：未变逐字节一致、同长度修改、删除、旧会话原样、无法核验、
      同路径只核验一次且两条各自判断、工具配对保留。

## 6. 装配与端到端（FR-012）

- [x] T024 `FileChangeConfiguration` 装配 `ReadVersionProbe` 与 `ReadStalenessChecker` 两个 Bean
      （复用同一条 `PathBoundaryChecker`）。
- [x] T025 `ReactConfiguration.promptBuilder` 用 `ObjectProvider<ReadStalenessChecker>` 可选注入，
      无文件保护的轻量上下文仍可启动。
- [x] T026 新增 `StaleFileReadEndToEndTest`（1 条，`@SpringBootTest`）：真装配下读 `a + b` → 外部改成 `a - b`
      → 组装 prompt 见 `CHANGED_PREFIX` 且不含元信息 → `tool_invocations` 原记录含 `a + b` 与元信息 →
      重新读取拿到 `a - b` 且审计多一条。

## 7. 收尾

- [x] T027 回归：`PromptBuilderTest`（10）、`PromptBuilderBudgetTest`（10）、`PromptBuilderStructuredMessageTest`（4）、
      `ToolExecutorApprovalTest`（15）、`FileToolsProtectionTest`（6）、`SableToolContractTest`（38）、
      `LegacySessionDeserializationTest`（2）、`SessionSummarizerTest`（5）全部保持通过，断言未削弱。
- [x] T028 `mvn spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿；测试数 ≥ 基线 1683。
- [x] T029 交回协调者：结论与用例数写进 `acceptance-report.md`；不合并、不 push、不改 `AGENTS.md` / `docs/reports/`。

## 完成判据

- 四态（未变 / 同长度修改 / 删除 / 缺版本）都有自动化用例；
- 「`a + b` → `a - b`」端到端用例可独立跑，断言旧结果被标历史版本、重新读取拿新内容、原审计仍可查；
- 未变时 prompt 与 044 之前逐字节一致（回归用例）；
- 工具请求 / 结果配对未被拆散（`PromptBuilderStaleReadTest.pairingIsPreserved`）；
- 零新增 Flyway 迁移、零新增第三方依赖、零新增配置键；
- 全量 `mvn verify` 绿。
