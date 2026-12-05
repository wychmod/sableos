# Tasks: Skill 分发与远端 MCP

**Feature**: `028-skill-distribution-remote-mcp` | **Branch**: `028-skill-distribution-remote-mcp` | **Flyway**: `V16`

> 输入：[spec.md](./spec.md) · [plan.md](./plan.md) · [data-model.md](./data-model.md) · [research.md](./research.md) · [contracts](./contracts) · [quickstart.md](./quickstart.md)
> 硬不变量：Skill 绑定唯一事实源是 `.sableos/agents/*/skills/` 受控相对软链接（不建绑定表）；导入全程零脚本执行；凭据只存受控引用（`env:` / `config:`）且零泄露；失联服务不阻断其余服务与启动；MCP 工具仍走 021 执行期授权与 `tool_invocations` 审计；不新增 Maven 模块、不新增第三方依赖。

## Phase 0 · 开工与依赖（H0/H3）

- [x] T001 核对前置（018/021 已交付）与范围；确认零新增依赖
- [x] T002 H3 实证：`mcp-core:1.1.4` 含 `HttpClientStreamableHttpTransport` + `Builder`（`endpoint` / `customizeClient` / `connectTimeout` / `openConnectionOnOpenStartup` / `httpRequestCustomizer` / `maxResponseSize`）
- [x] T003 读现有实现：`ToolRegistry` / `McpClientService` / `McpConfigLoader` / `McpServerConfig` / `McpToolAdapter` / `ContextLoader` / `Sandbox` / `ActionType` / `AccessAuthorizer`

## Phase 1 · 存储层（V16）

- [x] T004 新增 `db/migration/{sqlite,postgresql}/V16__skill_packages_and_mcp_servers.sql`（`skill_packages` 含 `(name, version)` 唯一与单 `ACTIVE` 部分唯一索引；`mcp_server_configs`）
- [x] T005 `SkillPackageEntity` / `SkillPackageRepository` / `JpaSkillPackageStore`
- [x] T006 `McpServerConfigEntity` / `McpServerConfigRepository` / `JpaMcpServerConfigStore`

## Phase 2 · core 契约

- [x] T007 [US1] `com.sableos.core.skill`：`SkillPackageStatus` / `SkillSourceType` / `SkillValidationIssue` / `SkillValidationReport` / `SkillBindingImpact` / `SkillPackage` / `SkillImportResult` / `SkillPackageDetail` / `BoundSkillContent` / `SkillPackageStore` / `SkillDistributionService` + 4 个领域异常
- [x] T008 [US1] `SkillStagingValidator`（越界路径 / 软链逃逸 / Zip Slip / 体积与文件数 / 缺 `SKILL.md` / frontmatter / 重名；全程零脚本执行）
- [x] T009 [US1] `SkillBindingScanner`（相对软链扫描：有效绑定 / 断链 / 非法）
- [x] T010 [US1] `DefaultSkillDistributionService`（018 管理员鉴权 → 暂存 → 校验 → 影响分析 → 分段 `ReentrantLock` 原子切换与回滚 → 落库）
- [x] T011 [US1] `ContextLoader.readBoundSkillBody(agentName, skillName)`（软链归属 + 越界校验 + 剥离 frontmatter，零脚本执行）
- [x] T012 [US2] `com.sableos.core.mcp`：`McpTransportType` / `McpServerStatus` / `CredentialStatus` / `McpServerSource` / `McpServerDefinition` / `McpStatusSnapshot` / `CredentialResolver` / `EnvAndPropertyCredentialResolver` / `McpServerConfigStore` / `McpServerRegistry`
- [x] T013 `AccessAuthorizer.requireAdmin(Principal)` 默认方法（401 / 403 统一）

## Phase 3 · tool 模块

- [x] T014 [US1] `ToolRegistry`：`registerMcpTools` / `markServerUnavailable` / `unregisterServerTools` / `ownerServerOf`；`toolsFor` / `findAll` 只返回可用工具
- [x] T015 [US1] `builtin/SkillTools`（`load_skill_body`，READ_ONLY + parallelizable）
- [x] T016 [US2] `McpServerConfig` 扩展（保留 4 参构造）+ `McpConfigLoader` 兼容 `streamable_http` 字段
- [x] T017 [US2] `McpFailureSummarizer`（超时 / 连接 / TLS / 401 / 403 / 沙箱 / 传输 → 脱敏截断）
- [x] T018 [US2] `McpClientService` 实现 `McpServerRegistry`：Streamable HTTP 传输 + 沙箱双道门 + `Redirect.NEVER` + 凭据按需注入 + 分服务 `ReentrantLock` + 状态快照 + 启动合并 YAML/DB
- [x] T019 [US2] `McpToolAdapter` 异常与错误输出经 `SensitiveDataSanitizer` 净化

## Phase 4 · Web 与装配

- [x] T020 [US1] `SkillAdminApiController` 5 端点 + DTO
- [x] T021 [US2] `McpServerAdminApiController` 7 端点 + DTO
- [x] T022 `GlobalExceptionHandler` 补 `SkillValidationException`(400) / `SkillDuplicateVersionException`(409) / `SkillInUseException`(409) / `SandboxViolationException`(403)
- [x] T023 `ToolConfiguration` 装配 `CredentialResolver` / `SkillDistributionService` / `McpServerRegistry`，注册 `SkillTools`，把活跃密钥接入 `SensitiveDataSanitizer`

## Phase 5 · 测试（H5）

- [x] T024 `SkillStagingValidatorTest`（越界 / 软链逃逸 / 超体积 / 缺 SKILL.md / 零脚本执行）
- [x] T025 `SkillBindingScannerTest`（有效 / 断链 / 非法）
- [x] T026 `DefaultSkillDistributionServiceTest`（TC-028-01 / TC-028-02：导入、绑定隔离、坏包零变更、有引用删除 409、未授权 401/403）
- [x] T027 `ProgressiveDisclosureTest` 扩展（`readBoundSkillBody` 绑定隔离）
- [x] T028 `RemoteMcpStreamableHttpIntegrationTest`（TC-028-03：stdio + 本地模拟 Streamable HTTP + 坏凭据，三服务状态与零凭据泄露）
- [x] T029 `McpRevocationAndDisconnectTest`（TC-028-04：撤权 `TOOL_REVOKED`、断连 `TOOL_UNAVAILABLE`、零远端调用、审计留证）
- [x] T030 `JpaSkillPackageStoreTest` / `JpaMcpServerConfigStoreTest`（V16 迁移、单 ACTIVE 唯一、CRUD）
- [x] T031 `SkillAdminApiControllerTest` / `McpServerAdminApiControllerTest`（401/403/400/409、5 字段信封、零凭据）
- [x] T032 `McpClientServiceTest` 既有 stdio 回归保持全绿

## Phase 6 · 门禁与验收（H2/H4/H5/H6）

- [x] T033 `mvn spotless:apply` + `mvn -B clean verify -Dowasp.skip=true` 全绿
- [x] T034 回归：`ProgressiveDisclosureTest` / `McpClientServiceTest` / 021 发现与授权 / `ArchitectureTest` / `ToolSandboxWiringTest`
- [x] T035 出 `acceptance-report.md`（H0–H6 + TC-028-01..04 证据）、更新 `spec.md` 状态、勾选 ROADMAP、同步 `AGENTS.md` §10
