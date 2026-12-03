# Research: Skill 分发与远端 MCP（028）

> 每条决策按「**Decision** / **Rationale** / **Alternatives considered**」组织，解决 Phase 0 的技术未知项、依赖实证（H3）、边界安全、并发锁与跨规格契约衔接。

## D-01 MCP SDK 1.1.4 远端 Streamable HTTP 传输实证（H3 依赖核实）

- **Decision**:
  - 复用 `sableos-tool/pom.xml` 已锁定的 `io.modelcontextprotocol.sdk:mcp:1.1.4`（传递引入 `mcp-core:1.1.4` 与 `mcp-json-jackson3:1.1.4`），**不新增任何第三方 Maven 依赖**。
  - 通过本地 Maven 仓库 `mcp-core-1.1.4.jar` 的 `jar tf` 与 `javap` 核实，远端 Streamable HTTP 客户端传输类已原生存在，精确类与关键签名如下：
    - 传输实现：`io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport`（实现 `io.modelcontextprotocol.spec.McpClientTransport`）
    - 构造入口：`HttpClientStreamableHttpTransport.builder(String baseUri)` → `HttpClientStreamableHttpTransport$Builder`：
      - `.endpoint(String)`（配置远端路径段，默认 `/mcp`；将管理员提供的完整 `url` 拆分为 `baseUri = scheme://host[:port]` 与 `endpoint = path[?query]`）
      - `.customizeClient(Consumer<java.net.http.HttpClient.Builder>)`（必须显式设 `.followRedirects(HttpClient.Redirect.NEVER)` 与 `.connectTimeout(Duration)`）
      - `.connectTimeout(Duration)`
      - `.jsonMapper(McpJsonDefaults.getMapper())`
      - `.openConnectionOnStartup(false)`（避免无状态 Streamable HTTP 服务在初始化握手前因主动 GET SSE 建流失败）
      - `.httpRequestCustomizer(McpSyncHttpClientRequestCustomizer)`（精确方法签名：`void customize(HttpRequest.Builder, String method, URI endpoint, String body, McpTransportContext)`，在每次出站请求时按需解析 `credentialRef` 注入认证头）
      - `.maxResponseSize(int)`（限制单次响应体上限，防超大响应拖垮内存）
    - 同步客户端构建：`McpClient.sync(transport).requestTimeout(readTimeout).initializationTimeout(connectTimeout).build()` → `io.modelcontextprotocol.client.McpSyncClient`（实现 `AutoCloseable`，提供 `initialize()`、`listTools()`、`callTool(...)`、`ping()`、`closeGracefully()`、`close()`）。
- **Rationale**:
  - 原生 JDK `java.net.http.HttpClient` 内核与 `ToolConfiguration.restClient` 一致，能直接施加 `HttpClient.Redirect.NEVER` 与有界超时，避免自动跟随 30x 绕过域名白名单（SSRF 防线）。
  - 通过 `McpSyncHttpClientRequestCustomizer` 在请求发出瞬间注入凭据头，凭据原文无需落入 `McpServerDefinition`、异常消息或传输配置快照。
- **Alternatives considered**:
  - **使用旧版 `HttpClientSseClientTransport`（HTTP+SSE）**：不符合 spec FR-004 要求的 MCP Streamable HTTP 规范，且双端点 SSE 在反向代理/网关场景更容易产生悬空流。
  - **自写 JSON-RPC HTTP 客户端**：重复造轮子、破坏协议协商与会话头（`Mcp-Session-Id`）兼容，且偏离既已锁定的官方 SDK。

## D-02 Skill 暂存、校验、零脚本执行与原子切换流水线（FR-001 / FR-003）

- **Decision**:
  - Skill 导入统一走「**管理员鉴权 → 隔离暂存 → 静态结构与边界校验 → 影响分析 → 原子切换生效目录 → 落库登记**」六步流水线，由 `com.sableos.core.skill.DefaultSkillDistributionService` 编排：
    1. **先鉴权后触盘**：入口首行调用 018 `AccessAuthorizer.requireAdmin(actor)`（未认证抛 `UnauthenticatedException`→401，非管理员抛 `ForbiddenException`→403），未通过绝不创建暂存目录或解析压缩包。
    2. **隔离暂存目录**：在 `<workspaceRoot>/.staging/skills/<uuid>/` 内流式展开 zip 或写入文件映射，**绝不直接写入 `.sableos/skills/<name>`**。
    3. **边读边验（防 Zip Slip / Zip Bomb / 软链逃逸）**：
       - 拒绝空名、非 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`、`.` / `..`；
       - 拒绝任何绝对路径（前导 `/`、`\` 或 Windows 盘符 `C:`，复用 `AgentStore` 同款 `looksAbsolute` 逻辑）、含 `..` 段、含 `\0` 空字符的路径；
       - 拒绝任何符号链接条目（zip 条目检测外部属性 POSIX `0120000`；文件系统拷贝检测 `Files.isSymbolicLink` 并逐级核验 `toRealPath().startsWith(stagingDir)`）；
       - 实际解压字节流计数强制单文件上限（默认 `1 MiB`）、整包总字节上限（默认 `5 MiB`）、最大文件数上限（默认 `100`），不信任 `ZipEntry.getSize()` 声明值；
       - 要求根目录存在 `SKILL.md`（若 zip 统一包在唯一顶层目录 `<name>/` 下则剥离该单层前缀后再验），以 SnakeYAML `SafeConstructor` 解析 frontmatter，强制非空 `name` 与 `description`；若请求显式传了目标 `name`，须与 frontmatter `name` 一致；
       - 校验 `(name, version)` 不可重复（`SkillPackageStore.existsByNameAndVersion` → 拒绝 `DUPLICATE_VERSION` / HTTP 409）。
    4. **零脚本执行保证**：全链路仅使用 `java.nio.file`、`java.util.zip.ZipInputStream` 与 UTF-8 文本解析 `SKILL.md`；`scripts/` 下的文件只做静态路径清单登记（`scriptPaths`）与 SHA-256 摘要计算，绝不调用 `ProcessBuilder` / `Runtime.exec` / `ShellTools` / 脚本引擎，也不主动赋予可执行位。
    5. **按 Skill 名分段 `ReentrantLock` + 原子切换与回滚**：
       - 获取 `skillLocks.computeIfAbsent(name, k -> new ReentrantLock())`（JDK 21 虚拟线程友好，严禁 `synchronized` 包裹文件/DB IO）；
       - 升级既有 Skill 时：先把生效目录 `.sableos/skills/<name>` 移至 `.staging/skills/<uuid>-backup`，再将已校验的暂存目录移至 `.sableos/skills/<name>`（同文件系统 `ATOMIC_MOVE`，Windows 跨卷或锁冲突降级同目录原子替换并保留失败回滚），再事务更新 `skill_packages`（旧 `ACTIVE` → `SUPERSEDED`，新记录 → `ACTIVE`）；任一步异常立即把 `-backup` 迁回 `.sableos/skills/<name>`；
       - `finally` 清理临时暂存与备份目录，确保失败时工作区中除暂存清理外**零文件变更**，已生效 v1 与全部 Agent 软链完整可用。
- **Rationale**:
  - 满足 TC-028-01（导入与注册阶段计数脚本执行次数恒为 0）与 TC-028-02（坏包、越界包、重复版本或未授权请求失败时，v1 与原软链及暂存区外所有文件完全不变）。
- **Alternatives considered**:
  - **直接在 `.sableos/skills/<name>` 上覆盖解压**：中途失败会留下半残目录或破坏正在运行的 v1，违反 FR-001。
  - **在导入阶段做脚本试运行/语法检查**：直接违背 FR-003「导入或注册动作不触发 Skill 脚本」的安全红线。

## D-03 Skill 绑定唯一事实源、影响分析与有引用删除拦截（FR-002）

- **Decision**:
  - 严格坚守 `AGENTS.md §6` 约定：`.sableos/agents/<agentName>/skills/<skillName>` 下的**受控相对软链接**是唯一绑定事实源，绝不向 `AGENT.md` frontmatter 写 `skills:` 列表，也不在数据库建第二份绑定表。
  - 新增 `com.sableos.core.skill.SkillBindingScanner`（`sableos-core`）：
    - 扫描 `<agentsDir>/*/skills/*`，用 `Files.isSymbolicLink(entry)` + `Files.readSymbolicLink(entry)` 解析链接目标；
    - 区分三类结果：① 有效相对软链指向 `<skillsRoot>/<skillName>`（记入 `boundAgents`）；② 断链但原始相对链接目标指向 `<skillsRoot>/<skillName>`（记入 `brokenLinkAgents`，供 031 诊断和升级提示定位）；③ 越界或非软链普通文件（记为非法绑定告警，不视为有效绑定）。
  - **升级影响报告**：`importZip` / `importFiles` 对已有 Skill 升级时，在返回 `SkillImportResult` 中附带 `SkillBindingImpact(skillName, previousVersion, boundAgents, hasBrokenLinks, brokenLinkAgents)`，使管理员在导入响应与 `GET /api/v1/skills/{name}/bindings` 均能直观看到受影响 Agent。
  - **有引用删除拦截**：`deleteSkill(actor, name)` 在持有该 Skill 的 `ReentrantLock` 内重扫 `SkillBindingScanner`；只要 `boundAgents` 非空，立即抛 `SkillInUseException(name, boundAgents)`（Web 映射 HTTP `409 Conflict`，响应体附带 `boundAgents` 列表），既不删磁盘目录、也不改数据库 `ACTIVE` 状态。仅当零引用时才移除 `.sableos/skills/<name>` 并将当前 `ACTIVE` 记录置为 `REMOVED`。
- **Rationale**:
  - 避免「DB 绑定表」与「文件系统软链接」双真相源漂移；在锁内做删除前重扫可防并发新建软链导致的悬空断链。
- **Alternatives considered**:
  - **数据库维护 `agent_skill_bindings` 表**：违背 `AGENTS.md §6`「软连接集合是唯一绑定真相源」，与手工/CLI 建链的既有运维方式割裂。
  - **级联删除 Agent 的软链接**：违背 FR-002「有引用的版本移除沿用既有约束」及 TC-028-02 判据（移除有引用版本须拒绝并保持 v1 与原软链有效）。

## D-04 渐进式披露与「仅已绑定可见/可显式调用」（FR-003 / TC-028-01）

- **Decision**:
  - 保留 `ContextLoader.systemPrompt(Profile)` 的渐进式披露语义：仅遍历当前 Agent 的 `skills/` 软链接，将 `name`、`description` 与路径注入 `## Skills` 段落，**绝不预载 `SKILL.md` 正文或脚本内容**（100% 保持既有 `ProgressiveDisclosureTest` 全绿）。
  - 在 `ContextLoader` 上新增受控按需读取方法：
    - `public BoundSkillContent readBoundSkillBody(String agentName, String skillName)`：校验 `AgentStore.isValidName(skillName)` → 定位 `<agentsDir>/<agentName>/skills/<skillName>` → 强制要求 `Files.isSymbolicLink(entry)` 且 `toRealPath().startsWith(skillsRoot.toRealPath())` 且目录下存在 `SKILL.md` → 仅读取并剥离 frontmatter 后返回正文文本；若当前 Agent 未绑定该 Skill，抛 `SkillNotBoundException`。
  - 在 `sableos-tool`（保持单工具模块，宪章 V）新增内置工具 `com.sableos.tool.builtin.SkillTools`：
    - `@Tool(name = "load_skill_body", description = "按名称读取当前 Agent 已绑定 Skill 的完整说明正文（按需披露，不执行脚本）")`
    - `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`（对接 021 只读并行分批）
    - 执行时从 `ProfileContext.current()` 获取当前 `agentName`（缺失则 fail-closed），委托 `ContextLoader.readBoundSkillBody(agentName, skillName)`；
    - 与 021 `DiscoveryTools` 一致，在 `ToolSandboxWiringTest.EXEMPTIONS` 中登记精确签名与安全理由（理由：只读当前 Agent 已建立受控相对软链接的 `SKILL.md`，不接受任意路径、不执行脚本；若把公共 `skillsRoot` 加入全局 `FILE_READ` 白名单，反而会令未绑定 Agent B 借 `read_file` 越权读到 Agent A 的 Skill）。
  - 同时 `load_skill_body` 作为注册在 `ToolRegistry` 的标准 `SableTool`，依然经过 021 `ToolAuthorizationService` 与 `ToolExecutor` 的授权检查与 `tool_invocations` 审计。
- **Rationale**:
  - 严格同时满足 TC-028-01 的全部断言：Agent A 在 system prompt 仅见元数据、显式调用 `load_skill_body` 时按需获得正文；Agent B 未绑定该 Skill，既在 system prompt 不可见，显式调用时也被 `SkillNotBoundException` 拒绝并留审计；全程计数脚本零执行。
- **Alternatives considered**:
  - **依赖通用 `read_file` 读取 `SKILL.md`**：`WhitelistSandbox` 是全局白名单而非按 Agent 隔离，一旦放行 `.sableos/skills/`，未绑定的 Agent B 也能用 `read_file` 读到 Skill 正文，违背 TC-028-01 隔离判据。

## D-05 远端 MCP 域名范围、凭据引用与零泄露防线（FR-004 / FR-005 / SC-002）

- **Decision**:
  - **连接范围校验（双道门）**：远端 `STREAMABLE_HTTP` 的 `url` 必须为合法 `http` 或 `https`、含非空 `host`、**严禁包含 `userInfo`**（如 `https://token@host`），且在「管理员保存配置时」与「实际发起连接/刷新前」两次通过 `Sandbox.enforce(new SandboxAction(SandboxActionType.HTTP_REQUEST, url))`（复用既有 `WhitelistSandbox` 域名白名单作为部署者授权连接范围，并关闭 HTTP 自动重定向 `Redirect.NEVER`）。
  - **受控凭据引用（`CredentialResolver`）**：
    - `McpServerDefinition.credentialRef` 仅接受带受控前缀的引用键：`env:<ENV_VAR_NAME>`（环境变量）或 `config:<KEY>`（`sableos.mcp.credentials.<key>` 配置属性）；**拒绝保存未带前缀的原始密钥字面量**（校验失败返回 400）。
    - `CredentialResolver` 在 `sableos-core` 定义接口，默认实现 `EnvAndPropertyCredentialResolver` 负责按需解析，并暴露 `activeSecretValues()` 注册进 018 `SensitiveDataSanitizer`。
    - 当 `credentialRef` 非空但解析缺失时：连接阶段不发外部请求，直接将该服务标记为 `McpServerStatus.UNCONFIGURED`（`credentialStatus = MISSING`、`failureSummary = "凭据引用未配置: " + credentialRef`），避免凭空发送无认证请求或打印空值。
  - **零泄露四处守口**：
    1. 数据库与配置响应：只存、只返回 `credentialRef` 与 `credentialStatus`（`NOT_REQUIRED` / `CONFIGURED` / `MISSING`），永不落库或回显明文凭据；
    2. 失败摘要与日志：所有 MCP 异常经 `McpFailureSummarizer` 归类（连接超时 / DNS 或连接被拒 / TLS 证书校验失败 / 认证失败 HTTP 401/403 / 协议错误 / 沙箱域名拒绝）后再过 `SensitiveDataSanitizer.sanitize(...)` 与 `replaceAll("[\r\n]", "_")` 净化并截断至 ≤ 240 字符；
    3. 模型输入与运行事件：`McpToolAdapter.execute(...)` 捕获传输异常与工具错误内容时，一律过 `SensitiveDataSanitizer.sanitize(...)` 再生成 `ToolResult.failure(...)`，确保假凭据绝不进入模型上下文、状态 API、SSE `TOOL_FINISHED` 或日志；
    4. 端点展示脱敏：`McpStatusSnapshot.endpointSummary` 剥离 URL query 与 userinfo，仅保留 `scheme://host[:port]/path`。
- **Rationale**:
  - 保证 TC-028-03 与 SC-002「凭据泄露次数为零」和 031 TC-031-03 的跨功能安全要求。
- **Alternatives considered**:
  - **在 `mcp_server_configs` 表中以加密列存明文 token**：引入额外的密钥管理/KMS 复杂度，且超出单二进制轻量部署定位；受控引用（`env:` / `config:`）与现行 Provider API Key 管理风格完全一致。

## D-06 YAML 历史配置与数据库动态管理的共存与合并口径（FR-004 / 向后兼容）

- **Decision**:
  - 完整保留 `.sableos/mcp_servers.yaml`、`McpConfigLoader`、`McpServerConfig`（4 参构造兼容）与 `McpClientService` 既有双构造器，确保既有 `McpClientServiceTest` 及存量 stdio 部署**零改动可运行**。
  - 扩展 `McpConfigLoader` 支持可选的 `streamable_http` 字段（`url`、`credential_ref`、`auth_header`、`auth_scheme`、`connect_timeout_ms`、`read_timeout_ms`、`enabled`）；原有 4 字段 stdio YAML 保持 100% 合法。
  - 引入 Flyway `V16` 表 `mcp_server_configs` 承载管理员通过 REST API 增删改的 MCP 服务配置（`McpServerConfigStore`）。
  - 启动合并规则：先加载 `mcp_servers.yaml`（`source = YAML_FILE`），再加载 `mcp_server_configs`（`source = DATABASE`）；若同名服务两处同时存在，以 `DATABASE` 覆盖 `YAML_FILE` 并记 INFO 日志注明生效来源。管理员 `PUT/DELETE` 仅改写 `DATABASE` 记录；删除覆盖层后，若 `YAML_FILE` 中仍有同名条目，可按需刷新恢复 YAML 定义，否则彻底移除。
- **Rationale**:
  - 既满足部署者通过文件声明基线 stdio/远端服务（GitOps 友好），又支持管理 API 在线新增、更新、断连和刷新远端 MCP 服务而无需重启进程。
- **Alternatives considered**:
  - **废弃 `mcp_servers.yaml` 全部迁入 DB**：破坏既有部署与 `McpClientServiceTest` / H2 回归要求。
  - **API 直接改写 `mcp_servers.yaml` 文件**：丧失结构化校验、并发事务一致性与来源溯源能力，且易破坏用户手写 YAML 注释。

## D-07 分服务故障隔离、状态单一权威源与 031 诊断复用（FR-005 / 031 FR-003）

- **Decision**:
  - 在 `sableos-core` 定义 `com.sableos.core.mcp.McpServerRegistry` 作为**全运行时唯一的 MCP 连接状态与元数据权威源**，由 `sableos-tool` 的 `McpClientService` 实现。
  - 状态枚举 `McpServerStatus` 精确对齐 031 `DependencyStatus`：`AVAILABLE`、`UNREACHABLE`、`UNCONFIGURED`、`UNCHECKED`（不新增重复枚举体系）：
    - 新配置但未连接/禁用时 → `UNCHECKED`（`lastCheckedAt = null`，`loadedToolCount = 0`）；
    - `credentialRef` 缺失或 URL 缺必填字段 → `UNCONFIGURED`；
    - `initialize()` + `listTools()` 均成功 → `AVAILABLE`（记录 `loadedToolCount`、`loadedToolNames`、`lastCheckedAt`、`failureSummary = null`）；
    - 超时、连接失败、TLS 异常、认证失败、沙箱域名拦截 → `UNREACHABLE`（记录净化后的 `failureSummary` 与 `lastCheckedAt`，`loadedToolCount = 0`）。
  - **故障隔离与并发**：
    - `connectAll` / `refreshAll` 逐服务独立执行、逐服务捕获 `RuntimeException`，单个服务失联或超时绝不阻断其余服务连接与 Spring 启动；
    - 启动期可按服务独立超时（默认连接 `10s`、读取 `30s`，单测可配为毫秒级如 `500ms`），避免单台坏服务卡死启动；
    - 每个服务持有独立的 `ReentrantLock` 保护连接/刷新/断连生命周期；状态快照存入 `ConcurrentHashMap<String, McpStatusSnapshot>`；`listStatuses()` 与 `findStatus(name)` 为纯内存只读快照，**零网络请求、零重建连接**——031 诊断直接注入 `McpServerRegistry` 调用 `listStatuses()` 即可，彻底消除状态重复建设。
- **Rationale**:
  - 直接满足 028 FR-005、TC-028-03 与 031 FR-003/FR-005/TC-031-02（031 读到的状态、注册工具数、观测时间与 028 权威源字节一致且零重建连接）。
- **Alternatives considered**:
  - **在 031 中另起 `McpClient` 探测连接**：直接违背 031 FR-003「诊断不另建工具注册或连接状态来源」且会触发未授权副作用。

## D-08 远端工具动态下线/列表变化与 021 授权/审计联动（FR-006 / TC-028-04）

- **Decision**:
  - 扩展 `ToolRegistry`（`sableos-tool`，实现 021 `ToolCatalog`）增加 MCP 归属与可用性状态追踪（全部基于 `ConcurrentHashMap` / `ReentrantLock`，绝不持 `synchronized`）：
    - `registerMcpTools(String serverName, List<SableTool> serverTools)`：
      - 与非本 server 归属的工具（内置工具或其他 server 的工具）重名时拒绝冲突条目并记 WARN/归入失败摘要，不覆盖既有内置工具；
      - 对比本 server 上次已注册的工具集合：新增工具写入 `tools` 与 `toolOwners`，刷新既有工具的 `McpToolAdapter` 引用，并从 `unavailableTools` 移除；对远端 `tools/list` 已删除的旧工具执行 `unregister`（从 `tools` 和 `toolOwners` 移除）。
    - `markServerUnavailable(String serverName)`（用于 `disconnectServer` 或 `refreshServer` 失联时）：
      - 将该 server 归属的全部工具名加入 `unavailableTools`（同时保持 `toolOwners` 归属记录），关闭旧 `McpSyncClient`；
      - `ToolCatalog.isAvailable(name)` 返回 `false`；`toolsFor(Profile)` 与 021 `discoverableTools(...)` 自动过滤掉不可用工具；
      - 若某会话在断连前已通过 021 `discover_tools` 发现该远端工具并尝试再次调用，021 `ToolAuthorizationService.authorizeExecution(...)` 在步骤 5 命中 `!catalog.isAvailable(toolName)`，返回 `DENY(TOOL_UNAVAILABLE, "[DENIED:TOOL_UNAVAILABLE] ...")`；
      - 021 `ToolExecutor` 在执行任何 `McpToolAdapter.execute(...)` 前即拦下，**真实远端调用次数 = 0**，并将 `execution_mode = DENIED`、`success = false`、`session_id`、`run_id`、`tool_call_id`、`tool_name`、`error_message` 写入 `tool_invocations` 审计表！
    - 撤权场景（TC-028-04 第一轮）：在会话已发现远端工具后，通过 021 `ToolGrant.revoke(toolName)`（或 Profile 移除该工具声明）撤权；下次调用命中步骤 4 `TOOL_REVOKED`（或步骤 2 `PROFILE_NOT_DECLARED`），同样在 `McpToolAdapter.execute(...)` 之前被拦截并落 `tool_invocations`（`DENIED`），远端计数为 0。
    - 列表变更与在途调用审计（Edge Case 3）：刷新期间已在途的调用在启动前已通过 `ToolExecutor` 绑定原 `tool_name` / `run_id` / `tool_call_id`，完成后照常按原工具名落 `tool_invocations`；刷新后新发现的工具不会自动放宽 `Profile.tools` 或 `ToolGrant.directTools`，仍须满足既有授权交集才可调用。
  - `McpToolAdapter.executionAttributes()`：沿用 021 默认 `ToolExecutionAttributes.DEFAULT_UNKNOWN`（保守串行，不将不可控的远端 MCP 工具标为只读并行）。
- **Rationale**:
  - 复用 021 已固化的五步授权裁决链与 `ToolInvocationAuditor` 10 参契约，无需在 `ReActLoop` 或 `McpToolAdapter` 中重复实现第二套授权或审计逻辑，且严格保证「发现与连接配置均不扩大运行权限」。
- **Alternatives considered**:
  - **失联时直接从 `tools` map 物理删除而不区分 `TOOL_UNAVAILABLE`**：会让调用方看到 `UNKNOWN_TOOL` 而非 `TOOL_UNAVAILABLE`，掩盖了「服务当前失联」的可诊断原因，不利于 TC-028-04 区分「未注册」与「已配置但当前失联」。
