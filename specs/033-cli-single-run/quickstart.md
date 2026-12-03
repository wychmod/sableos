# Quickstart & Verification Guide: CLI 非交互单次执行（`033-cli-single-run`）

> 本文为 `033-cli-single-run` 提供可落地的端到端验收场景，与 `spec.md` 的全部 3 个必验用例（`TC-033-01`、`TC-033-02`、`TC-033-03`）一一映射，并给出离线单测、fat JAR 无 TTY 子进程验收及 H2 跨功能回归命令。

---

## 1. 前置构建与准备

在仓库根目录执行完整构建与质量门禁（产出可执行 fat JAR：`sableos-boot/target/sableos-boot-0.1.0-SNAPSHOT.jar`）：

```bash
# 1) 格式自检 / 修正（开发期）
mvn spotless:apply

# 2) 全量编译、单测与四层质量门禁（Spotless / P3C / Checkstyle / SpotBugs）
mvn -B clean verify
```

确认测试隔离工作区（示例使用临时目录 `/tmp/sableos-033-ws`，Windows PowerShell 可用 `$env:TEMP\sableos-033-ws`）：
- 工作区下准备受控 Mock Agent（`.sableos/agents/mock-agent/AGENT.md`，指向可控 `mock` Provider）与独立 SQLite 库（通过 `-Dsableos.root=<tmp-ws>` 自动隔离，绝不污染项目根 `.sableos/`）。

---

## 2. 验收场景（1-to-1 映射 `TC-033-01` ~ `TC-033-03`）

### 场景 1 — `TC-033-01`：无终端单次运行、审计对账与旧路径回归

**对应需求**：`FR-001`、`FR-002`、`FR-003`、`FR-006`、`SC-001`

**执行步骤（Linux/macOS bash；Windows PowerShell 等价重定向 `1>stdout.json 2>stderr.log` 并从 `< NUL` / `</dev/null` 启动无 TTY 子进程）**：

```bash
WS=/tmp/sableos-033-tc01
JAR=sableos-boot/target/sableos-boot-0.1.0-SNAPSHOT.jar

# 无 TTY 环境（标准输入绑定 /dev/null），分别捕获 stdout 与 stderr
java -Dsableos.root="$WS" -jar "$JAR" run \
  --agent mock-agent \
  --message "执行单次巡检并调用只读工具" \
  --output json \
  </dev/null >"$WS/stdout.json" 2>"$WS/stderr.log"
EXIT_CODE=$?
```

**必验断言**：
1. **退出码**：`EXIT_CODE == 0`。
2. **纯净 `stdout` 解析**：`stdout.json` 可被 `jq .` / Jackson 直接解析为单个 JSON 对象（零 Spring Banner、零 Logback 日志混入）；全部诊断日志均落在 `stderr.log`。
3. **关键字段核查**：
   - `status == "COMPLETED"`、`exitCode == 0`、`error == null`、`partialOutputIncomplete == false`；
   - `reply` 非空且匹配 Mock 预期回复；
   - `runId`、`sessionId`（前缀 `cli-run:`）、`traceId`（32 位 hex）均非空；
   - `durationMs >= 0`、`usage.llmCallCount >= 1`。
4. **SQLite 审计 1-to-1 对账**（查 `$WS/sableos.db`）：
   - `SELECT COUNT(*) FROM runs WHERE run_id = '<runId>'` 等于 `1`，且 `status = 'COMPLETED'`、`entry_point = 'cli_run'`；
   - `SELECT COUNT(*) FROM sessions WHERE session_id = '<sessionId>'` 等于 `1`，且 `channel = 'cli-run'`，未覆盖或新建 `cli:<user>:mock-agent` 粘性行；
   - `SELECT COUNT(*) FROM llm_calls WHERE run_id = '<runId>'` 与 `usage.llmCallCount` 一致，且 `trace_id = '<traceId>'`；
   - `SELECT COUNT(*) FROM tool_invocations WHERE run_id = '<runId>'` 等于实际工具调用次数，每行带非空 `tool_call_id` 与 `trace_id = '<traceId>'`。
5. **既有 `chat` 与 REST 回归（H2）**：
   - 复跑 `sableos chat` 粘性会话与 017 `--new` / `--session` 测试套件全绿；
   - 复跑 `POST /api/v1/sessions/{id}/messages` 与 018 SSE 流式运行回归套件全绿。

---

### 场景 2 — `TC-033-02`：可选事件流（`jsonl`）与三态缺失用量（`null` vs `0`）

**对应需求**：`FR-002`、`FR-003`、`SC-001`

**前置夹具**：可控 Mock Provider 依次产出：
- 第 1 轮调用工具 `call_1`（带 `promptTokens=40, completionTokens=null, totalTokens=40, cacheReadTokens=0, cacheWriteTokens=null`）；
- 第 2 轮流式产出两条文本增量 `"第一段"`、`"第二段"` 后正常结束（带 `promptTokens=50, completionTokens=null, totalTokens=50, cacheReadTokens=0, cacheWriteTokens=null`）。

**执行步骤**：

```bash
# A) 事件模式（--output jsonl）
java -Dsableos.root="$WS" -jar "$JAR" run \
  --agent mock-stream-agent \
  --message "流式事件与缺失用量验证" \
  --output jsonl \
  </dev/null >"$WS/events.jsonl" 2>"$WS/events.stderr.log"
EXIT_JSONL=$?

# B) 最终结果模式（--output json）
java -Dsableos.root="$WS" -jar "$JAR" run \
  --agent mock-stream-agent \
  --message "流式事件与缺失用量验证" \
  --output json \
  </dev/null >"$WS/final.json" 2>"$WS/final.stderr.log"
EXIT_JSON=$?
```

**必验断言**：
1. `EXIT_JSONL == 0` 且 `EXIT_JSON == 0`。
2. `events.jsonl` 中**每一行**均独立通过 JSON 解析，零非 JSON 文本混入。
3. 事件统一标识与严格序号：
   - 所有行拥有相同的 `runId`、`sessionId`、`traceId`；
   - `seq` 严格为 `1, 2, ..., N` 连续递增；
   - 第 1 行 `type == "RUN_ACCEPTED"`；中间包含 `TOOL_STARTED`、`TOOL_FINISHED`（相同 `toolCallId`）以及两条 `TEXT_DELTA`；
   - `type == "RUN_TERMINAL"` 出现次数**恰好为 `1`**，且为最后一行，最终结果（`reply`、`usage`、`durationMs`、`exitCode`）只出现一次。
4. **缺失 vs 显式零可辨**（在 `final.json` 与 `events.jsonl` 的 `RUN_TERMINAL.payload.usage` 均成立）：
   - `usage.promptTokens == 90`；
   - `usage.cacheReadTokens === 0`（显式零，**不在** `missingFields` 中）；
   - `usage.completionTokens === null` 且 `"completionTokens"` **在** `missingFields` 中（绝不静默变成 `0`）；
   - `usage.cacheWriteTokens === null` 且 `"cacheWriteTokens"` **在** `missingFields` 中；
   - `usage.promptTokens` 与 `usage.totalTokens` 未重复累加 `cacheReadTokens`。

---

### 场景 3 — `TC-033-03`：五类退出码矩阵、无人值守拒答与超时/信号取消审计

**对应需求**：`FR-004`、`FR-005`、`FR-006`、`SC-002`

针对 6 组独立非交互子进程分别验证退出码、终态与数据库记录：

| 子用例 | 输入 / 夹具 | 预期退出码 | 预期 `stdout`（`--output json`） | 预期数据库状态 |
| --- | --- | --- | --- | --- |
| 3A · 成功 | 有效 Mock Agent + 固定消息 | `0` | `status="COMPLETED"`, `runId!=null` | 新增 1 条 `runs(COMPLETED)` + 1 条 `sessions` |
| 3B · 参数/前置错 | ① 空输入 `--message "  "`<br>② 互斥 `--message hi --stdin`<br>③ 未知 Agent `--agent ghost`<br>④ 无效 `--session no-such-id` | `2` | `status="REJECTED"`, `runId=null`, `sessionId=null`, `error.code ∈ {EMPTY_INPUT, INVALID_ARGUMENT, AGENT_NOT_FOUND, SESSION_NOT_FOUND}` | **`runs` 新增 0 行、`sessions` 新增 0 行、`llm_calls` 新增 0 行** |
| 3C · 执行失败 | Mock Provider 返回不可恢复认证失败（401，032 不重试） | `1` | `status="FAILED"`, `error.code="PROVIDER_FAILURE"`, `error.message` 脱敏不含密钥 | `runs(FAILED)` 1 行，`llm_calls(success=0)` 1 行归该 `runId` |
| 3D · 无人值守问答/审批 | ① Agent 调用 `ask_user`<br>② Agent 调用命中审批策略的工具（无 TTY，`</dev/null`） | `1` | `status="FAILED"`, `error.code="UNATTENDED_INTERACTION_UNSUPPORTED"`；进程**不挂起**、毫秒级退出 | `runs(FAILED)` 1 行；`ask_user` 失败记入 `tool_invocations(run_id, success=0)`；无 `WAITING_INPUT` |
| 3E · 超时 | 慢速 Mock（第 1 个工具快速完成，第 2 轮等待 10s），传 `--timeout 2` | `124` | `status="TIMED_OUT"`, `error.code="RUN_TIMED_OUT"`, `runId!=null` | `runs(TIMED_OUT)` 1 行；超时后新工具启动数 = `0`；超时前已完成的第 1 个工具留在 `tool_invocations(run_id)` |
| 3F · 主动中断（SIGINT） | 慢速 Mock（第 1 个工具完成后进入阻塞等待），子进程就绪后发送 `SIGINT`（或 `SIGTERM`） | `130` | `status="CANCELLED"`, `error.code="RUN_CANCELLED"`, `runId!=null` | `runs(CANCELLED)` 1 行；取消后新工具启动数 = `0`；取消前已完成的第 1 个工具留在 `tool_invocations(run_id)` |

---

## 3. 自动化测试与 CI 门禁命令（H2 / H5）

### 3.1 快速单测（模块定向）

```bash
# core 单测（DefaultSingleRunService + 三态 Usage 聚合）
mvn -B -pl sableos-core test -Dtest="DefaultSingleRunServiceTest,SingleRunUsageAggregatorTest"

# cli 单测（RunCommand 参数/stdout 隔离/5 类退出码 + OutputWriter + ShutdownHook）
mvn -B -pl sableos-cli test -Dtest="RunCommandTest,SingleRunOutputWriterTest,SingleRunShutdownHookTest"

# boot 装配与架构红线单测（ToolConfiguration + ArchitectureTest）
mvn -B -pl sableos-boot test -Dtest="ToolConfigurationTest,ArchitectureTest"
```

### 3.2 必验 Fat-JAR 非交互子进程集成测试（默认排除的 `@Tag("integration")`）

按 `spec.md` H5 口径，先打包最新 fat JAR，再显式清除 `excludedGroups` 指定 `integration` 组与目标测试类实跑，并核对 Surefire 实跑用例数 > 0：

```bash
mvn -B -DskipTests package
mvn -B -pl sableos-boot test \
  -DexcludedGroups= \
  -Dgroups=integration \
  -Dtest=CliSingleRunIntegrationTest
```

### 3.3 全量质量门禁与 H2 跨功能回归

```bash
# 全仓构建 + 全量单测 + Spotless / P3C / Checkstyle / SpotBugs
mvn -B clean verify
```

H2 回归重点核对清单：
- `017-explicit-new-session`：`SessionManager` 粘性 / `NEW` / `--session` 回归全绿；
- `018-live-run-events`：`RunCoordinator` 单终态 CAS、事件序号、审计 `run_id` 关联全绿；
- `026-cli-interactive-experience` / `ChatCommandTest` / `CliChannelTest`：交互式 `chat` 仍装配 `ConsoleUserInteraction` 且 `stdout` 提示符与行为不变；
- `032-provider-failure-recovery`：`sableos run` 继承限流恢复次数、总预算与逐次 `llm_calls` 记账；
- 既有 REST：`POST /api/v1/sessions/{id}/messages` 与 5 字段 `ApiResponse` 回归全绿；
- 独立 CI job：`OWASP Dependency-Check`（`-Dowasp.skip=false`）随 PR/分支推送全绿。
