# Contract: `sableos run` 命令行入口、核心服务契约与信号控制

> 本文定义 `033-cli-single-run` 的 CLI 参数契约、核心 Java 接口（`com.sableos.core.run`）、通道隔离规则、无人值守装配契约、五类退出码表及信号取消时序。所有核心 Java 类型严守 `ArchitectureTest` 红线（`sableos-core` 零反向依赖其他业务模块）与 PMD 6.55 `targetJdk=17` 语法边界。

---

## 1. CLI 子命令语法与选项（Picocli 4.7.7）

```text
sableos run --agent <name>
            (--message <text> | --stdin)
            [--output <text|json|jsonl>]
            [--timeout <seconds>]
            [--session <sessionId>]
            [-h | --help]
```

### 1.1 选项定义表

| 选项 | 简写 | 类型 | 必填 | 默认值 | 说明与校验规则 |
| --- | --- | --- | --- | --- | --- |
| `--agent` | `-a` | `String` | 是 | 无 | 目标 Agent（Profile 名）；必须非空白且在 `ProfileRegistry` 中已注册 |
| `--message` | `-m` | `String` | 二选一 | 无 | 单次执行的用户输入文本；与 `--stdin` 互斥；非空白且 `<= 32768` 字符 |
| `--stdin` | 无 | `boolean` | 二选一 | `false` | 从 `System.in`（UTF-8）读取全部输入直至 EOF；与 `--message` 互斥；读入结果非空白且 `<= 32768` 字符 |
| `--output` | `-o` | `String` | 否 | `text` | 输出模式，大小写不敏感，仅允许 `text`、`json`、`jsonl`；其他值退出码 `2` |
| `--timeout` | `-t` | `Integer` | 否 | 配置 `sableos.cli.run.default-timeout`（`60` 秒） | 本次运行总执行预算（单位：秒）；必须满足 `1 <= timeout <= sableos.cli.run.max-timeout`（默认 `3600`） |
| `--session` | `-s` | `String` | 否 | `null`（自动新建独立会话） | 指定复用既有会话 ID；若不存在或 `profileName != agent` 则拒绝（退出码 `2`），**绝不新建** |

### 1.2 非 TTY 与标准输入规则

1. **绝不隐式读 `System.in`**：未指定 `--stdin` 时，进程从头到尾不调用 `System.in.read(...)`（包括参数缺失、`ask_user`、审批场景），可在无 TTY、`/dev/null` 重定向、CI/Cron 后台子进程中确定性退出。
2. **`--stdin` 有界读取**：当指定 `--stdin` 时，按 UTF-8 字符流读取直至 EOF，最多读取 `32769` 个字符（用于检测超限并立即拒绝返回 `INPUT_TOO_LARGE` / 退出码 `2`，防止恶意/误接大流导致 OOM）。
3. **空白输入拒绝**：无论是 `--message "   "` 还是 `--stdin` 传入空管道（如 `printf "" | sableos run --agent demo --stdin`），均在阶段 A 校验拒绝（退出码 `2`，不启动 Spring、不建 `Session`、不建 `runId`）。

---

## 2. 两段式前置校验契约（未受理输入零 `runId`）

| 阶段 | 执行时机 | 校验项 | 失败错误码 | 退出码 | DB 写入行数 |
| --- | --- | --- | --- | --- | --- |
| 阶段 A（零 Spring） | 启动 `SableOsRuntime` 前 | Picocli 选项语法、缺少 `--agent`、非法 `--output`/`--timeout` | `INVALID_ARGUMENT` | `2` | `0` |
| 阶段 A（零 Spring） | 启动 `SableOsRuntime` 前 | `--message` 与 `--stdin` 同时提供或均未提供 | `INVALID_ARGUMENT` | `2` | `0` |
| 阶段 A（零 Spring） | 启动 `SableOsRuntime` 前 | 消息为空或纯空白 | `EMPTY_INPUT` | `2` | `0` |
| 阶段 A（零 Spring） | 启动 `SableOsRuntime` 前 | 消息长度 `> 32768` 字符 | `INPUT_TOO_LARGE` | `2` | `0` |
| 阶段 A（零 Spring） | 启动 `SableOsRuntime` 前 | `--timeout < 1` 或 `> maxTimeoutSeconds` | `INVALID_ARGUMENT` | `2` | `0` |
| 阶段 B（只读上下文） | Spring 就绪后、`SessionManager.open` 前 | `ProfileRegistry.get(agentName) == null` | `AGENT_NOT_FOUND` | `2` | `0` |
| 阶段 B（只读上下文） | Spring 就绪后、`SessionManager.open` 前 | `--session` 非空且 `SessionManager.get(sessionId)` 为空 | `SESSION_NOT_FOUND` | `2` | `0` |
| 阶段 B（只读上下文） | Spring 就绪后、`SessionManager.open` 前 | `--session` 所属 `profileName` 不等于 `--agent` | `SESSION_AGENT_MISMATCH` | `2` | `0` |

> **关键不变量**：任意阶段 A / 阶段 B 校验失败，**绝不**调用 `SessionManager.open(...)`、**绝不**调用 `RunCoordinator.accept(...)`、**绝不**调用 `ProviderService`；数据库中 `sessions`、`runs`、`llm_calls`、`tool_invocations` 新增行数严格为 `0`。

---

## 3. 五类确定性退出码表

| 退出码 | `SingleRunExitCode` | `RunStatus` | 触发场景 | `stdout` 行为（`text` / `json` / `jsonl`） | `stderr` 行为 |
| --- | --- | --- | --- | --- | --- |
| `0` | `COMPLETED` | `COMPLETED` | 运行正常完成，会话与审计落库 | `text`: 最终答复正文；`json`: 单对象（`status="COMPLETED"`）；`jsonl`: 完整事件序列 + 唯一 `RUN_TERMINAL(COMPLETED)` | 仅运行期诊断日志（可忽略） |
| `1` | `FAILED` | `FAILED` | Provider 故障（032 恢复耗尽/不可恢复）、能力违例、工具异常、无人值守 `ask_user` / 审批被拒 | `text`: 空；`json`: 单对象（`status="FAILED"`, `error!=null`）；`jsonl`: 已发事件 + 唯一 `RUN_TERMINAL(FAILED)` | 诊断日志 + 脱敏错误摘要 |
| `2` | `INPUT_ERROR` | *(无 / `REJECTED`)* | 参数/输入/Agent/Session 前置校验失败，或目标 `--session` 被 `WAITING_INPUT` 运行占用（`SESSION_BUSY`，未插入 `runs` 行） | `text`: 空；`json`: 单对象（`status="REJECTED"`, `runId=null`, `sessionId=null`）；`jsonl`: 空（0 行） | 清晰可读的参数/输入错误原因 |
| `124` | `TIMED_OUT` | `TIMED_OUT` | 超过 `--timeout` 或默认总预算 | `text`: 空；`json`: 单对象（`status="TIMED_OUT"`, `error.code="RUN_TIMED_OUT"`）；`jsonl`: 已发事件 + 唯一 `RUN_TERMINAL(TIMED_OUT)` | 诊断日志 + 超时摘要（含 `runId`） |
| `130` | `CANCELLED` | `CANCELLED` | 收到 `SIGINT` / `SIGTERM` 信号中断 | `text`: 空；`json`: 单对象（`status="CANCELLED"`, `error.code="RUN_CANCELLED"`）；`jsonl`: 已发事件 + 唯一 `RUN_TERMINAL(CANCELLED)` | 诊断日志 + 取消摘要（含 `runId`） |

---

## 4. `stdout` 与 `stderr` 通道隔离契约

1. **`stdout` 独占权**：在 `sableos run` 整个生命周期内，`stdout` 仅由 `SingleRunOutputWriter` 写入，采用 UTF-8 编码：
   - `SpringApplicationBuilder` 强制配置 `.bannerMode(Banner.Mode.OFF)` 与 `.logStartupInfo(false)`；
   - `RunCommand` 在启动 Spring 前设置系统属性 `SABLEOS_LOG_TARGET=System.err`，由 `logback-spring.xml` 的 `<target>${SABLEOS_LOG_TARGET:-System.out}</target>` 将 dev 彩色日志与 prod JSON 日志统一路由至 `stderr`；
   - `RunCommand` 捕获真实 `machineOut = System.out`，在运行期通过 `System.setOut(System.err)` 兜底拦截任何意外直接写 `System.out` 的三方库输出，`finally` 恢复原值；
   - 任何写入日志的用户可控参数（`--agent`、`--session` 等）均先经 `SensitiveDataSanitizer.sanitizeForLog(...)`（保留 `String.replaceAll("[\r\n]", "_")` 形态）。
2. **既有命令不受影响**：`sableos chat`、`sableos serve`、`sableos gateway` 以及所有轻命令不设置 `SABLEOS_LOG_TARGET`，不重定向 `System.out`，保持 100% 既有输出契约。

---

## 5. 无人值守模式契约（`ToolConfiguration` + 022 审批）

### 5.1 配置项（`application.yaml`）

```yaml
sableos:
  interaction:
    # 默认 false：chat（WebApplicationType.NONE）使用 ConsoleUserInteraction；
    # serve/gateway（Servlet web）自动无人值守；
    # sableos run 在启动 SpringApplicationBuilder 时强制注入 true，覆盖非 Web 默认行为。
    unattended: false
  cli:
    run:
      default-timeout: 60s
      max-timeout: 3600s
      shutdown-grace: 3s
```

### 5.2 `ToolConfiguration` 装配签名兼容演进

```java
// sableos-boot/src/main/java/com/sableos/boot/tool/ToolConfiguration.java
@Bean
public UserInteraction userInteraction(
    ApplicationContext applicationContext,
    @Value("${sableos.interaction.unattended:false}") boolean unattended) {
  return resolveUserInteraction(applicationContext instanceof WebApplicationContext, unattended);
}

/** 保留原单参重载兼容既有单测。 */
static UserInteraction resolveUserInteraction(boolean servletWeb) {
  return resolveUserInteraction(servletWeb, false);
}

static UserInteraction resolveUserInteraction(boolean servletWeb, boolean unattended) {
  if (servletWeb || unattended) {
    return new UnsupportedUserInteraction();
  }
  return new ConsoleUserInteraction();
}
```

### 5.3 `ask_user` 与 022 审批失败收敛

- `ask_user`：触发 `UnsupportedUserInteraction.ask(...)` → 抛出 `UnsupportedOperationException` → `ToolExecutor` 记录失败审计到 `tool_invocations(run_id, tool_call_id, success=false)` 并转为 `UnattendedInteractionException`（在 `com.sableos.core.run` 定义）终止当前 ReAct 循环 → `RunCoordinator` 单终态 CAS 置为 `FAILED(terminalReason = "UNATTENDED_INTERACTION_UNSUPPORTED")` → 退出码 `1`。
- 022 工具审批门禁：当处于无人值守模式（`sableos.interaction.unattended=true` 或 `RunContext.entryPoint().equals("cli_run")`）且工具命中审批策略时，不创建 `PENDING` 交互、不进入 `WAITING_INPUT`，直接记录拒绝审计并抛出 `UnattendedInteractionException` → `FAILED(terminalReason = "UNATTENDED_INTERACTION_UNSUPPORTED")` → 退出码 `1`。

---

## 6. 核心 Java 服务契约（`com.sableos.core.run`）

```java
package com.sableos.core.run;

import com.sableos.core.provider.Usage;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

public enum SingleRunOutputFormat {
  TEXT,
  JSON,
  JSONL
}

public enum SingleRunExitCode {
  COMPLETED(0),
  FAILED(1),
  INPUT_ERROR(2),
  TIMED_OUT(124),
  CANCELLED(130);

  private final int code;
  SingleRunExitCode(int code) { this.code = code; }
  public int code() { return code; }

  public static SingleRunExitCode fromStatus(RunStatus status) { ... }
}

public record SingleRunRequest(
    String agentName,
    String message,
    SingleRunOutputFormat outputFormat,
    Duration timeout,
    String sessionId,
    String operatorId) {}

public record SingleRunError(String code, String message) {}

public record SingleRunUsage(
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens,
    int llmCallCount,
    List<String> missingFields) {}

public record SingleRunOutput(
    String status,
    int exitCode,
    String agent,
    String runId,
    String sessionId,
    String traceId,
    String reply,
    SingleRunError error,
    SingleRunUsage usage,
    long durationMs,
    boolean partialOutputIncomplete,
    Instant finishedAt) {}

/** 无人值守运行命中 ask_user 或人工审批门禁时的快速失败异常。 */
public final class UnattendedInteractionException extends RuntimeException {
  private final String interactionKind; // "QUESTION" | "APPROVAL"
  private final String toolName;
  ...
}

/**
 * 单次非交互执行编排服务（纯 core，可无 Spring/无 Picocli 独立单测）。
 */
public interface SingleRunService {

  /**
   * 执行一次非交互单次运行。
   *
   * @param request 经阶段 A 初步校验的单次请求
   * @param externalCancellation 由外层信号钩子或测试注入的取消令牌（可为 null，为 null 时内部自建）
   * @param eventListener 非 null 时（如 jsonl 模式）实时接收本 run 的统一 RunEvent（含唯一 RUN_TERMINAL）
   * @return 不可变终态结果视图（含精确退出码、脱敏错误、三态用量与 runId/sessionId/traceId）
   */
  SingleRunOutput execute(
      SingleRunRequest request,
      CancellationToken externalCancellation,
      Consumer<RunEvent> eventListener);
}
```

> **`TraceContext` 常量补充**：在 `com.sableos.core.trace.TraceContext` 新增 `public static final String CHANNEL_CLI_RUN = "cli-run";`，确保 `SessionManager.open(TraceContext.CHANNEL_CLI_RUN, operatorId, agentName, OpenIntent.NEW)` 与 MDC `channel` 字段口径一致。

---

## 7. 信号取消与优雅退出时序（SIGINT / SIGTERM）

```mermaid
sequenceDiagram
    participant OS as OS / CI Runner
    participant Hook as SingleRunShutdownHook
    participant Main as Main Thread (RunCommand)
    participant Coord as RunCoordinator / ReActLoop
    participant DB as SQLite / JPA
    participant Out as machineOut (stdout)

    OS->>Hook: SIGINT / SIGTERM
    Hook->>Hook: signalTriggered = true
    Hook->>Coord: cancellationToken.cancel(USER_CANCELLED)
    Coord->>Coord: 触发在途 HTTP/工具取消回调；禁止启动新步骤
    Coord->>DB: 单终态 CAS -> runs.status = CANCELLED + 已完成审计落库
    Coord-->>Main: 返回 SingleRunOutput(status=CANCELLED, exitCode=130)
    Main->>Out: 写出唯一 RUN_TERMINAL(CANCELLED) 或 SingleRunOutput JSON 并 flush()
    Main->>DB: context.close()（提交/刷盘 WAL）
    Main->>Hook: settledLatch.countDown()
    Hook->>Hook: settledLatch.await(shutdownGrace=3s) 返回
    Hook->>OS: Runtime.getRuntime().halt(130)
```

**关键保障**：
1. `SpringApplicationBuilder.registerShutdownHook(false)` 禁止 Spring 提前关闭数据库连接池，确保取消终态与已发生的 `llm_calls`/`tool_invocations` 审计 100% 落库。
2. 主线程在 `signalTriggered == true` 时绝不调用 `System.exit(...)`，避免与 JVM Shutdown 锁死锁。
3. 若主线程在宽限窗口（默认 `3s`）内仍被极端不可中断阻塞卡住，`Hook` 超时后仍会 `halt(130)`，确保 CI 进程绝不永久悬挂；下次启动时 018 的孤儿收敛机制会将未终态遗留 run 收敛为 `FAILED(RESTART_INTERRUPTED)`。
