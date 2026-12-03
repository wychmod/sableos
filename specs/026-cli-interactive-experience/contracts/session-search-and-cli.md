# Contract: 会话搜索分页、REST API 与 CLI 交互通道

> 覆盖需求：`FR-001`、`FR-002`、`FR-003`、`FR-004`、`FR-005` 及 `TC-026-01` ~ `TC-026-03`。
> 遵循约束：`sableos-core` 零反向依赖；`sableos-channel-cli` 零 Spring 依赖；5 字段 `ApiResponse` 恒定形状；`ReentrantLock` 替代 `synchronized`。

---

## 1. 核心会话搜索契约（`sableos-core` / `com.sableos.core.session`）

### 1.1 值对象与异常

```java
package com.sableos.core.session;

import com.sableos.core.security.SessionVisibility;
import java.time.Instant;
import java.util.List;

public record SessionQuery(
    String keyword,
    String profileName,
    String status,
    Instant activeAfter,
    Instant activeBefore,
    String cursor,
    int limit) {

  public static final int DEFAULT_LIMIT = 20;
  public static final int MAX_LIMIT = 100;
  public static final int MAX_KEYWORD_LENGTH = 128;

  public SessionQuery {
    keyword = normalizeBlank(keyword);
    profileName = normalizeBlank(profileName);
    status = normalizeStatus(status);
    cursor = normalizeBlank(cursor);
    if (keyword != null && keyword.length() > MAX_KEYWORD_LENGTH) {
      throw new IllegalArgumentException("搜索关键词不能超过 128 个字符");
    }
    if (activeAfter != null && activeBefore != null && activeAfter.isAfter(activeBefore)) {
      throw new IllegalArgumentException("时间范围无效：activeAfter 不能晚于 activeBefore");
    }
    if (limit < 1 || limit > MAX_LIMIT) {
      throw new IllegalArgumentException("分页大小必须在 1 到 100 之间");
    }
  }

  public static SessionQuery firstPage(int limit) {
    return new SessionQuery(null, null, null, null, null, null, limit);
  }
}

public record SessionListItem(
    String id,
    String profileName,
    String channel,
    String userId,
    String status,
    Instant createdAt,
    Instant lastActiveAt,
    int messageCount,
    String ownerPrincipalId,
    SessionVisibility visibility) {}

public record SessionPage(
    List<SessionListItem> items,
    String nextCursor,
    boolean hasMore,
    int limit) {

  public SessionPage {
    items = (items == null) ? List.of() : List.copyOf(items);
  }
}

/** 游标格式非法、被篡改、筛选条件不匹配、已过期或锚点会话不存在/漂移时抛出（Web 映射为 HTTP 400）。 */
public final class InvalidSessionCursorException extends RuntimeException {
  public static final String SAFE_CLIENT_MESSAGE = "分页游标无效或已失效，请重新搜索";

  public InvalidSessionCursorException(String detail) {
    super(detail);
  }
}
```

### 1.2 `SessionManager.search(...)` 向后兼容扩展

```java
// 在既有 com.sableos.core.session.SessionManager 中追加：
default SessionPage search(SessionQuery query, Principal principal) {
  throw new UnsupportedOperationException("当前 SessionManager 实现不支持分页搜索");
}
```

**实现要求（`JpaSessionManager`）**：
1. 排序固定为 `last_active_at DESC, session_id DESC`，单页无重复、跨页无重复、无越权行。
2. 必须下推 018 `AccessAuthorizer` 规则到 SQL：
   - 匿名或未认证主体：仅 `visibility = 'unprotected'`；
   - 普通认证主体：`visibility = 'unprotected' OR owner_principal_id = :principalId`（若 `allowedAgents` 非空叠加 `profile_name IN (:allowedAgents)`）；
   - `ADMIN` 主体：可见全部会话。
3. `cursor != null` 时先校验 `SessionCursorCodec` + 筛选指纹 + TTL + O(1) 主键锚点一致性；任一失败抛 `InvalidSessionCursorException`，**不写库、不新建任何会话**。
4. 零匹配时返回 `new SessionPage(List.of(), null, false, query.limit())`，**不新建任何会话**。

---

## 2. REST API 契约（`sableos-web` / `SessionApiController`）

### 2.1 既有列表回归契约（不可破坏）

- **端点**：`GET /api/v1/sessions`
- **参数**：`status`（可选，`active` / `archived`）
- **响应**：`HTTP 200 OK`，固定 5 字段 `ApiResponse<List<SessionSummaryView>>`
  - `data` 恒为 JSON 数组（`SessionSummaryView[]`），**绝不改为分页对象**；
  - 按 `lastActiveAt` 倒序，最多返回 `100` 条（`ApiConstraints.MAX_SESSION_LIST`）；
  - 经 018 `listRecentVisible(...)` 存储层过滤，绝不泄露调用方无权的 `protected` 会话。

### 2.2 新增搜索与分页端点

- **端点**：`GET /api/v1/sessions/search`
- **认证与授权**：
  - `sableos.security.mode = enforced` 时未认证返回 `401`（5 字段 `ApiResponse`）；
  - `unauthenticated-local` 模式未认证仅返回 `unprotected` 会话；
  - 已认证主体严格按 018 `AccessAuthorizer` SQL 下推过滤，绝不返回他人 `protected` 会话。
- **Query 参数**：

| 参数 | 类型 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `keyword` | `String` | 否 | — | 匹配 `sessionId` / `profileName` / `status` / `channel`（忽略大小写，≤ 128 字符） |
| `profile` | `String` | 否 | — | 按 Agent（Profile 名）精确筛选 |
| `agent` | `String` | 否 | — | `profile` 别名；与 `profile` 同时传入且值不同时返回 `400` |
| `status` | `String` | 否 | — | `active` 或 `archived`；非法值返回 `400` |
| `activeAfter` | ISO-8601 `Instant` | 否 | — | 最后活跃时间下界（含） |
| `activeBefore` | ISO-8601 `Instant` | 否 | — | 最后活跃时间上界（含）；早于 `activeAfter` 返回 `400` |
| `cursor` | `String` | 否 | — | 上一页返回的 `nextCursor`；非法/过期/失配/漂移返回 `400` |
| `limit` | `int` | 否 | `20` | 单页条数，合法范围 `1..100`；越界返回 `400` |

- **成功响应（`HTTP 200 OK`，5 字段 `ApiResponse<SessionPageView>`）**：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "items": [
      {
        "id": "cli:wang:researcher:9f4a",
        "profileName": "researcher",
        "channel": "cli",
        "userId": "wang",
        "status": "active",
        "createdAt": "2026-12-01T08:00:00Z",
        "lastActiveAt": "2026-12-01T09:15:00Z",
        "messageCount": 6
      }
    ],
    "nextCursor": "djF8MTczMzA0NDUwMDAwMHxjbGk6d2FuZzpyZXNlYXJjaGVyOjlmNGF8YTFiMmMzZDRlNWY2MDcwOHwxNzMzMDQ4MTAwMDAw",
    "hasMore": true,
    "limit": 20
  },
  "timestamp": "2026-12-03T10:15:30.123Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

- **失效游标错误响应（`HTTP 400 Bad Request`，5 字段 `ApiResponse<Void>`）**：
  - `GlobalExceptionHandler` 新增 `@ExceptionHandler(InvalidSessionCursorException.class)`：
    - 日志侧仅记录经 `sanitize(ex.getMessage())`（`String.replaceAll("[\r\n]", "_")`）净化的内部原因；
    - 响应体固定返回 `ApiResponse.error(400, InvalidSessionCursorException.SAFE_CLIENT_MESSAGE)`，**绝不把原始 `cursor` 字符串反射回响应体**。

```json
{
  "code": 400,
  "message": "分页游标无效或已失效，请重新搜索",
  "data": null,
  "timestamp": "2026-12-03T10:15:31.005Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

---

## 3. CLI 命令与选项契约（`sableos-cli`）

### 3.1 `sableos chat`（`ChatCommand`）

| 选项 | 类型 | 默认值 | 兼容与行为约定 |
| --- | --- | --- | --- |
| `--profile` | `String` | `"default"` | 既有行为不变 |
| `--new` | `boolean` | `false` | 既有 017 行为不变（`OpenIntent.NEW`） |
| `--session` | `String` | `null` | 既有 017 行为不变（显式继续指定 ID，含已归档会话；不存在退出且零新建） |
| `--select` | `boolean` | `false` | **新增**：启动时进入交互式会话选择；与 `--new` 或 `--session` 互斥（同时给出时报错退出且零新建） |
| `--filter-agent` | `String` | `null` | **新增**：`--select` 初始 Agent 筛选条件 |
| `--filter-status` | `String` | `null` | **新增**：`--select` 初始状态筛选（`active` / `archived`） |
| `--filter-keyword` | `String` | `null` | **新增**：`--select` 初始关键词筛选 |
| `--plain` | `boolean` | `false` | **新增**：强制使用 `TerminalRenderMode.PLAIN`（零 ANSI 转义符） |

### 3.2 `sableos session list`（`SessionListCommand.ListCommand`）

- **无参数调用**（`sableos session list`）：100% 保持原查询 `ORDER BY last_active_at DESC LIMIT 100` 与原格式化输出（`%-40s %-16s %-9s %s%n`），既有 `SessionListCommandTest` 零改动全绿。
- **可选筛选与分页参数**（任一传入时切换至同等 Keyset 参数化 SQL）：
  - `--agent <name>`、`--status <active|archived>`、`--keyword <text>`、`--since <ISO-8601>`、`--until <ISO-8601>`、`--limit <1..100>`（默认 20）、`--cursor <token>`。
  - 若 `hasMore == true`，在列表末行打印 `下一页游标: <nextCursor>`。
  - 若匹配 0 行，打印 `未找到匹配的会话。`；若游标失效，向 `System.err` 打印 `分页游标无效或已失效，请重新搜索` 并返回，**零写入、零新建**。

---

## 4. 终端输入仲裁器契约（`sableos-core` / `com.sableos.core.terminal`）

```java
package com.sableos.core.terminal;

public enum InputRole {
  CHAT_LOOP,
  SESSION_SELECTOR,
  ASK_USER
}

public interface TerminalInputArbiter {

  /**
   * 在唯一底层读端上同步顺序读取一行。
   * 实现必须使用 ReentrantLock（严禁 synchronized），保证 JDK 21 虚拟线程不钉住载体线程。
   *
   * @param role 当前读端角色
   * @param prompt 非空时在持锁后、阻塞读行前打印提示符并 flush
   * @return 读取到的一行文本；EOF 时返回 null
   */
  String readLine(InputRole role, String prompt);

  /**
   * 原子切换当前运行视图通知钩子（如 COMPACT <-> DETAIL）。
   * 若在 ASK_USER 等待期间触发视图切换，视图切换后仍继续等待真正的用户答案，绝不提前消费或丢弃答案。
   */
  default void setViewSwitchHandler(java.util.function.Consumer<String> handler) {}
}
```

**顺序与无争抢不变量（对应 `FR-005` / `TC-026-03`）**：
1. 整个 CLI 进程（`CliChannel` 与 `ConsoleUserInteraction`）共享**唯一一个** `TerminalInputArbiter` 实例与**唯一一个** `BufferedReader`。
2. `CliChannel` 在把用户消息提交给 `AgentService` / `RunCoordinator` 后、收到 `RUN_TERMINAL` 前，**绝不**调用 `arbiter.readLine(CHAT_LOOP, ...)`。
3. 运行期间 `ConsoleUserInteraction.ask(question)` 调用 `arbiter.readLine(ASK_USER, ...)` 读取用户答案，该行输入只被 `ask_user` 消费一次，绝不泄漏到下一轮对话；若在等待回答前或回答过程中发生视图切换（如调用 `renderer.switchView(...)` 或通过注册的视图切换控制命令如 `:view detail`），仲裁器触发视图切换回调后继续等待非控制行作为答案返回给 `ask_user`。
4. 收到 `RUN_TERMINAL` 并完成输出刷出后，`CliChannel` 恢复 `arbiter.readLine(CHAT_LOOP, "> ")`，下一轮用户输入正常送达引擎。

---

## 5. `RunEventRenderer` 与 `CliChannel` 契约（`sableos-channel-cli`）

> `sableos-channel-cli` **严格保持零 Spring 依赖**，仅依赖 `sableos-core`（及 POM 既有 `picocli`）。

### 5.1 `RunEventRenderer`

```java
package com.sableos.channel.cli;

import com.sableos.core.run.RunEvent;
import com.sableos.core.terminal.TerminalRenderMode;
import com.sableos.core.terminal.TerminalViewMode;
import java.io.PrintStream;

public final class RunEventRenderer {

  public RunEventRenderer(PrintStream out, TerminalRenderMode renderMode);

  /** 按 018 RunEvent.seq 有序渲染单条事件；内部以 ReentrantLock 串行写 out，不与 ask_user 提示混行。 */
  public void onEvent(RunEvent event);

  /** 切换视图（COMPACT / DETAIL / toggle），线程安全且不触碰输入流。 */
  public TerminalViewMode switchView(TerminalViewMode target);
  public TerminalViewMode toggleView();
  public TerminalViewMode currentView();
  public TerminalRenderMode renderMode();
}
```

| 018 `RunEventType` | `TTY_RICH` 渲染 | `PLAIN` 渲染（重定向安全，零 `\u001B`） |
| --- | --- | --- |
| `RUN_ACCEPTED` | `DETAIL` 显示 dim 样式 `[run:<shortId>] 已受理`；`COMPACT` 静默 | `DETAIL` 显示 `[run:<shortId>] 已受理`；`COMPACT` 静默 |
| `TEXT_DELTA` | 增量行缓冲 ANSI Markdown（标题加粗青色、行内代码反色、代码块缩进、列表高亮） | 纯文本可读输出（保留换行与段落，剥离多余控制码，零 `\u001B`） |
| `TOOL_STARTED` | 黄色状态行 `[工具] <toolName> 执行中...`（`DETAIL` 追加脱敏 `argumentPreview`） | `[工具开始] <toolName>`（`DETAIL` 追加脱敏 `argumentPreview`） |
| `TOOL_FINISHED` | 绿/红状态行 `[工具] <toolName> 成功/失败 (<durationMs>ms)` + 脱敏 `summary` | `[工具完成] <toolName> 成功/失败 (<durationMs>ms): <summary>` |
| `RUN_WAITING` / `RUN_RESUMED` | 状态提示行 `[等待输入]` / `[继续执行]` | `[等待输入]` / `[继续执行]` |
| 未知非终态事件 | 静默跳过，更新 `lastSeq`，不抛异常 | 静默跳过，更新 `lastSeq`，不抛异常 |
| `RUN_TERMINAL` | 刷出残余 Markdown 缓冲；非 `COMPLETED` 打印红色终态与脱敏 `errorMessage`；`partialOutputIncomplete=true` 打印 `[输出未完成]` | 刷出残余文本缓冲；非 `COMPLETED` 打印 `[运行结束:<status>] <errorMessage>`；`partialOutputIncomplete=true` 打印 `[输出未完成]` |

### 5.2 `CliChannel` 向后兼容保证

- **保留全部既有公开/包级签名不变**：
  - `public CliChannel(AgentService agentService, SessionManager sessionManager)`
  - `public void run(String profileName, String userId)`
  - `public void run(String profileName, String userId, boolean startNew, String sessionId)`
  - `void run(String profileName, String userId, BufferedReader in, PrintStream out)`
  - `public void run(String profileName, String userId, boolean startNew, String sessionId, BufferedReader in, PrintStream out)`
  - `public Session openConversation(String profileName, String userId, boolean startNew, String sessionId, PrintStream out)`
- **新增增强构造与执行入口**：
  - `public CliChannel(AgentService agentService, SessionManager sessionManager, CliChannelDependencies dependencies)`（注入可选的 `RunCoordinator`/`RunEventBus`、`TerminalInputArbiter`、`WorkspacePathCompleter`、`ShortcutCommandRegistry`、`ToolAuthorizationService`、`ToolInvocationAuditor`、`Principal`）；
  - `public void run(CliChatOptions options, TerminalInputArbiter arbiter, PrintStream out)`：支持 `--select`、`/sessions`、双模事件渲染、视图切换、文件补全与快捷命令。
  - 当 `--select` 选中会话 `selectedId` 后，固定委派至 `openConversation(selected.profileName(), options.userId(), false, selectedId, out)`，**单一路径复用 017 显式继续语义**。
