# Contract: 工具授权交集与按需发现（`com.sableos.core.tool` & `discover_tools`）

> 定义 021 中与「执行期授权交集」「拒绝审计」「执行属性元数据」及「按需发现工具 `discover_tools`」相关的全部 Java 契约、JSON Schema、配置与安全红线。

## 1. 核心接口与值对象（`sableos-core` / `com.sableos.core.tool`）

### 1.1 `SideEffectClass` & `ToolExecutionAttributes` & `@ToolAttributes`

```java
package com.sableos.core.tool;

public enum SideEffectClass {
  READ_ONLY,
  WRITE,
  EXTERNAL_NOTIFY,
  UNKNOWN
}

public record ToolExecutionAttributes(
    boolean readOnly,
    boolean parallelizable,
    SideEffectClass sideEffectClass) {

  public static final ToolExecutionAttributes DEFAULT_UNKNOWN =
      new ToolExecutionAttributes(false, false, SideEffectClass.UNKNOWN);
  public static final ToolExecutionAttributes READ_ONLY_PARALLEL =
      new ToolExecutionAttributes(true, true, SideEffectClass.READ_ONLY);
  public static final ToolExecutionAttributes READ_ONLY_SERIAL =
      new ToolExecutionAttributes(true, false, SideEffectClass.READ_ONLY);
  public static final ToolExecutionAttributes WRITE_SERIAL =
      new ToolExecutionAttributes(false, false, SideEffectClass.WRITE);
  public static final ToolExecutionAttributes EXTERNAL_NOTIFY_SERIAL =
      new ToolExecutionAttributes(false, false, SideEffectClass.EXTERNAL_NOTIFY);

  public ToolExecutionAttributes {
    if (sideEffectClass == null) {
      throw new IllegalArgumentException("sideEffectClass 不能为空");
    }
    if (readOnly && sideEffectClass != SideEffectClass.READ_ONLY) {
      throw new IllegalArgumentException("readOnly=true 时 sideEffectClass 必须为 READ_ONLY");
    }
    if (parallelizable && (!readOnly || sideEffectClass != SideEffectClass.READ_ONLY)) {
      throw new IllegalArgumentException("仅允许已验证的 READ_ONLY 工具声明 parallelizable=true");
    }
  }

  public boolean isParallelReadOnly() {
    return readOnly && parallelizable && sideEffectClass == SideEffectClass.READ_ONLY;
  }
}
```

```java
package com.sableos.core.tool;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 标注在 @Tool 方法上，供 ToolRegistry.registerAnnotated 解析为 ToolExecutionAttributes。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ToolAttributes {
  boolean readOnly() default false;
  boolean parallelizable() default false;
  SideEffectClass sideEffectClass() default SideEffectClass.UNKNOWN;
}
```

### 1.2 `SableTool` 与 `ToolCatalog` 向后兼容扩展

```java
public interface SableTool {
  String getName();
  String getDescription();
  String getInputSchema();
  ToolResult execute(JsonNode input);

  /** 默认保守为 UNKNOWN 串行；受信任工具显式声明只读/可并行。 */
  default ToolExecutionAttributes executionAttributes() {
    return ToolExecutionAttributes.DEFAULT_UNKNOWN;
  }
}

public interface ToolCatalog {
  List<SableTool> toolsFor(Profile profile);
  SableTool find(String name);

  /** 工具当前是否可用（已注册且未禁用/未失联）。 */
  default boolean isAvailable(String name) {
    return find(name) != null;
  }

  /** 按名集合过滤（保序，忽略未注册项），供授权与发现服务复用。 */
  default List<SableTool> findAll(Collection<String> names) {
    if (names == null || names.isEmpty()) {
      return List.of();
    }
    List<SableTool> result = new ArrayList<>();
    for (String name : names) {
      SableTool tool = find(name);
      if (tool != null) {
        result.add(tool);
      }
    }
    return List.copyOf(result);
  }
}
```

### 1.3 `ToolGrant`、`ToolDenialReason`、`ToolAuthorizationDecision` 与 `ToolAuthorizationService`

```java
public enum ToolDenialReason {
  UNKNOWN_TOOL,
  PROFILE_NOT_DECLARED,
  RUN_GRANT_DENIED,
  TOOL_REVOKED,
  TOOL_UNAVAILABLE
}

public enum ToolExecutionMode {
  REAL,
  SIMULATED,
  SKIPPED,
  DENIED
}

public record ToolGrant(
    Set<String> directTools,
    Set<String> delegatableTools,
    Set<String> discoverableCatalog,
    Set<String> revokedTools) {

  public ToolGrant {
    directTools = (directTools == null) ? Set.of() : Set.copyOf(directTools);
    delegatableTools = (delegatableTools == null) ? Set.of() : Set.copyOf(delegatableTools);
    discoverableCatalog = (discoverableCatalog == null) ? Set.of() : Set.copyOf(discoverableCatalog);
    revokedTools = (revokedTools == null) ? Set.of() : Set.copyOf(revokedTools);
  }

  public static ToolGrant fromProfile(Profile profile) { ... }
  public ToolGrant narrowDirect(Set<String> allowedSubset) { ... }
  public ToolGrant revoke(String toolName) { ... }
}

public record ToolAuthorizationDecision(
    boolean allowed,
    ToolDenialReason reason,
    String message) {

  public static ToolAuthorizationDecision allow() {
    return new ToolAuthorizationDecision(true, null, null);
  }

  public static ToolAuthorizationDecision deny(ToolDenialReason reason, String message) {
    return new ToolAuthorizationDecision(false, reason, message);
  }
}

public interface ToolAuthorizationService {

  /** 每次工具正式执行前实时裁决；按固定顺序检查：存在性 → Profile 声明 → Grant 直调 → 撤权/可用性。 */
  ToolAuthorizationDecision authorizeExecution(
      Profile profile, ToolGrant grant, String toolName);

  /** 计算当前运行有效工具范围（供 PromptBuilder 与 discover_tools 共用）。 */
  EffectiveToolScope resolveScope(Profile profile, ToolGrant grant);

  /** 返回当前允许通过 discover_tools 检索的延迟工具列表（已完成授权交集与可用性过滤）。 */
  List<SableTool> discoverableTools(Profile profile, ToolGrant grant);

  /** 计算本轮发给模型的可见工具列表：未启用发现保原序；启用发现则输出 常用 + discover_tools + (已发现 ∩ 仍授权延迟)。 */
  List<SableTool> visibleToolsForPrompt(
      Profile profile, ToolGrant grant, SessionToolDiscoveryState discoveryState, String sessionId);
}
```

**授权裁决顺序（强约定，对应 TC-021-01）**：
1. `catalog.find(toolName) == null` → `DENY(UNKNOWN_TOOL, "[DENIED:UNKNOWN_TOOL] 未注册的工具：" + toolName)`
2. `!profile.declaresTool(toolName)` → `DENY(PROFILE_NOT_DECLARED, "[DENIED:PROFILE_NOT_DECLARED] 当前 Profile 未声明工具：" + toolName)`
3. `grant == null || !grant.directTools().contains(toolName)` → `DENY(RUN_GRANT_DENIED, "[DENIED:RUN_GRANT_DENIED] 本次运行授权不包含工具：" + toolName)`
4. `grant.revokedTools().contains(toolName)` → `DENY(TOOL_REVOKED, "[DENIED:TOOL_REVOKED] 工具已被撤销权限：" + toolName)`
5. `!catalog.isAvailable(toolName)` → `DENY(TOOL_UNAVAILABLE, "[DENIED:TOOL_UNAVAILABLE] 工具当前已禁用或依赖服务不可用：" + toolName)`
6. 否则 → `ALLOW`

**安全不变量**：
- `grant.delegatableTools()` **绝不**在 `authorizeExecution` 或 `discoverableTools` 中被合并进 `directTools`。
- `SessionToolDiscoveryState` **绝不**在 `authorizeExecution` 中参与放行判断；已发现但后被撤权/禁用的工具仍命中步骤 4 或步骤 5 被拒。

### 1.4 `ToolInvocationAuditor` 扩展契约

```java
public interface ToolInvocationAuditor {

  /** 历史 7 参契约（保持向后兼容，单测 lambda 零破坏）。 */
  void record(
      String sessionId,
      String toolName,
      String inputJson,
      String resultJson,
      boolean success,
      String errorMessage,
      long durationMs);

  /** 018/021 完整 10 参契约（关联 runId / toolCallId / executionMode）。 */
  default void record(
      String sessionId,
      String runId,
      String toolCallId,
      String toolName,
      String inputJson,
      String resultJson,
      boolean success,
      String errorMessage,
      ToolExecutionMode executionMode,
      long durationMs) {
    record(sessionId, toolName, inputJson, resultJson, success, errorMessage, durationMs);
  }
}
```

- `JpaToolInvocationAuditor` 覆写 10 参方法，持久化 `run_id`、`tool_call_id`、`execution_mode`（`executionMode.name()`），并继续从 `TraceContext.traceId()` 读取 `trace_id`，保持 fail-closed。

### 1.5 `SessionToolDiscoveryState` 契约

```java
package com.sableos.core.tool;

public final class SessionToolDiscoveryState {
  public static final int MAX_DISCOVERED_PER_SESSION = 256;

  public Set<String> discoveredTools(String sessionId);
  public Set<String> markDiscovered(String sessionId, Collection<String> toolNames);
  public void clear(String sessionId);
}
```

- 仅在内存按 `sessionId` 分桶（`ConcurrentHashMap`）；严禁跨会话共享状态。

## 2. 内置发现工具 `discover_tools`（`sableos-tool`）

### 2.1 类与方法签名

- 类：`com.sableos.tool.builtin.DiscoveryTools`
- 方法：
  ```java
  @Tool(
      name = "discover_tools",
      description = "按名称或描述关键词查找当前会话已获准的按需工具，命中后其定义将在下一轮可用")
  @ToolAttributes(
      readOnly = false,
      parallelizable = false,
      sideEffectClass = SideEffectClass.WRITE)
  public String discoverTools(
      @ToolParam(required = true, description = "用于匹配工具名称或描述的关键词") String query,
      @ToolParam(required = false, description = "最多返回条数，默认 10，上限 20") Integer limit)
  ```

### 2.2 JSON Schema（Spring AI `@Tool` 生成等价物）

```json
{
  "type": "object",
  "properties": {
    "query": {
      "type": "string",
      "description": "用于匹配工具名称或描述的关键词"
    },
    "limit": {
      "type": "integer",
      "description": "最多返回条数，默认 10，上限 20"
    }
  },
  "required": ["query"]
}
```

### 2.3 执行语义与安全边界

1. 校验上下文：必须同时能取到当前 `Profile`（`ProfileContext.current()`）与当前 `sessionId`（`TraceContext.business(MDC_SESSION_ID)`）；缺一直接抛 `IllegalStateException`（不写全局桶，与 `TodoTools` 一致）。
2. 校验入参：`query` 为 `null` 或空白抛 `IllegalArgumentException("query 不能为空")`；`limit` 缺省 `10`，`< 1` 抛 `IllegalArgumentException`，`> 20` 截断为 `20`。
3. 授权过滤：通过 `ToolAuthorizationService.discoverableTools(profile, currentGrant)` 获取**仅限当前运行已获准且可用**的延迟工具候选集。全局注册表中未授权的工具绝不进入候选集，不会出现在返回结果或错误消息中（防枚举探测）。
4. 匹配规则：将 `query` 按空白分词为小写关键词列表，若工具 `name` 或 `description`（小写）包含任一关键词（或全匹配优先排序）即命中；截取前 `limit` 条。
5. 状态更新：将命中工具名写入 `discoveryState.markDiscovered(sessionId, matchedNames)`，**仅影响当前 `sessionId`**。
6. 返回文本：列出命中工具名与描述（如 `- <name>: <description>`）并说明「以上工具定义将在下一轮可见」；若零命中返回 `"未找到匹配的已授权按需工具"`。

### 2.4 `ToolSandboxWiringTest` 豁免契约

在 `sableos-tool/src/test/java/com/sableos/tool/sandbox/ToolSandboxWiringTest.java` 的 `EXEMPTIONS` 中新增精确一条：

```java
"com.sableos.tool.builtin.DiscoveryTools.discoverTools(java.lang.String, java.lang.Integer)",
"只检索内存中的已授权工具目录并更新当前会话的发现状态，不产生文件、进程或网络动作，没有涉外目标可供校验"
```

- 该条目受 `exemptions_must_reference_existing_tool_methods()` 自动校验，防止签名漂移。
- 其他所有既有内置涉外工具继续保留首行 `sandbox.enforce(...)` 红线，**不做任何放宽**。
