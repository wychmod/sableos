# 验收报告 — CLI 与会话体验（026-cli-interactive-experience）

**验收日期**：2026-12-05

**结论**：4 项必验用例（`TC-026-01` ~ `TC-026-04`）全部实跑通过，H0–H6 均有据可查，`spec.md` 状态更新为 **已完成（Implemented）**。

**基线提交**：`4c1e8fd`（`docs(agents): 按 main 实际状态同步 AGENTS.md`）+ 本次验收改动（**尚未提交**，待项目方确认后提交）。

**环境**：macOS、JDK 21（`ms-21.0.12.1`）、Maven 3.9.9、Spring Boot 3.5.16、SQLite 临时库；默认排除 `@Tag("integration")`。

## 1. H0–H6 逐项核对

| 项 | 结论 | 依据 |
| --- | --- | --- |
| **H0 开工与依赖** | 通过 | 前置 017（会话身份三意图）、018（`RunEvent` / `AccessAuthorizer`）、021（`ToolAuthorizationService`）均已验收；本规格**零新增 Flyway 迁移**（复用 V3 `sessions` 表与 V8 列/索引）。核对记录见 [tasks.md](./tasks.md) 第 1 节。 |
| **H1 设计保真** | 通过 | `plan.md` 清单逐条落到实际文件（core `session/` + `terminal/`、storage `JpaSessionManager`、tool `ConsoleUserInteraction` / `WhitelistFileReadAllowance`、channel-cli 五个类、cli `ChatCommand` / `SessionListCommand` / `SableOsRuntime`、web `SessionApiController` / `SessionPageView` / `GlobalExceptionHandler`、boot `ToolConfiguration`）；无范围冲突。 |
| **H2 跨功能回归** | 通过 | 017 既有 CLI/HTTP 与 018 事件顺序回归全绿：`CliChannelTest`、`SessionListCommandTest`、`SessionManagerTest`（归档粘性按 `OpenIntent.USAGE` 另开）、`SessionApiControllerTest` 全部通过。 |
| **H3 依赖核实** | 通过 | **零新增第三方 Maven 依赖**（未引入 JLine / Lanterna），无第三方接口变更；Picocli 4.7.7、SnakeYAML 为既有依赖。 |
| **H4 全局不变量** | 通过 | ① `sableos-channel-cli` 仍零 Spring 依赖（`ArchitectureTest` 全绿）；② `SessionManager.sessionId(...)` 仍是唯一拼接点，`--select` / `/sessions` 选中后直接走 `--session` 显式路径；③ 零新增迁移；④ `SequentialTerminalInputArbiter` 全程 `ReentrantLock`、零 `synchronized`（已由 `usesReentrantLockWithoutSynchronized` 机器校验）；⑤ `GET /api/v1/sessions` 保持 5 字段 `ApiResponse<List<SessionSummaryView>>` 与 ≤100 上限，`/search` 为 5 字段 `ApiResponse<SessionPageView>`；⑥ 失效游标与空结果零隐式建会话，错误文案不回显原始游标；⑦ 补全取「工作区 ∩ 白名单」交集并解析真实路径，快捷命令两阶段都过 021 授权、越权落 `DENIED`。 |
| **H5 实现质量** | 通过 | 每个可由机器判定的必验断言均有纳入门禁的自动化测试；`mvn -B clean verify` **BUILD SUCCESS，927 项测试，0 失败 0 错误 0 跳过**（明细见第 3 节）。本规格无 `@Tag("integration")` 用例；OWASP Dependency-Check 本地按仓库约定跳过，以 CI 独立 job 为权威门禁。 |
| **H6 验收与留证** | 通过 | 本文件即留证：逐用例列出测试类/方法、命令、环境、提交与结果（第 2、3 节）。 |

## 2. 必验用例证据

### TC-026-01 · 搜索、分页和继续（FR-001、FR-002、SC-001）

| 断言 | 测试类 / 方法 | 结果 |
| --- | --- | --- |
| 跨页无重复、严格按 `(lastActiveAt DESC, sessionId DESC)`、关键词命中旧会话 | `JpaSessionSearchTest.paginatesWithoutGapsOrDuplicates` | 通过 |
| 目标排在第 108 位、超出默认 100 条窗口，只能靠搜索分页命中 | `JpaSessionSearchTest.targetBeyondDefaultWindowIsOnlyReachableBySearch`（本次补齐） | 通过 |
| 受保护会话只对属主与管理员可见，匿名只看 unprotected | `JpaSessionSearchTest.visibilityFilterApplied` | 通过 |
| 同毫秒多行按 `sessionId` 稳定翻页 | `JpaSessionSearchTest.paginatesRowsSharingSameMillisecond` | 通过 |
| 换筛选 / 换主体 / 锚点漂移 / 格式损坏游标一律失效 | `JpaSessionSearchTest.invalidCursorRejected`、`SessionCursorCodecTest`（5 项） | 通过 |
| 零命中返回空页且不新建任何会话 | `JpaSessionSearchTest.emptyResultDoesNotCreateSessions` | 通过 |
| 微秒锚点按毫秒校验并用作 Keyset 边界 | `JpaSessionSearchPrecisionTest.microsecondAnchorAcceptedAndUsedAsExactKeysetBound` | 通过 |
| `/search` 分页形状、别名冲突 400、失效游标安全 400 | `SessionSearchApiTest.searchReturnsPageShape` / `conflictingAliasesRejected` / `invalidCursorReturnsSafe400` | 通过 |
| CLI 选中后进入原标识且不调用 `open` 新建；取消不新建不调引擎 | `CliInteractiveSessionSelectTest.selectingExistingSessionDoesNotCreateNew` / `cancellingSelectionCreatesNothing` | 通过 |
| `/sessions <keyword>` 覆盖启动关键词、空 `/sessions` 保留启动筛选 | `CliInteractiveSessionSelectTest.sessionsCommandKeywordOverridesStartupFilter` / `emptySessionsCommandKeepsStartupFilter` | 通过 |
| `session list` 100 条上限与游标分页无重叠 | `SessionListCommandTest.list_showsTwoRowsOfSameAgent_andCapsAt100` / `listFiltered_byAgent` / `listFiltered_cursorPagesWithoutOverlap` | 通过 |

### TC-026-02 · 旧 CLI 与默认列表（FR-001、FR-003、SC-001）

| 断言 | 测试类 / 方法 | 结果 |
| --- | --- | --- |
| 默认方式按 `OpenIntent.USAGE` 复用粘性会话 | `CliChannelTest.run_default_usesUsageIntentAndReusesStickySession`（本次补齐） | 通过 |
| `--new` 走 `OpenIntent.NEW` | `CliChannelTest.run_startNew_usesNewIntent`（本次补齐） | 通过 |
| `--session <归档 ID>` 显式进入原标识，不新开 | `CliChannelTest.run_explicitArchivedSession_entersOriginalIdWithoutCreating`（本次补齐） | 通过 |
| 归档粘性按 `OpenIntent.USAGE` 另开且不改归档行 | `SessionManagerTest.openUsage_archivedSticky_opensNewAndKeepsArchivedRow`（既有 H2 回归） | 通过 |
| 未知 ID 失败退出且**创建 0 条新会话**、零引擎调用 | `CliChannelTest.run_unknownSession_failsWithoutCreatingAnything`（本次补齐） | 通过 |
| `--select --new` / `--select --session` 冲突即拒绝、零会话交互 | `CliChannelTest.selectWithNewOrSession_isRejectedWithoutTouchingSessionManager`（本次补齐） | 通过 |
| 冲突参数在启动运行时之前就被拒绝 | `ChatCommandTest.selectConflictIsRejectedBeforeRuntimeStarts`（本次补齐） | 通过 |
| 默认列表仍是 5 字段信封 + `data` 数组 + 不泄露他人受保护会话 + limit 下推 | `SessionApiControllerTest.defaultListKeepsArrayShapeAndHidesProtectedSessions`（本次补齐） | 通过 |
| 120 条样本下默认列表仍只返回 100 条，且他人受保护会话不占名额（存储侧 SQL 截断与过滤） | `JpaSessionSearchTest.defaultListVisibleIsCappedAndFilteredInSql`（本次补齐） | 通过 |
| `SessionListCommandTest` 原有断言 100% 通过 | `SessionListCommandTest`（3 项） | 通过 |

### TC-026-03 · 运行进度及终端输入（FR-004、FR-005、SC-002）

| 断言 | 测试类 / 方法 | 结果 |
| --- | --- | --- |
| 事件严格按 `seq` 有序（文本 → 工具开始 → 提问 → 工具结束 → 文本） | `CliRunEventRenderingAndInputTest.rendersInSeqOrderSkipsUnknownEventsAndContinuesSecondTurn`（本次补齐） | 通过 |
| 未知非终态事件静默跳过不抛错、不输出 | 同上（发射 `RECOVERY_STAGE` 并断言无输出） | 通过 |
| 答复只被 `ask_user` 消费一次，不会当作下一轮输入 | `CliRunEventRenderingAndInputTest.rendersEventsAndSharesInput` + 同上新用例 | 通过 |
| 第二轮对话继续送达引擎，`/quit` 干净退出，两次运行均 `COMPLETED` | `rendersInSeqOrderSkipsUnknownEventsAndContinuesSecondTurn`（本次补齐） | 通过 |
| `TTY_RICH` 输出 ANSI、`PLAIN` 重定向零 `\u001B` | `CliRunEventRenderingAndInputTest.ttyRenderingAndViewMode` / `rendersEventsAndSharesInput` | 通过 |
| `:view` 控制行触发视图切换但不消费答案 | `SequentialTerminalInputArbiterTest.viewControlLineDoesNotConsumeAnswer` | 通过 |
| 读端锁是 `ReentrantLock`、零 `synchronized` 方法或同步块（只扫代码行，注释不算） | `SequentialTerminalInputArbiterTest.usesReentrantLockWithoutSynchronized`（本次补齐） | 通过 |
| 多虚拟线程并发读行：每行只被一个线程取走，无丢失无重复 | `SequentialTerminalInputArbiterTest.concurrentVirtualThreadsConsumeEachLineExactlyOnce`（本次补齐） | 通过 |

### TC-026-04 · 补全和自定义命令权限（FR-006、SC-002）

| 断言 | 测试类 / 方法 | 结果 |
| --- | --- | --- |
| 补全仅列允许项，越界前缀与软链逃逸零泄露 | `WorkspacePathCompleterTest.listsOnlyAllowedWorkspaceFiles` / `symlinkEscapeIsRejected` / `scopedToRejectsOutsideDirectory` | 通过 |
| 未授权命令在补全与 `/help` 中隐藏、内置 `/quit` 不被覆盖、非法配置被拒 | `ShortcutCommandRegistryTest.unauthorizedCommandHiddenAndDenied` / `authorizedCommandVisibleAndAllowed` / `loadsYamlAndRejectsReservedNames` | 通过 |
| 直接键入未授权命令：拒绝、落 `DENIED` 审计、零引擎调用 | `CliCompletionAndShortcutAuthzTest.deniedShortcutNeverReachesEngine` | 通过 |
| 已授权命令展开后仍用原会话与原授权，整轮只裁决过该命令声明的工具 | `CliCompletionAndShortcutAuthzTest.authorizedShortcutKeepsOriginalSessionAndDoesNotWidenGrant`（本次补齐） | 通过 |
| 展开后对未授权工具的调用被 `ToolExecutor` 拦截且零实际执行 | 021 门禁既有证据：`ToolInvocationAuthorizationAuditTest`、`ToolAuthorizationEndToEndTest`（随 `mvn -B clean verify` 全绿） | 通过 |

## 3. 实跑记录

```bash
export JAVA_HOME=/Users/ahs/Library/Java/JavaVirtualMachines/ms-21.0.12.1/Contents/Home
MVN="/Applications/IntelliJ IDEA.app/Contents/plugins/maven/lib/maven3/bin/mvn"
"$MVN" -B -q spotless:apply          # exit=0
"$MVN" -B clean verify               # exit=0，BUILD SUCCESS
```

| 模块 | 测试数 | 失败 | 错误 | 跳过 |
| --- | --- | --- | --- | --- |
| `sableos-core` | 293 | 0 | 0 | 0 |
| `sableos-provider` | 43 | 0 | 0 | 0 |
| `sableos-tool` | 228 | 0 | 0 | 0 |
| `sableos-storage` | 93 | 0 | 0 | 0 |
| `sableos-memory` | 44 | 0 | 0 | 0 |
| `sableos-channel-cli` | 17 | 0 | 0 | 0 |
| `sableos-web` | 138 | 0 | 0 | 0 |
| `sableos-cli` | 14 | 0 | 0 | 0 |
| `sableos-boot` | 57 | 0 | 0 | 0 |
| **合计** | **927** | **0** | **0** | **0** |

门禁覆盖：Spotless（google-java-format）+ Checkstyle + 阿里 P3C（PMD）+ SpotBugs（effort Max / threshold Low + Find Security Bugs）+ 全部单测与 `ArchitectureTest`。

## 4. 本次验收补齐的自动化用例

验收核对发现 quickstart 的若干必验断言无自动化覆盖，按「补齐缺失自动化测试后再标 Implemented」的口径补齐（明细见 [tasks.md](./tasks.md) 第 4 节 T015 ~ T022）：

1. 未知会话 ID 与 `--select` 冲突参数「失败退出且零新建」；
2. 默认 / `--new` / `--session <归档 ID>` 三条 017 意图回归；
3. `ChatCommand` 冲突参数在启动运行时之前被拒；
4. 默认列表 5 字段数组形状、≤100 上限与受保护会话不泄露；
5. 目标会话排在第 108 位、超出默认 100 条窗口；
6. 事件按 `seq` 有序、未知非终态事件静默跳过、第二轮对话 + `/quit` 干净退出；
7. 读端锁 `ReentrantLock` / 零 `synchronized` 的机器可判断言；
8. 已授权快捷命令展开后不扩权。

## 5. 验收前置修复（与 026 无关的预存缺陷）

`WorkspaceApiControllerTest.file_returnsContent` 在 macOS 上必挂，导致 `mvn -B clean verify` 无法全绿：读文件时把 `target.toRealPath()` 与**词法**工作区根比较，而 macOS 的 `java.io.tmpdir` 位于 `/var/folders/...`（`/var` 是指向 `/private/var` 的软链），真实路径恒不以词法根开头 → 工作区内正常文件被判越界 400。

修复（`WorkspaceApiController`）：

1. 新增 `realRoot()`，读/写两侧都解析真实路径后再比较（根不可解析时退回词法根，保持 404 语义）；每次请求只解析一次根，避免热路径重复 `toRealPath`。
2. 补写路径的真实路径复检：目标已存在时按真实路径复判，堵住「校验通过后被换成外向软链 → 写穿工作区」的预存缺口（原先只有读路径有复检）。
3. 补软链回归用例：`file_symlinkEscapingWorkspace_isRejected`（外向软链读 → 400）、`file_symlinkInsideWorkspace_isAllowed`（内向软链读 → 200）、`write_throughEscapingSymlink_isRejectedAndLeavesOutsideUntouched`（经外向软链写 → 400 且外部文件未被改写）。

该修复属第 30 节工作区接口，与 026 验收同批提交（验收证据依赖二者同时存在）。

## 6. 评审发现与处置（PR #33）

独立评审子代理（无上下文）提出 3 项 MAJOR + 3 项 MINOR，全部已修：

| 发现 | 处置 |
| --- | --- |
| MAJOR：默认列表两个新用例测的是 mock 自身（`thenCallRealMethod` 走接口默认实现，截断由 stub 完成），且 `hasSize(95)` 把「受保护会话占名额」这一生产不会产生的反模式固化成契约 | Web 侧只钉契约形状 + limit 下推 + 不泄露；精确条数与「受保护不占名额」迁到存储层真库断言 `defaultListVisibleIsCappedAndFilteredInSql` |
| MAJOR：真实路径比较改动后软链逃逸防护零测试覆盖 | 补 3 个软链用例（见第 5 节） |
| MAJOR：报告引用了不存在的 `ToolExecutorAuthorizationAuditTest` | 更正为 `ToolInvocationAuthorizationAuditTest` |
| MINOR：「不扩权」断言同义反复（`shell_exec` 在夹具里根本不存在） | 改为捕获 `authorizeExecution` 的全部工具名并断言 `containsExactly("file_read")` |
| MINOR：锁纪律用例依赖 CWD 为模块根、且扫原始文本不区分注释 | 源码定位改为向上逐级查找；只扫代码行并用 `\bsynchronized\s*\(` 正则；另补多虚拟线程并发不丢行不重复用例 |
| MINOR：注释声称读路径复检「与写路径同款」，写路径却无复检 | 写路径补同款真实路径复检（见第 5 节第 2 条） |

评审另确认无问题：软链逃逸仍被拦（`Path.startsWith` 按路径段比较）、退回词法根方向 fail-closed、Windows 无特异问题、`run_unknownSession_failsWithoutCreatingAnything` 有效、事件顺序与跳过断言有效、第 108 位算术正确、ROADMAP「6 / 17」正确、quickstart 类名修正正确、无 AGENTS §5/§8 违规。

## 7. 适用条件与范围外

- **范围外（spec Assumptions）**：消息正文全文检索、完整全屏终端 TUI 由后续独立需求评估，本规格不验收。
- **无 integration 用例**：本规格未新增 `@Tag("integration")` 测试，`quickstart.md` §2.3 的 `-Dtest="*SessionSearch*IT,*CliInteractive*IT"` 当前无匹配项（无需另跑）。
- **依赖 CVE**：本地按仓库约定 `-Dowasp.skip=true` 跳过，权威门禁是 CI 独立 job（AGENTS §5.3）。
- **管理台前端**：026 不涉及 `sableos-web/src/main/frontend/`，无需重建 `static/admin/**`。
