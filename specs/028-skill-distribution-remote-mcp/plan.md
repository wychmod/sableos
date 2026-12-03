# Implementation Plan: Skill 分发与远端 MCP

**Branch**: `028-skill-distribution-remote-mcp` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/028-skill-distribution-remote-mcp/spec.md`

## Summary

本特性在严格保持既有受控相对软链接 Skill 绑定与本地 `stdio` MCP 工作流向后兼容的前提下，补齐两条企业级受控扩展能力：

1. **受控 Skill 包分发与绑定影响治理（P1）**：管理员经 018 可信身份鉴权后上传/提交可验证 Skill 包，经隔离暂存目录静态校验（越界路径、软链逃逸、Zip Bomb 超体积、缺 `SKILL.md`、重名重复版本，**全程零脚本执行**）后原子切换至 `.sableos/skills/<name>` 并登记版本与来源至 `skill_packages`；任何失败均完整保留原生效版本与磁盘现状。沿用 `.sableos/agents/*/skills/` 相对软链接作为唯一绑定真相源，实时计算升级影响并拒绝删除仍有引用的 Skill；通过 `ContextLoader.readBoundSkillBody` 与单工具模块内的 `load_skill_body` 实现「元数据可见、正文按需读取、仅已绑定 Agent 可显式调用」。
2. **远端 Streamable HTTP MCP 接入、分服务故障隔离与状态单一权威源（P2）**：基于已锁定 `io.modelcontextprotocol.sdk:mcp-core:1.1.4` 原生 `HttpClientStreamableHttpTransport` 扩展 `McpClientService`，在保持 `mcp_servers.yaml` 与 `stdio` 完全兼容的同时支持 `streamable_http` 远端服务配置（落库 `mcp_server_configs`）。远端 URL 经 `WhitelistSandbox.enforce(HTTP_REQUEST)` 与 `HttpClient.Redirect.NEVER` 双重约束，凭据仅以受控 `credentialRef`（`env:`/`config:`）按需注入请求头且全部接入 018 `SensitiveDataSanitizer` 实现零泄露。`McpClientService` 实现 `sableos-core` 的 `McpServerRegistry` 作为全运行时唯一的 MCP 分服务状态权威源（`AVAILABLE` / `UNREACHABLE` / `UNCONFIGURED` / `UNCHECKED`），供本特性状态 API 与 031 配置诊断直接消费；动态断连、刷新和撤权通过 `ToolRegistry.isAvailable` 无缝衔接 021 执行期五步授权与 `tool_invocations` 审计。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；源码语法遵守 PMD 6.55 `targetJdk=17` 边界（允许 Java 17 `record`、`enum`、文本块，避免 Java 18–21 record patterns / pattern switch）。

**Primary Dependencies**:
- Spring Boot `3.5.16`（EOL 线锁定，不升级 Boot 4）
- Spring AI `1.1.8`（只用 `@Tool` schema 生成，保持 `internalToolExecutionEnabled(false)`）
- MCP Java SDK `io.modelcontextprotocol.sdk:mcp:1.1.4`（`sableos-tool/pom.xml` 已锁定，传递引入 `mcp-core:1.1.4`，已通过 `javap` 实证内置 `HttpClientStreamableHttpTransport` 与 `McpSyncHttpClientRequestCustomizer`）
- SnakeYAML（`sableos-core` 与 `sableos-tool` 已有，用 `SafeConstructor` 解析 `SKILL.md` frontmatter 与 `mcp_servers.yaml`）
- Spring Data JPA + Flyway（SQLite JDBC `3.53.4.0` + PostgreSQL `42.7.12`）
- **零新增第三方 Maven 依赖**

**Storage**:
- Flyway 双轨迁移 **`V16__skill_packages_and_mcp_servers.sql`**（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V16__skill_packages_and_mcp_servers.sql`），新增 `skill_packages` 与 `mcp_server_configs` 两张表；`ddl-auto=none`。
- 磁盘文件：公共 Skill 仍落 `<workspaceRoot>/skills/<name>/`，导入暂存隔离在 `<workspaceRoot>/.staging/skills/<uuid>/`；Agent 绑定仍以 `<workspaceRoot>/agents/<agent>/skills/<name>` 相对软链接为唯一真相源（不建数据库绑定表）。
- 既有 `tool_invocations`（V2 + V8 `run_id` / `tool_call_id` / `execution_mode`）继续承载所有工具调用与拒绝审计。

**Testing**:
- JUnit 5 + AssertJ + Mockito + `@TempDir`（真实文件系统与相对软链接校验）+ `MockMvcBuilders.standaloneSetup`（Web 鉴权与 5 字段信封）+ JDK 内置 `com.sun.net.httpserver.HttpServer`（本地可控 Streamable HTTP 模拟服务，零外部网络依赖）。
- 架构与安全守卫：`ArchitectureTest`、`ToolSandboxWiringTest`、`ProgressiveDisclosureTest`、`McpClientServiceTest`。

**Target Platform**: Linux / Windows / macOS 单机（原子替换考虑 Windows 文件系统 `ATOMIC_MOVE` 降级回滚；路径解析按 `AgentStore.looksAbsolute` 兼顾 POSIX `/` 与 Windows 盘符 `C:`）。

**Project Type**: 既有 9 模块 Maven 单体应用（不新增模块）。

**Performance Goals**:
- Skill 导入校验单包控制在百毫秒级（默认上限 5 MiB / 100 文件）；
- `GET /api/v1/mcp/servers/status` 与 `McpServerRegistry.listStatuses()` 为纯内存无锁快照读（< 1 ms，零网络 IO）；
- 单台 MCP 服务连接/刷新受独立超时（默认连接 10s、读取 30s）与单服务 `ReentrantLock` 隔离，单台失联不影响其余服务与运行时启动。

**Constraints**:
- `ArchitectureTest`：`com.sableos.core..` 零依赖 `tool`/`storage`/`web`/`boot`；模块切片无环；禁用 `java.util.logging`。
- 宪章 V：`sableos-tool` 保持唯一工具模块，不拆出 `sableos-skill` 或 `sableos-mcp` 模块；`ContextLoader` 与 Skill 绑定事实源归 `sableos-core`。
- JDK 21 虚拟线程：跨文件/DB/HTTP/MCP 阻塞 IO 一律使用按名分段 `ReentrantLock`，严禁 `synchronized`。
- 凭据零泄露：所有已解析 MCP 凭据注册进 018 `SensitiveDataSanitizer`，不得出现在日志、API 响应、状态摘要、SSE 事件或模型输入中；日志字符串净化保持 `String.replaceAll("[\r\n]", "_")` 形态（findsecbugs 合规）。
- 范围边界：仅覆盖 SableOS 作为 MCP 客户端的扩展；对外暴露 MCP Server 明确不在本规格范围。

**Scale/Scope**: 1 套 Flyway 双轨迁移（V16，2 表）；`sableos-core` 新增 `skill` / `mcp` 契约与编排；`sableos-tool` 扩展 `McpClientService` / `McpConfigLoader` / `ToolRegistry` / `McpToolAdapter` 并新增 `SkillTools`；`sableos-storage` 2 组 JPA 实体与仓储；`sableos-web` 2 个管理员控制器（12 个端点）；`sableos-boot` 装配更新。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | Phase 0 前判定 | Phase 1 后复核 | 依据 |
| --- | --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | ✅ PASS | 严格锁定 JDK 21 + Boot 3.5.16，PMD 遵守 `targetJdk=17` 语法；不新增 Maven 模块；虚拟线程阻塞路径全用 `ReentrantLock` |
| II. 自实现 ReAct 循环 | ✅ PASS | ✅ PASS | 不触碰 `ReActLoop` 引擎；远端 MCP 工具与 `load_skill_body` 全部经既有 `ToolExecutor` + 021 授权链调度 |
| III. Spring AI 只用一半 | ✅ PASS | ✅ PASS | `SkillTools` 仅用 `@Tool` 生成 Schema，`internalToolExecutionEnabled(false)` 绝不变更；MCP 工具直接走 `McpToolAdapter` |
| IV. Provider 显式映射 | ✅ PASS | ✅ PASS | 不涉及 Provider 发现机制；零 classpath scanning |
| V. Tool 三档接入且只有一个模块 | ✅ PASS | ✅ PASS | `McpClientService` 远端扩展与 `SkillTools` 全部留在唯一 `sableos-tool` 模块；Skill 契约、相对软链扫描与 `ContextLoader` 留在 `sableos-core`；不拆新模块 |
| VI. 审计 day one 落库 | ✅ PASS | ✅ PASS | 远端 MCP 调用、撤权拒绝、断连不可用拒绝及 `load_skill_body` 均经 `ToolExecutor` 写入 `tool_invocations`（含 `session_id`、`run_id`、`tool_call_id`、`execution_mode`、`trace_id`） |
| VII. Sandbox 接口先行 | ✅ PASS | ⚠️ 已说明（见下表） | 远端 MCP URL 在配置保存与连接前双重过 `WhitelistSandbox.enforce(HTTP_REQUEST)` 且 `Redirect.NEVER`；`SkillTools.load_skill_body` 在 `ToolSandboxWiringTest` 走按 Agent 绑定隔离的显式豁免；禁用 `SecurityManager` |
| VIII. 范围收敛 | ✅ PASS | ✅ PASS | 仅扩展 MCP 客户端能力，明确**不实现**对外 MCP Server 暴露；不引入外部中心市场/多租户治理，仅保留管理员可验证包导入与既有相对软链绑定 |
| IX. 每个 US 可演示 | ✅ PASS | ✅ PASS | US1（TC-028-01 / TC-028-02）与 US2（TC-028-03 / TC-028-04）均具备端到端离线自动化验收用例与可复现命令 |

**Verdict**: PASS（Phase 0 与 Phase 1 均通过；原则 VII 的两处边界说明已完整记录于 Complexity Tracking，未放宽任何既有工具沙箱红线）。

## Project Structure

### Documentation (this feature)

```text
specs/028-skill-distribution-remote-mcp/
├── spec.md                              # 既有规格（只读，不修改）
├── plan.md                              # 本文件：实施计划与架构总览
├── research.md                          # Phase 0 决策（D-01..D-08，含 MCP SDK 1.1.4 javap 实证）
├── data-model.md                        # Flyway V16 SQLite/PostgreSQL DDL、状态机与校验规则
├── quickstart.md                        # TC-028-01..04 端到端验证步骤与 Maven 命令
└── contracts/
    ├── skill-and-mcp-core.md            # sableos-core 接口与值对象（含 031 复用的 McpServerRegistry）
    └── skill-mcp-admin-api.md           # /api/v1/skills/* 与 /api/v1/mcp/servers/* REST 契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── context/
│   └── ContextLoader.java                               # 修改：新增 readBoundSkillBody(agentName, skillName)，保持 systemPrompt 元数据披露不变
├── skill/                                               # 新增包（零依赖其他业务模块）
│   ├── SkillPackageStatus.java                          # 枚举：ACTIVE / SUPERSEDED / REMOVED / REJECTED
│   ├── SkillSourceType.java                             # 枚举：ZIP_ARCHIVE / DIRECTORY_SNAPSHOT / LOCAL_PATH
│   ├── SkillValidationIssue.java                        # 校验问题项 record
│   ├── SkillValidationReport.java                       # 校验报告 record（含静态 scriptPaths，零执行）
│   ├── SkillBindingImpact.java                          # 绑定影响分析 record（boundAgents / brokenLinkAgents）
│   ├── SkillPackage.java                                # Skill 包登记实体 record
│   ├── SkillImportResult.java                           # 导入结果 record
│   ├── SkillPackageDetail.java                          # 详情视图 record（生效包 + 历史 + 影响）
│   ├── BoundSkillContent.java                           # 按需读取的已绑定 Skill 正文 record
│   ├── SkillPackageStore.java                           # 持久化端口接口（实现在 storage）
│   ├── SkillDistributionService.java                    # 分发编排核心接口
│   ├── SkillStagingValidator.java                       # 隔离暂存、Zip Slip/Bomb/软链逃逸/SKILL.md 校验（零脚本执行）
│   ├── SkillBindingScanner.java                         # 实时扫描 .sableos/agents/*/skills/ 受控相对软链接
│   ├── DefaultSkillDistributionService.java             # 核心实现（018 管理员鉴权 + 分段 ReentrantLock + 原子切换与回滚）
│   ├── SkillValidationException.java                    # 400 校验异常
│   ├── SkillDuplicateVersionException.java              # 409 重复版本异常
│   ├── SkillInUseException.java                         # 409 有引用拒绝删除异常
│   └── SkillNotBoundException.java                      # 运行期未绑定拒绝异常
└── mcp/                                                 # 新增包（跨模块与 031 诊断共享契约）
    ├── McpTransportType.java                            # 枚举：STDIO / STREAMABLE_HTTP
    ├── McpServerStatus.java                             # 枚举：AVAILABLE / UNREACHABLE / UNCONFIGURED / UNCHECKED
    ├── CredentialStatus.java                            # 枚举：NOT_REQUIRED / CONFIGURED / MISSING
    ├── McpServerSource.java                             # 枚举：YAML_FILE / DATABASE
    ├── McpServerDefinition.java                         # MCP 服务配置不可变 record（只存 credentialRef，零明文）
    ├── McpStatusSnapshot.java                           # 分服务运行态只读快照（028 & 031 单一权威数据模型）
    ├── CredentialResolver.java                          # 受控凭据引用解析接口
    ├── EnvAndPropertyCredentialResolver.java            # 默认实现（env: / config: 前缀，提供 activeSecretValues）
    ├── McpServerConfigStore.java                        # MCP 配置持久化接口（实现在 storage）
    └── McpServerRegistry.java                           # 运行时 MCP 状态与生命周期唯一权威接口（供 028 API 与 031 诊断）

sableos-tool/src/main/java/com/sableos/tool/
├── ToolRegistry.java                                    # 修改：实现 021 isAvailable()，新增 registerMcpTools / markServerUnavailable / unregisterServerTools / ownerServerOf
├── builtin/
│   └── SkillTools.java                                  # 新增：@Tool("load_skill_body")，仅读当前 Agent 已绑定 Skill 正文（READ_ONLY）
└── mcp/
    ├── McpServerConfig.java                             # 修改：保留 4 参兼容构造，扩展 Streamable HTTP 可选字段
    ├── McpConfigLoader.java                             # 修改：兼容既有 4 字段 stdio YAML，支持 streamable_http 扩展字段
    ├── McpClientService.java                            # 修改：实现 McpServerRegistry；保留既有双构造与 connectAll；新增 HttpClientStreamableHttpTransport + Sandbox + CredentialResolver + 分服务状态与 ReentrantLock
    ├── McpFailureSummarizer.java                        # 新增：归类超时/TLS/401/403/沙箱/传输错误并经 SensitiveDataSanitizer 净化截断
    └── McpToolAdapter.java                              # 修改：接入 SensitiveDataSanitizer 净化异常与错误输出；显式保持 DEFAULT_UNKNOWN 串行属性

sableos-storage/src/main/resources/db/migration/
├── sqlite/V16__skill_packages_and_mcp_servers.sql       # 新增：SQLite DDL
└── postgresql/V16__skill_packages_and_mcp_servers.sql   # 新增：PostgreSQL DDL

sableos-storage/src/main/java/com/sableos/storage/
├── skill/
│   ├── SkillPackageEntity.java                          # 新增：skill_packages JPA 实体
│   ├── SkillPackageRepository.java                      # 新增：Spring Data JPA 仓储
│   └── JpaSkillPackageStore.java                        # 新增：实现 SkillPackageStore
└── mcp/
    ├── McpServerConfigEntity.java                       # 新增：mcp_server_configs JPA 实体
    ├── McpServerConfigRepository.java                   # 新增：Spring Data JPA 仓储
    └── JpaMcpServerConfigStore.java                     # 新增：实现 McpServerConfigStore

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java                          # 修改：补充 SkillValidationException(400) / SkillDuplicateVersionException(409) / SkillInUseException(409) / SandboxViolationException(403)
└── api/
    ├── SkillAdminApiController.java                     # 新增：/api/v1/skills/*（018 管理员鉴权 + 5 字段信封）
    ├── McpServerAdminApiController.java                 # 新增：/api/v1/mcp/servers/*（018 管理员鉴权 + 5 字段信封 + 零凭据泄露）
    └── dto/
        ├── SkillImportJsonRequest.java                  # 新增
        ├── SkillImportResponse.java                     # 新增
        ├── SkillDetailResponse.java                     # 新增
        ├── SkillBindingImpactResponse.java              # 新增
        ├── McpServerUpsertRequest.java                  # 新增
        ├── McpServerView.java                           # 新增
        └── McpServerStatusView.java                     # 新增

sableos-boot/src/main/java/com/sableos/boot/
└── tool/
    └── ToolConfiguration.java                           # 修改：装配 CredentialResolver、SkillDistributionService、McpClientService（注入 Sandbox/Store/Sanitizer）、注册 SkillTools、把 MCP 活跃密钥接入 SensitiveDataSanitizer

# 主要测试文件分布
sableos-core/src/test/java/com/sableos/core/
├── skill/
│   ├── SkillStagingValidatorTest.java                   # 越界路径、软链逃逸、超体积、缺 SKILL.md、零脚本执行
│   ├── DefaultSkillDistributionServiceTest.java         # TC-028-01 & TC-028-02 核心编排、回滚与有引用删除拒绝
│   └── SkillBindingScannerTest.java                     # 相对软链扫描与断链识别
└── context/
    └── ProgressiveDisclosureTest.java                   # 回归 + 新增 readBoundSkillBody 绑定隔离测试

sableos-tool/src/test/java/com/sableos/tool/
├── mcp/
│   ├── McpClientServiceTest.java                        # H2 既有回归保持全绿
│   ├── RemoteMcpStreamableHttpIntegrationTest.java      # TC-028-03 三服务并存（stdio + 本地模拟 Streamable HTTP + 错误凭据/超时）与零凭据泄露
│   └── McpRevocationAndDisconnectTest.java              # TC-028-04 发现后撤权 + 断连刷新 + 021 拒绝与 tool_invocations 审计
└── sandbox/
    └── ToolSandboxWiringTest.java                       # 登记 SkillTools.loadSkillBody 豁免条目并验证其他工具红线不变

sableos-storage/src/test/java/com/sableos/storage/
├── skill/JpaSkillPackageStoreTest.java                  # V16 迁移与单 ACTIVE 唯一索引验证
└── mcp/JpaMcpServerConfigStoreTest.java                 # V16 迁移与 MCP 配置 CRUD 验证

sableos-web/src/test/java/com/sableos/web/api/
├── SkillAdminApiControllerTest.java                     # 401/403 鉴权、import、bindings、409 有引用删除
└── McpServerAdminApiControllerTest.java                 # 401/403 鉴权、CRUD、refresh、status 零凭据断言
```

**Structure Decision**: 严格在既有 9 个模块内完成依赖倒置：`sableos-core` 承载 Skill 编排与全部跨模块接口（`SkillDistributionService`、`McpServerRegistry`、`CredentialResolver`）；`sableos-tool` 保持唯一工具模块，承接 MCP SDK 1.1.4 远端传输适配、`ToolRegistry` 可用性状态与 `SkillTools`；`sableos-storage` 承接 Flyway V16 与 JPA 存储；`sableos-web` 只做薄鉴权门面与 DTO 映射；`sableos-boot` 统一装配并把 MCP 解析凭据注册至 `SensitiveDataSanitizer`。

## Complexity Tracking

| Violation / Exemption | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `SkillTools.load_skill_body` 登记 `ToolSandboxWiringTest.EXEMPTIONS`（原则 VII 边界说明） | `load_skill_body` 的权限边界是**按 Agent 的受控相对软链接**（`ContextLoader.readBoundSkillBody` 校验 `.sableos/agents/<agent>/skills/<name>` 指向 `skillsRoot` 内），不接受任意文件路径且不执行脚本 | 若强行将其纳入全局 `WhitelistSandbox.FILE_READ`，就必须把 `.sableos/skills/` 加入全局文件白名单，反而会让未绑定该 Skill 的 Agent B 借通用 `read_file` 越权读取，破坏 TC-028-01 隔离目标 |
| Skill 暂存与原子切换不经 `Sandbox.enforce(FILE_WRITE)`（原则 VII 边界说明，沿用 014 Complexity Tracking 口径） | 与 `WorkspaceApiController` 同理：`Sandbox` 约束的是「Agent 运行时工具调用」，而 Skill 导入是「管理员经 018 鉴权后的受控部署操作」；边界由 `SkillStagingValidator`（防 Zip Slip / 软链逃逸 / 超体积）和独立 `.staging/skills/` 隔离区保证 | 将 `.sableos/skills/` 加入工具 `FILE_WRITE` 白名单会允许模型运行时修改公共 Skill 目录，引入更严重提权风险 |
| `McpClientService` 引入数据库 `mcp_server_configs` 同时保留 `mcp_servers.yaml` | 既有部署与 `McpClientServiceTest` 依赖 `mcp_servers.yaml` 文件加载（H2 回归红线），同时 FR-004 要求管理员在线配置、刷新、断连远端 Streamable HTTP 服务 | 直接重写 YAML 文件无事务且破坏注释；放弃 YAML 则破坏存量部署与既有测试 |
