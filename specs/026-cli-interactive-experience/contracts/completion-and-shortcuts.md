# Contract: 工作区文件名补全与快捷命令授权边界

> 覆盖需求：`FR-006`、`SC-002` 与 `TC-026-04`。
> 安全基准：复用 `AgentStore.resolveWithin`（工作区边界）、`WhitelistSandbox`（文件读白名单快照）与 021 `ToolAuthorizationService`（工具执行授权交集与 `DENIED` 审计）。

---

## 1. 工作区文件名补全契约（`sableos-core` + `sableos-tool`）

### 1.1 `FilePathReadAllowance`（`sableos-core` 倒置接口）

```java
package com.sableos.core.terminal;

import java.nio.file.Path;

/**
 * 文件只读白名单判定契约（依赖倒置：接口在 core，生产实现在 sableos-tool 复用 WhitelistSandbox 策略快照）。
 * 空配置或异常路径一律返回 false（fail-closed）。
 */
@FunctionalInterface
public interface FilePathReadAllowance {
  boolean isReadAllowed(Path absolutePath);

  FilePathReadAllowance DENY_ALL = path -> false;
}
```

- **生产实现**：`com.sableos.tool.sandbox.WhitelistFileReadAllowance`（`sableos-tool`），读取 `WhitelistSandbox` 当前的不可变 `WhitelistPolicy` 快照，使用与 `WhitelistSandbox.checkFilePath` 完全相同的 `WhitelistPolicy.resolveRealPath(target)` 校验逻辑（无锁、零策略分叉、防软链逃逸）。

### 1.2 `WorkspacePathCompleter`（`sableos-core` / `com.sableos.core.terminal`）

```java
package com.sableos.core.terminal;

import java.nio.file.Path;
import java.util.List;

public final class WorkspacePathCompleter {

  public static final int DEFAULT_MAX_DEPTH = 6;
  public static final int DEFAULT_MAX_CANDIDATES = 50;

  public WorkspacePathCompleter(
      Path workspaceRoot,
      FilePathReadAllowance readAllowance,
      int maxDepth,
      int maxCandidates);

  /**
   * 按相对路径前缀返回当前会话有权访问的工作区文件候选（统一以 '/' 分隔的相对路径，字典序排序）。
   *
   * <p>安全保证：
   * 1. 仅扫描 workspaceRoot 内的常规文件（含校验通过的软链）；
   * 2. 任一绝对路径（'/'、Windows 盘符、UNC）或含 '..' 越出 workspaceRoot 的前缀，直接返回空列表；
   * 3. 逐条解析 realPath：必须同时满足 realPath.startsWith(realWorkspaceRoot)
   *    AND readAllowance.isReadAllowed(realPath)；
   * 4. 跳过隐藏凭据与内部运行文件（.db / .db-wal / .db-shm / .env / *.key / *.pem）。
   */
  public List<String> complete(String prefix);

  /**
   * 兼容 AgentStore 边界与 025 活动任务工作区切换：返回一个限定到特定子根（必须仍在合法范围内）的补全器视图。
   */
  public WorkspacePathCompleter scopedTo(Path subWorkspaceRoot);
}
```

### 1.3 CLI 触发与防泄露规则

| 触发形态 | 行为 | 越界前缀示例（如 `../secret`、`/etc/pass`、`C:\Windows`、或指向工作区外/未入白名单的同名同前缀文件） |
| --- | --- | --- |
| `/files [prefix]` | 打印至多 50 条合法相对路径候选；零命中提示 `当前工作区允许范围内未找到匹配文件` | 返回 0 条候选；**绝不输出范围外文件名、真实绝对路径或父目录结构** |
| 行内 `@<prefix>` | 唯一命中时替换为合法相对路径；多命中时经 `TerminalInputArbiter` 展示编号供选择；零命中保持原样并提示未找到允许的文件 | 绝不把范围外文件纳入候选或展开 |

**关键不变量（对应 `TC-026-04`）**：
- 若工作区内存在允许文件 `notes-allowed.md`，同时在工作区外（或白名单外、或经符号链接指向工作区外）存在同前缀文件 `notes-secret.md`：
  - `completer.complete("notes-")` 必须**仅返回** `["notes-allowed.md"]`；
  - `notes-secret.md` 在候选列表、日志与提示文本中均**零出现**。

---

## 2. 快捷命令模型与 YAML 配置 Schema

### 2.1 `TerminalShortcutCommand`（`sableos-core` / `com.sableos.core.terminal`）

```java
package com.sableos.core.terminal;

import java.util.Map;
import java.util.Set;

public enum ShortcutKind {
  BUILTIN,
  CUSTOM_PROMPT,
  CUSTOM_TOOL
}

public record TerminalShortcutCommand(
    String name,
    String description,
    ShortcutKind kind,
    String promptTemplate,
    String targetTool,
    Set<String> requiredTools,
    Map<String, Object> defaultArgs,
    boolean enabled) {

  public TerminalShortcutCommand {
    // name 校验: ^[a-z][a-z0-9_-]{0,31}$
    // kind == CUSTOM_PROMPT -> promptTemplate 非空且 <= 4096 字符
    // kind == CUSTOM_TOOL   -> targetTool 非空且自动并入 requiredTools
    requiredTools = normalizeRequiredTools(kind, targetTool, requiredTools);
    defaultArgs = (defaultArgs == null) ? Map.of() : Map.copyOf(defaultArgs);
  }
}
```

### 2.2 内置保留命令清单（不可被自定义 YAML 覆盖）

| 命令 | 说明 | 操作范围 | 工具需求 |
| --- | --- | --- | --- |
| `/help` | 列出当前会话可用的内置与已授权快捷命令 | 纯本地只读展示 | 无 |
| `/quit` | 退出当前 CLI 对话循环 | 纯本地会话结束 | 无 |
| `/sessions [keyword]` | 唤起交互式会话搜索与分页选择器 | 复用 `SessionManager.search` + `openConversation` | 无 |
| `/new` | 在当前 Profile 下显式新开一条会话（`OpenIntent.NEW`） | 复用 017 `SessionManager.open(..., NEW)` | 无 |
| `/view [compact\|detail\|toggle]` | 切换终端事件展示视图 | 纯本地 `RunEventRenderer` 状态切换 | 无 |
| `/files [prefix]` | 列出当前会话工作区允许范围内的匹配文件 | 复用 `WorkspacePathCompleter` | 无 |

### 2.3 自定义快捷命令配置 Schema（`<workspaceRoot>/cli_commands.yaml`）

```yaml
version: 1
commands:
  - name: summarize-file
    description: 读取工作区文件并输出要点摘要
    kind: CUSTOM_PROMPT
    promptTemplate: "请读取并总结以下内容：{args}"
    requiredTools:
      - file_read
    enabled: true

  - name: list-todos
    description: 查看当前会话待办清单
    kind: CUSTOM_TOOL
    targetTool: todo_list
    requiredTools:
      - todo_list
    defaultArgs: {}
    enabled: true
```

**加载校验规则**：
1. `<workspaceRoot>/cli_commands.yaml` 不存在时：静默返回仅含内置命令的注册表（零异常）。
2. `version` 非 `1` 或顶层结构非法：记 `WARN` 日志并降级为仅内置命令，不阻断 `sableos chat` 启动。
3. 单条命令存在以下问题时跳过该条并记 `WARN`（日志值经 `replaceAll("[\r\n]", "_")` 净化）：
   - `name` 不符合 `^[a-z][a-z0-9_-]{0,31}$`；
   - `name` 与 6 个内置保留命令同名（严禁劫持 `/quit`、`/sessions` 等）；
   - `name` 重复声明（保留先声明项，跳过后重复项）；
   - `CUSTOM_PROMPT` 缺 `promptTemplate` 或 `CUSTOM_TOOL` 缺 `targetTool`。

---

## 3. `ShortcutCommandRegistry` 与 021 授权边界契约

### 3.1 Java 接口与裁决结果（`sableos-core` / `com.sableos.core.terminal`）

```java
package com.sableos.core.terminal;

import com.sableos.core.profile.Profile;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolGrant;
import java.util.List;
import java.util.Optional;

public record ShortcutResolution(
    boolean allowed,
    TerminalShortcutCommand command,
    String deniedToolName,
    ToolAuthorizationDecision denialDecision,
    String message) {

  public static ShortcutResolution allow(TerminalShortcutCommand command) {
    return new ShortcutResolution(true, command, null, null, null);
  }

  public static ShortcutResolution deny(
      TerminalShortcutCommand command,
      String deniedToolName,
      ToolAuthorizationDecision decision,
      String message) {
    return new ShortcutResolution(false, command, deniedToolName, decision, message);
  }
}

public final class ShortcutCommandRegistry {

  public ShortcutCommandRegistry(
      List<TerminalShortcutCommand> customCommands,
      ToolAuthorizationService toolAuthorizationService);

  /**
   * 返回当前会话可见的快捷命令列表（供 /help 与 '/' 前缀补全使用）：
   * - 包含全部 BUILTIN 命令；
   * - 仅包含 enabled=true 且其 requiredTools 全部通过 021 ToolAuthorizationService.authorizeExecution 的自定义命令。
   */
  public List<TerminalShortcutCommand> listAvailable(Profile profile, ToolGrant grant);

  /**
   * 按前缀补全当前会话可见的快捷命令名（带前导 '/'）。未授权或禁用的自定义命令绝不出现。
   */
  public List<TerminalShortcutCommand> complete(String prefix, Profile profile, ToolGrant grant);

  /**
   * 执行前实时裁决（即便用户跳过补全直接键入 /<name> 也必经此处）：
   * 1. 未登记或已禁用 -> 返回 denied（不执行）；
   * 2. BUILTIN -> 返回 allowed；
   * 3. CUSTOM_* -> 对 requiredTools 逐一调用 ToolAuthorizationService.authorizeExecution(profile, grant, toolName)；
   *    任一不通过 -> 返回 denied（携带被拒工具名与 021 ToolAuthorizationDecision）。
   */
  public ShortcutResolution resolveForExecution(String name, Profile profile, ToolGrant grant);

  /** 仅用于诊断/管理核查的原始登记只读视图（不绕过 resolveForExecution）。 */
  public Optional<TerminalShortcutCommand> findRegistered(String name);
}
```

### 3.2 执行期三道防线（零提权、零绕过、必落拒绝审计）

1. **防线一（补全隐藏）**：`complete(prefix, profile, grant)` 逐一检查 `ToolAuthorizationService.authorizeExecution(profile, grant, tool)`，无权命令不进入补全候选。
2. **防线二（调用拦截 + 拒绝审计）**：用户显式键入 `/<cmd>` 调用未授权命令（例如命令声明需要 `shell_exec`，而当前 `Profile` 未声明或 `ToolGrant` 已撤销 `shell_exec`）：
   - `resolveForExecution(...)` 返回 `allowed = false`；
   - `CliChannel` 通过 `ToolInvocationAuditor.record(...)` 写入一条完整 021 拒绝审计记录：
     - `sessionId = session.id()`
     - `runId = RunContext.currentRunId()`（有活跃 run 时关联，否则 `null`）
     - `toolCallId = "shortcut:" + cmd.name() + ":" + deniedTool`
     - `toolName = deniedTool`
     - `success = false`
     - `executionMode = ToolExecutionMode.DENIED`
     - `errorMessage = decision.message()`（如 `[DENIED:PROFILE_NOT_DECLARED] ...`）
   - 终端打印清晰拒绝提示，**不向模型或工具派发任何执行，目标工具调用次数恒为 `0`**。
3. **防线三（执行期权限不变式）**：
   - 对于通过预检的 `CUSTOM_PROMPT` 或 `CUSTOM_TOOL` 命令：
     - 实际执行**严禁**构造更宽的 `ToolGrant`，**严禁**临时修改 `Profile.tools()`，**严禁**直接调用 `SableTool.execute(...)` 绕开 `ToolExecutor`；
     - 即使命令模板的提示词试图诱导模型（或用户在 `{args}` 中显式要求）调用未授权工具（如 `http_post` / `shell_exec`），进入 `ReActLoop` → `ToolExecutor` 后仍由 021 `ToolAuthorizationService` 实时拦截、拒绝执行并写入 `execution_mode = DENIED` 审计；涉外参数仍由 `Sandbox.enforce(...)` 强制兜底。

### 3.3 配置项汇总（`application.yaml`）

```yaml
sableos:
  cli:
    session-page-size: 20                 # 默认分页条数（1..100）
    cursor-ttl: 24h                       # 会话搜索游标有效期
    completion:
      max-depth: 6                        # 工作区补全最大目录深度
      max-candidates: 50                  # 单次补全最多返回候选数
    commands-file: cli_commands.yaml      # 相对 workspace.root 的自定义快捷命令配置文件名
```
