# 验收报告 — 旧文件读取结果与当前文件内容的区分（044）

**Feature**: `044-stale-file-read-guard` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-11

**分支**: `wychmod/spec-044`（worktree `spec-044`）· **基线提交**: `49262b7`

**待办原文**: [阶段一待办 §7.2](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#72-上下文预算与工具结果分层)
的未勾项「区分旧文件读取结果和当前文件内容」。

## 1. 结论

交付完成，全量门禁绿：

| 套件 | 本次 | 基线（任务书口径） | 相对本 worktree 基线提交 |
| --- | --- | --- | --- |
| Surefire | **1757**（0 失败 / 0 错误 / skipped 1） | 1683 | **+22** 个测试方法 |
| Failsafe | **8**（0 失败） | 8 | 0 |

skipped 1 为 `ArtifactRetentionPostgresIT`（无 PostgreSQL 时 `assumeTrue`），与基线一致。
测试数按 `target/**/TEST-*.xml` 的 `tests` 属性汇总（不读 `.txt`，`@Nested` 会漏计）。

「相对本 worktree 基线提交 +22」的构成：`ReadFileVersionTagTest` 5 + `PromptBuilderStaleReadTest` 7 +
`SandboxFileReadStalenessCheckerTest` 6 + `StaleFileReadEndToEndTest` 1 + `FileToolsTest` +2 +
`ToolExecutorTest` +1。Surefire 总数 1757 高于「基线 1683 + 22」，是因为本 worktree 的基线提交
`49262b7` 已包含 041 / 042 的用例（`git show HEAD` 侧的测试方法数为 1720）。

**零新增 Flyway 迁移、零新增第三方依赖、零新增配置键、零前端改动。**

## 2. 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 通过（新文件格式违规已自动修复后再验证） |
| `mvn -B verify -Dowasp.skip=true` | **BUILD SUCCESS**（03:56 min）；Checkstyle / PMD / SpotBugs / P3C 全零违规 |
| `mvn -B -pl sableos-core test -Dtest=PromptBuilderStaleReadTest` | 7 项通过 |
| `mvn -B -pl sableos-core test -Dtest=ReadFileVersionTagTest` | 5 项通过 |
| `mvn -B -pl sableos-tool -am test -Dtest=SandboxFileReadStalenessCheckerTest` | 6 项通过 |
| `mvn -B -pl sableos-boot -am test -Dtest=StaleFileReadEndToEndTest` | 1 项通过 |
| `npx -y markdownlint-cli --disable MD013 MD025 -- specs/044-stale-file-read-guard/*.md` | 通过（0 违规） |

## 3. 自动化验收用例（22 条）

### 3.1 协议层 — 元信息编解码（`sableos-core` `ReadFileVersionTagTest`，5 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `roundTripKeepsFields` | 路径含空格 / 中文 / 反斜杠时 8 个字段往返不丢 |
| `jsonEncodedFormIsParsedAndStripped` | 外层 JSON 编码态（`\n` 为两个字符）也能解析与剥离 |
| `plainContentIsUntouched` | 无元信息 → 原样返回 |
| `malformedMetadataIsNotStripped` | 标记损坏（缺 `realPath`）→ 按普通正文对待，**绝不剥离**（不吞文件内容） |
| `onlyTrailingMarkerIsRecognized` | 正文里恰好出现同样的注释文本 → 只认尾部真正追加的那段 |

### 3.2 核验层 — 端口与四态（`sableos-tool` `SandboxFileReadStalenessCheckerTest`，6 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `threeStates` | 未变 → `UNCHANGED`；同长度改写 → `CHANGED`（摘要变、字节数不变）；删除 → `DELETED` |
| `missingVersionIsUnverifiable` | 记录摘要为 `null` / 空 / 当前版本为 `null` → `UNVERIFIABLE` |
| `deniedBySandboxIsUnverifiable` | 边界校验抛 `SecurityException` → 探针返回空 → `UNVERIFIABLE`（不当作未变） |
| `nonRegularTargetIsUnverifiable` | 目录 / 空路径 → 无法核验 |
| `currentFileFactories` | `deleted` / `present` / `unverifiable` 的 `exists` / `comparable` 语义不串 |
| `comparisonIgnoresRecordedPathWhenContentMatches` | 只比内容摘要：路径记录不同但内容一致仍判 `UNCHANGED` |

### 3.3 呈现层 — 组装期判定（`sableos-core` `PromptBuilderStaleReadTest`，7 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `unchangedFile_keepsPromptByteIdentical` | 注入核验器与不注入核验器的两次组装**逐字节相等**；不含任何前缀、不含元信息；核验仍发生一次（回归：防无条件标注） |
| `sameLengthEdit_marksHistoryAndRereadGetsNewContent` | 同长度改写 → `CHANGED_PREFIX`；原文 `a + b` 仍在；新内容 `a - b` 不被自动塞进旧结果 |
| `deletedFile_marksDeleted` | 删除 → `DELETED_PREFIX`，原文保留 |
| `legacyResultWithoutMetadata_isUntouched` | 旧会话无元信息 → 原样进入上下文，核验器**零调用** |
| `unverifiableVersion_marksUnverifiable` | 核验不了 → `UNVERIFIABLE_PREFIX`，不出现 `CHANGED` |
| `samePathIsProbedOncePerAssembly` | 同路径两条读取 → 核验器只调 1 次，两条各自被判历史版本 |
| `pairingIsPreserved` | `ASSISTANT(toolCalls)` 的 `toolCallId` 与 `TOOL_RESULT` 的 `toolCallId` 仍配对，状态说明只加在正文 |

### 3.4 写入层（`sableos-tool` `FileToolsTest` +2；`sableos-core` `ToolExecutorTest` +1）

| 用例 | 钉住的分支 |
| --- | --- |
| `readFile_carriesVersionMetadata` | 结果尾部含 `path` / `lines` / `sha` / `size` / `call`；剥离后与 044 之前逐字节一致 |
| `readFile_recordsExecutorToolCallId` | 执行器上下文里的 `toolCallId` 被带进元信息（同一会话先后读同一文件可分别标记） |
| `execute_exposesToolCallIdDuringCall` | 执行期间可读到 `toolCallId`，执行后立即清除（线程复用不串台） |

既有精确相等断言（`FileToolsTest`、`FileEditLocatorTest`）改为先用 `ReadFileVersionTag.strip` 剥离再比较，
**断言强度不变**（比较的仍是工具正文）。

### 3.5 端到端（`sableos-boot` `StaleFileReadEndToEndTest`，1 条）

`staleReadIsMarkedAndRereadGetsFreshContent` —— 真实装配（真 Sandbox / 真受保护提交器 / 真 SQLite 审计表）：

1. 第一轮 `read_file` 读到 `return a + b`，Agent 回答「现在返回 a + b」。
2. 外部把文件改成 `return a - b`（同长度）。
3. 重建 prompt：含 `CHANGED_PREFIX`、含 `a + b`、**不含** `sableos:read`（元信息已剥离）。
4. `tool_invocations` 仅 1 条且 `toolCallId = c1`、`success = true`、`result_json` 含 `a + b` 与 `sableos:read`
   （会话与审计原文未被改写）。
5. 第二轮追问：重新读取拿到 `a - b`，回答「现在返回 a - b」，审计多一条且 `result_json` 含 `a - b`。

## 4. 需求落点

| 需求 | 落点 |
| --- | --- |
| FR-001 成功读取尾部追加版本元信息（方案 ①） | `FileTools.withReadVersion`（`sableos-tool/.../builtin/FileTools.java:574`）+ `ReadFileVersionTag.append`（`sableos-core/.../filechange/ReadFileVersionTag.java:75`） |
| FR-002 不改 `sessions.messages_json` 契约 | 无会话模型改动；`LegacySessionDeserializationTest` 原样通过 |
| FR-003 按 `toolCallId` 绑定单次读取 | `ReadVersionRecord.toolCallId` + `ToolInvocationContext`（`sableos-core/.../tool/ToolInvocationContext.java`）；`ToolExecutor.withAgentContext`（`:953`）置入 / 清除 |
| FR-004 四态与固定说明 | `ReadStalenessChecker.statusOf`（`:74`）、`StaleReadNotice`（三条前缀） |
| FR-005 只核验本次要发出的、同路径一次组装一次 | `PromptBuilder.modelVisibleToolContent`（`:892`）只被 `renderUnit` / `renderForModel` 调用；`BudgetContext.currentFile`（`:455`）按 `realPath` 缓存 |
| FR-006 无版本 / 无权核验 → `UNVERIFIABLE` | `statusOf` 的前三个分支 + `FileSystemReadVersionProbe` 返回空 |
| FR-007 只改模型可见副本 | 只在 `PromptBuilder` / `ProviderBackedSessionSummarizer` 的渲染处改字符串；`tool_invocations` 由 `ToolExecutor.finishExecuted` 原样落库 |
| FR-008 未变逐字节一致 | `StaleReadNotice.format` 对 `UNCHANGED` 返回 `null`；`unchangedFile_keepsPromptByteIdentical` |
| FR-009 旧会话原样 | `ReadFileVersionTag.parse` 为空 → 直接返回原文，不读盘 |
| FR-010 复用 025 哈希口径 | `FileTools.fileSystemVersion` 与 `FileSystemReadVersionProbe` 都用 `FilePaths.resolveRealPath` / `sha256`（64 KiB 流式），无第二套哈希 |
| FR-011 配对保留 | 只改 TOOL 分支正文，`HistoryUnit` 结构未动；`pairingIsPreserved` |
| FR-012 零迁移 / 零依赖 / 零配置 | `db/migration/{sqlite,postgresql}/` 与 `pom.xml` 均未改 |
| FR-013 摘要与固定条数路径同样剥离 | `ProviderBackedSessionSummarizer.render`（`:159`）、`PromptBuilder.render`（`StaleReadNotice.stripMeta`）、`renderForModel` |

## 5. 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-core/.../filechange/ReadVersionRecord.java`（新增） | 单次读取的版本记录（record） |
| `sableos-core/.../filechange/ReadFileVersionTag.java`（新增） | 元信息编解码：`append` / `parse` / `strip`，百分号编码，损坏不剥离 |
| `sableos-core/.../filechange/ReadVersionProbe.java`（新增） | 读磁盘当前版本的端口 |
| `sableos-core/.../filechange/FileSystemReadVersionProbe.java`（新增） | 复用 `FilePaths`，可选先过 `PathBoundaryChecker.verifyRead` |
| `sableos-core/.../prompt/ReadStalenessChecker.java`（新增） | 核验端口 + `CurrentFile` + `Verification` + `statusOf`（`MessageDigest.isEqual`） |
| `sableos-core/.../prompt/StaleReadNotice.java`（新增） | 三条固定前缀 + `format` / `stripMeta` |
| `sableos-core/.../tool/ToolInvocationContext.java`（新增） | 当前 `toolCallId` 的普通 `ThreadLocal` |
| `sableos-core/.../tool/ToolExecutor.java` | `withAgentContext(toolCallId, ...)` 置入 / 清除调用标识 |
| `sableos-core/.../prompt/PromptBuilder.java` | 12 参构造器（可选核验器）、`modelVisibleToolContent` / `annotatedToolContent` / `renderForModel`、`BudgetContext` 去重缓存 |
| `sableos-core/.../prompt/ProviderBackedSessionSummarizer.java` | 摘要输入的 TOOL 分支剥离元信息 |
| `sableos-tool/.../builtin/FileTools.java` | `recordVersion` 返回本次 `FileVersion`；`withReadVersion` 追加元信息；`fileSystemVersion` 无保护快照 |
| `sableos-tool/.../filechange/SandboxFileReadStalenessChecker.java`（新增） | `ReadVersionProbe` → `ReadStalenessChecker` 适配 |
| `sableos-boot/.../filechange/FileChangeConfiguration.java` | 装配 `ReadVersionProbe` / `ReadStalenessChecker` 两个 Bean（复用同一条边界校验器） |
| `sableos-boot/.../react/ReactConfiguration.java` | `ObjectProvider<ReadStalenessChecker>` 可选注入 `PromptBuilder` |

## 6. 与任务书前提的差异（以代码为准）

1. **记录载体选了方案 ①，但格式不是 JSON**：任务书允许「固定格式元信息」。实际用
   `<!-- sableos:read path=.. realPath=.. -->` 的 `key=value` + 百分号编码，而不是 JSON —— 因为 `@Tool` 管道的
   `String` 返回值会被 Spring AI 外层再 JSON 序列化一次，双引号 / 反斜杠在会话正文里变成 `\"` / `\\`，
   按 JSON 解析会连环转义。`PromptBuilder` 送模型前解析并剥离，审计原文完整保留。
2. **没有复用 `FileVersionTracker` 做关联**：任务书要求「复用现有的文件版本判定」。复用其**哈希口径**
   （`FileVersion` / `FilePaths.sha256`）成立，但 `FileVersionTracker` 按路径只保留**最后一条**，
   无法满足「同一会话先后读同一文件的旧 / 新版本分别标记」。因此新增 `ReadVersionRecord`（按 `toolCallId` 绑定），
   `FileVersionTracker` 保持原样服务 025 的先读后写。
3. **固定条数路径（`build`）也做了核验**：任务书只说「组装模型请求时」。两条组装路径同源语义必须一致，
   否则同一份历史在不同入口下自相矛盾；去重仍按 `realPath`。
4. **核验器经 `ObjectProvider` 可选注入**：不装配文件保护的轻量上下文（只跑提示词的单测切片）仍能启动，
   此时按 `UNVERIFIABLE` 处理。生产装配始终注入，不影响正常路径。
5. **空文件 / 起始行越界也带版本**：任务书说「成功的 `read_file` 结果」。它们确实成功（返回「（空文件）」或越界说明），
   且后续文件出现内容时正需要判 `CHANGED`；失败读取（参数非法 / 文件不存在）不版本化。

## 7. 已知遗留

- 元信息会让 `tool_invocations.result_json` 每次读取多约 200 字节，属审计留证成本；对模型不可见（组装前剥离），
  不影响提示词预算语义。
- 组装期核验是**按需读盘**：一次组装内每条结果最多触发一次 `sha256`（同路径合并）。大文件首轮组装会有一次
  64 KiB 流式哈希的成本；未做跨组装的版本缓存（`FileVersion` 的 `lastModifiedAt` / `fileKey` 已具备做缓存的条件，
  但缓存会引入「何时失效」的新语义，超出本规格范围）。
- 核验器不装配时一律 `UNVERIFIABLE`（会加提示行），不会静默当作未变。
- `docs/reports/SableOS-阶段一待办与-PRD-核查.md` 的勾选与 `AGENTS.md` §10 索引由**协调者统一更新**，
  本任务未改这两处（避免并行分支冲突）。
- 本地 `mvn verify` 按仓库约定跳过 OWASP 依赖扫描（`-Dowasp.skip=true`），以 CI 独立 job 为准。
