# Core Contracts: `com.sableos.core.skill.*` 与 `com.sableos.core.mcp.*`

> 本契约定义 `sableos-core` 中与 Skill 分发验证、相对软链接绑定扫描、远端 MCP 传输/凭据引用/状态单一权威源相关的全部接口与不可变值对象。所有类型遵守 `ArchitectureTest` 红线（零反向依赖 `tool`/`storage`/`web`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

## 1. Skill 分发与绑定契约（`com.sableos.core.skill`）

### 1.1 枚举与不可变值对象

```java
package com.sableos.core.skill;

import java.time.Instant;
import java.util.List;

public enum SkillPackageStatus {
  ACTIVE,
  SUPERSEDED,
  REMOVED,
  REJECTED
}

public enum SkillSourceType {
  ZIP_ARCHIVE,
  DIRECTORY_SNAPSHOT,
  LOCAL_PATH
}

public record SkillValidationIssue(String code, String path, String message) {}

public record SkillValidationReport(
    boolean valid,
    String skillName,
    String version,
    String sha256,
    long totalBytes,
    int fileCount,
    List<String> scriptPaths,
    List<SkillValidationIssue> issues) {

  public SkillValidationReport {
    scriptPaths = (scriptPaths == null) ? List.of() : List.copyOf(scriptPaths);
    issues = (issues == null) ? List.of() : List.copyOf(issues);
  }
}

public record SkillBindingImpact(
    String skillName,
    String currentVersion,
    List<String> boundAgents,
    boolean hasBrokenLinks,
    List<String> brokenLinkAgents) {

  public SkillBindingImpact {
    boundAgents = (boundAgents == null) ? List.of() : List.copyOf(boundAgents);
    brokenLinkAgents = (brokenLinkAgents == null) ? List.of() : List.copyOf(brokenLinkAgents);
  }
}

public record SkillPackage(
    long id,
    String name,
    String version,
    SkillSourceType sourceType,
    String sourceRef,
    String sha256,
    String description,
    long totalBytes,
    int fileCount,
    SkillPackageStatus status,
    String validationSummary,
    String importedBy,
    Instant importedAt,
    Instant activatedAt,
    Instant updatedAt) {}

public record SkillImportResult(
    SkillPackage registeredPackage,
    SkillValidationReport validationReport,
    SkillBindingImpact bindingImpact,
    boolean upgraded,
    String previousVersion) {}

public record SkillPackageDetail(
    SkillPackage activePackage,
    List<SkillPackage> versionHistory,
    SkillBindingImpact bindingImpact) {

  public SkillPackageDetail {
    versionHistory = (versionHistory == null) ? List.of() : List.copyOf(versionHistory);
  }
}

public record BoundSkillContent(
    String agentName,
    String skillName,
    String description,
    String bodyMarkdown,
    String resolvedSkillDir) {}
```

### 1.2 领域异常（供 `GlobalExceptionHandler` 精准映射）

```java
package com.sableos.core.skill;

import java.util.List;

/** 400 — 包结构、越界路径、软链逃逸、超体积、缺失 SKILL.md 或 frontmatter 非法。 */
public final class SkillValidationException extends RuntimeException {
  private final SkillValidationReport report;
  public SkillValidationException(String message, SkillValidationReport report) { ... }
  public SkillValidationReport report() { return report; }
}

/** 409 — 同名同版本重复导入。 */
public final class SkillDuplicateVersionException extends RuntimeException {
  public SkillDuplicateVersionException(String skillName, String version) { ... }
}

/** 409 — 删除仍被至少一个 Agent 受控相对软链接引用的 Skill。 */
public final class SkillInUseException extends RuntimeException {
  private final String skillName;
  private final List<String> boundAgents;
  public SkillInUseException(String skillName, List<String> boundAgents) { ... }
  public String skillName() { return skillName; }
  public List<String> boundAgents() { return boundAgents; }
}

/** 运行期工具拒绝 — 当前 Agent 未通过受控相对软链接绑定该 Skill。 */
public final class SkillNotBoundException extends RuntimeException {
  public SkillNotBoundException(String agentName, String skillName) { ... }
}
```

### 1.3 `SkillPackageStore` 与 `SkillDistributionService`

```java
package com.sableos.core.skill;

import com.sableos.core.security.Principal;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 存储契约（实现落在 sableos-storage/com.sableos.storage.skill.JpaSkillPackageStore）。 */
public interface SkillPackageStore {
  SkillPackage save(SkillPackage skillPackage);
  Optional<SkillPackage> findActiveByName(String name);
  Optional<SkillPackage> findByNameAndVersion(String name, String version);
  List<SkillPackage> listActive();
  List<SkillPackage> listHistoryByName(String name);
  boolean existsByNameAndVersion(String name, String version);
  void markSuperseded(String name, String previousVersion, Instant now);
  void markRemoved(String name, Instant now);
}

/** Skill 分发核心编排契约（实现落在 sableos-core，严禁触发任何 Skill 脚本）。 */
public interface SkillDistributionService {

  /** 管理员提交 zip 压缩包：先 401/403 鉴权，再隔离暂存、校验、影响分析、原子切换生效目录并落库。 */
  SkillImportResult importZip(
      Principal actor, String expectedName, String version, String sourceRef, InputStream zipStream);

  /** 管理员提交相对路径文件映射（JSON 导入或单测夹具共用同一校验与原子切换链）。 */
  SkillImportResult importFiles(
      Principal actor,
      String expectedName,
      String version,
      String sourceRef,
      Map<String, byte[]> files);

  /** 列出全部已登记生效的 Skill 及其当前绑定 Agent 列表（需管理员或具备查看权限的主体）。 */
  List<SkillPackageDetail> listSkills(Principal actor);

  /** 查询单个 Skill 的生效版本、历史版本与绑定影响。 */
  Optional<SkillPackageDetail> getSkill(Principal actor, String name);

  /** 实时扫描 .sableos/agents/*/skills/ 相对软链接，返回绑定与断链影响分析（只读，不修改磁盘）。 */
  SkillBindingImpact inspectBindings(Principal actor, String name);

  /** 移除零引用的 Skill；若存在任一 Agent 相对软链接引用则抛 SkillInUseException(409) 且保留原目录与版本。 */
  void deleteSkill(Principal actor, String name);
}
```

### 1.4 `ContextLoader` 按需读取契约扩展（`com.sableos.core.context.ContextLoader`）

```java
// 保留既有 systemPrompt(Profile) 元数据披露行为不变（ProgressiveDisclosureTest 全绿）
public BoundSkillContent readBoundSkillBody(String agentName, String skillName);
```

- **强制规则**：
  1. `skillName` 必须通过 `AgentStore.isValidName(skillName)`；
  2. `<agentsDir>/<agentName>/skills/<skillName>` 必须存在且 `Files.isSymbolicLink(entry)` 为真；
  3. `entry.toRealPath()` 必须落在 `skillsRoot.toRealPath()` 内，且目标目录内存在普通文件 `SKILL.md`；
  4. 任何一项不满足均抛 `SkillNotBoundException(agentName, skillName)`；
  5. 仅以 UTF-8 读取并剥离 frontmatter 返回正文，**严禁执行目录内任何脚本**。

---

## 2. 远端 MCP 与状态权威源契约（`com.sableos.core.mcp`）

### 2.1 枚举与不可变值对象

```java
package com.sableos.core.mcp;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public enum McpTransportType {
  STDIO,
  STREAMABLE_HTTP;

  public String configValue() {
    return this == STDIO ? "stdio" : "streamable_http";
  }

  public static McpTransportType parse(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("MCP transport 不能为空");
    }
    String normalized = raw.trim().toLowerCase(Locale.ROOT);
    if ("stdio".equals(normalized)) {
      return STDIO;
    }
    if ("streamable_http".equals(normalized) || "streamable-http".equals(normalized)) {
      return STREAMABLE_HTTP;
    }
    throw new IllegalArgumentException("不支持的 MCP transport: " + raw);
  }
}

/** 精确对齐 031 DependencyStatus，供 031 诊断直接复用，避免状态枚举分裂。 */
public enum McpServerStatus {
  AVAILABLE,
  UNREACHABLE,
  UNCONFIGURED,
  UNCHECKED
}

public enum CredentialStatus {
  NOT_REQUIRED,
  CONFIGURED,
  MISSING
}

public enum McpServerSource {
  YAML_FILE,
  DATABASE
}

public record McpServerDefinition(
    String name,
    McpTransportType transport,
    boolean enabled,
    String command,
    Map<String, String> env,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    int connectTimeoutMs,
    int readTimeoutMs,
    McpServerSource source,
    String createdBy,
    Instant createdAt,
    Instant updatedAt) {

  public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
  public static final int DEFAULT_READ_TIMEOUT_MS = 30_000;
  public static final String DEFAULT_AUTH_HEADER = "Authorization";
  public static final String DEFAULT_AUTH_SCHEME = "Bearer";

  public McpServerDefinition {
    env = (env == null) ? Map.of() : Map.copyOf(env);
    authHeaderName =
        (authHeaderName == null || authHeaderName.isBlank()) ? DEFAULT_AUTH_HEADER : authHeaderName;
    authScheme = (authScheme == null) ? DEFAULT_AUTH_SCHEME : authScheme;
  }
}

/**
 * 分服务运行态只读快照：028 状态 API 与 031 Agent 配置诊断的唯一权威数据结构。
 * 严禁包含任何原始凭据值、完整异常堆栈或未净化 URL query。
 */
public record McpStatusSnapshot(
    String serverName,
    McpTransportType transport,
    boolean enabled,
    McpServerSource source,
    String endpointSummary,
    CredentialStatus credentialStatus,
    String credentialRef,
    McpServerStatus status,
    int loadedToolCount,
    List<String> loadedToolNames,
    String failureSummary,
    Instant lastCheckedAt,
    long configVersion) {

  public McpStatusSnapshot {
    loadedToolNames = (loadedToolNames == null) ? List.of() : List.copyOf(loadedToolNames);
  }
}
```

### 2.2 `CredentialResolver`、`McpServerConfigStore` 与 `McpServerRegistry`

```java
package com.sableos.core.mcp;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 受控凭据解析器：仅接受 env:<VAR> 或 config:<KEY> 引用，严禁把明文凭据存入配置表或响应体。
 * 解析出的活跃凭据集合须同步注册至 018 SensitiveDataSanitizer 以保证全链路零泄露。
 */
public interface CredentialResolver {
  /** 校验引用格式是否符合受控前缀规范（拒绝裸密钥字面量）。 */
  boolean isValidReference(String credentialRef);

  /** 按需解析凭据明文，仅在出站 HTTP 请求自定义器内部瞬时使用。 */
  Optional<String> resolve(String credentialRef);

  /** 供状态快照与 031 诊断查询配置态，不返回任何明文。 */
  CredentialStatus inspectStatus(String credentialRef);

  /** 返回当前可解析的活跃密钥字面量集合，供 SensitiveDataSanitizer 注册脱敏规则。 */
  Collection<String> activeSecretValues();
}

/** 数据库持久化契约（实现落在 sableos-storage/com.sableos.storage.mcp.JpaMcpServerConfigStore）。 */
public interface McpServerConfigStore {
  List<McpServerDefinition> listAll();
  Optional<McpServerDefinition> findByName(String name);
  McpServerDefinition save(McpServerDefinition definition);
  boolean deleteByName(String name);
}

/**
 * 运行时 MCP 服务注册与状态单一权威源（实现落在 sableos-tool/com.sableos.tool.mcp.McpClientService）。
 * 031 AgentDiagnosticsService 必须直接注入本接口消费状态，禁止自建连接或第二套状态表。
 */
public interface McpServerRegistry {

  /** 纯内存只读快照（零网络 IO、零重连），供 028 状态端点与 031 默认只读诊断共用。 */
  List<McpStatusSnapshot> listStatuses();

  /** 按服务名读取纯内存快照（零网络 IO）。 */
  Optional<McpStatusSnapshot> findStatus(String serverName);

  /** 返回全部已生效服务定义（合并 YAML_FILE 与 DATABASE，不含任何明文凭据）。 */
  List<McpServerDefinition> listDefinitions();

  /** 按名称查询单个服务定义。 */
  Optional<McpServerDefinition> findDefinition(String serverName);

  /** 新增或更新数据库托管的 MCP 服务配置；connectNow=false 时状态保持 UNCHECKED（供按需刷新或 031 未检查态）。 */
  McpStatusSnapshot upsertServer(McpServerDefinition definition, boolean connectNow);

  /** 显式重连并刷新单台服务的 tools/list、工具可用性与状态快照（受单服务超时与 ReentrantLock 保护）。 */
  McpStatusSnapshot refreshServer(String serverName);

  /** 逐服务隔离刷新全部已启用服务，单台失败不阻断其余。 */
  List<McpStatusSnapshot> refreshAll();

  /** 显式断开单台服务连接，并将其归属工具在 ToolRegistry 标记为 UNAVAILABLE。 */
  McpStatusSnapshot disconnectServer(String serverName);

  /** 断连、注销归属工具并删除数据库配置（若存在同名 YAML 配置可选择回退或彻底移出）。 */
  void removeServer(String serverName);

  /** 反查指定工具名归属的 MCP 服务名（非 MCP 工具返回 empty）。 */
  Optional<String> ownerServerOfTool(String toolName);
}
```

### 2.3 `ToolRegistry` 动态可用性与 `SkillTools` 契约（`sableos-tool`）

1. **`ToolRegistry` 新增契约方法**（实现 021 `ToolCatalog.isAvailable(String)`）：
   - `List<String> registerMcpTools(String serverName, List<SableTool> serverTools)`：以 `serverName` 维度原子同步工具集合——保护非本服务归属的既有工具不发生静默覆盖；增量注册新工具、更新已存在工具的适配器引用、注销远端已移除的旧工具，并清除该服务工具的不可用标记。
   - `void markServerUnavailable(String serverName)`：将该服务归属工具标记为不可用（`isAvailable(name) == false`），保留 `toolOwners` 归属以便 `ToolAuthorizationService` 返回精确的 `DENY(TOOL_UNAVAILABLE)` 而非 `UNKNOWN_TOOL`。
   - `void unregisterServerTools(String serverName)`：物理移除该服务全部已注册工具（用于 `removeServer`）。
   - `Optional<String> ownerServerOf(String toolName)`：供 `McpClientService.ownerServerOfTool` 复用。
   - `isAvailable(String name)`：`tools.containsKey(name) && !unavailableTools.contains(name)`。
   - `toolsFor(Profile)` / `findAll(Collection<String>)`：**仅返回 `isAvailable(name) == true` 的工具**（不向模型广告已失联服务工具），而 `find(name)` 仍返回注册项以便 021 步骤 5 精准裁决为 `TOOL_UNAVAILABLE` 并审计。

2. **内置工具 `SkillTools`（`com.sableos.tool.builtin.SkillTools`）**：
   - `@Tool(name = "load_skill_body", description = "按名称读取当前 Agent 已绑定 Skill 的完整说明正文（按需披露，不执行脚本）")`
   - `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`
   - 入参：`@ToolParam(required = true, description = "已绑定的 Skill 名称") String skillName`
   - 依赖：`ContextLoader`
   - `ToolSandboxWiringTest.EXEMPTIONS` 精确登记：
     ```java
     "com.sableos.tool.builtin.SkillTools.loadSkillBody(java.lang.String)",
     "仅按当前 Profile 对应的 Agent 受控相对软链接读取 .sableos/skills/<name>/SKILL.md 正文，"
         + "路径边界与软链接归属由 ContextLoader.readBoundSkillBody 强制校验，不接受任意文件路径且不触发脚本；"
         + "若将公共 skills 根加入全局 FILE_READ 白名单反而会破坏按 Agent 隔离"
     ```
