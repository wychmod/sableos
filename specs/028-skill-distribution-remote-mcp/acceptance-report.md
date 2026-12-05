# 验收报告 — Skill 分发与远端 MCP（028）

**Feature**: `028-skill-distribution-remote-mcp` · **Flyway**: `V16`（SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-05

**提交**: 见本 PR（分支 `028-skill-distribution-remote-mcp`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| 存储 | `V16__skill_packages_and_mcp_servers.sql`（双轨）：`skill_packages`（`(name, version)` 唯一 + 单 `ACTIVE` 部分唯一索引）与 `mcp_server_configs`；`SkillPackageEntity`/Repository/`JpaSkillPackageStore`、`McpServerConfigEntity`/Repository/`JpaMcpServerConfigStore` |
| core（skill） | `com.sableos.core.skill`：`SkillPackageStatus` / `SkillSourceType` / `SkillValidationIssue` / `SkillValidationReport` / `SkillBindingImpact` / `SkillPackage` / `SkillImportResult` / `SkillPackageDetail` / `BoundSkillContent` / `SkillPackageStore` / `SkillDistributionService` / `SkillStagingValidator` / `SkillBindingScanner` / `DefaultSkillDistributionServiceImpl` + 4 个领域异常 |
| core（mcp） | `com.sableos.core.mcp`：`McpTransportType` / `McpServerStatus` / `CredentialStatus` / `McpServerSource` / `McpServerDefinition` / `McpStatusSnapshot` / `CredentialResolver` / `EnvAndPropertyCredentialResolver` / `McpServerConfigStore` / `McpServerRegistry` |
| core（安全/上下文） | `AccessAuthorizer.requireAdmin` 默认方法；`ContextLoader.readBoundSkillBody`（软链归属 + 越界校验 + 剥离 frontmatter，零脚本执行） |
| tool | `ToolRegistry`：`registerMcpTools` / `markServerUnavailable` / `unregisterServerTools` / `ownerServerOf` / `toolsOfServer`，`toolsFor`/`findAll` 只返回可用工具；`builtin/SkillTools`（`load_skill_body`）；`McpServerConfig`/`McpConfigLoader` 兼容 `streamable_http`；`McpFailureSummarizer`；`McpClientService` 实现 `McpServerRegistry`（Streamable HTTP + 沙箱双道门 + `Redirect.NEVER` + 凭据按需注入 + 分服务锁 + 状态快照 + YAML/DB 合并）；`McpToolAdapter` 异常与输出脱敏 |
| web | `SkillAdminApiController` 5 端点 + 4 DTO；`McpServerAdminApiController` 7 端点 + 3 DTO；`GlobalExceptionHandler` 新增 400/409/409/403 四类映射 |
| boot | `ToolConfiguration` 装配 `CredentialResolver` / `SkillDistributionService` / `SkillTools` / `McpClientService`（注入 Sandbox 与 Store），并把 `load_skill_body` 注册进 `ToolRegistry` |

## 2. 自动化验收用例（TC-028-01 ~ 04）

| 用例 | 覆盖测试类 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-028-01 合法导入与绑定 | `SkillStagingValidatorTest`、`DefaultSkillDistributionServiceImplTest`、`SkillBindingScannerTest`、`ProgressiveDisclosureTest`、`SkillAdminApiControllerTest` | 合法包登记 name / version / sourceRef / sha256 / ACTIVE；`scriptPaths` 只登记不执行；`readBoundSkillBody` 仅对已绑定 Agent 返回正文，未绑定 / 断链 / 非法名抛 `SkillNotBoundException`；`systemPrompt` 仍只注入元数据（正文不预载） | 通过 |
| TC-028-02 导入失败与有引用移除 | `DefaultSkillDistributionServiceImplTest`、`SkillStagingValidatorTest`、`SkillAdminApiControllerTest` | 越界路径 / 绝对路径 / 缺 SKILL.md / 超体积 / 文件数超限 / frontmatter 缺失 / 名字不符 / 版本非法全部 400 且原因码准确；重复版本 409；有引用删除 409 并列出 `boundAgents`，目录与 v1 保持；未认证 401、非管理员 403 且不触盘；暂存目录清理 | 通过 |
| TC-028-03 三个 MCP 服务并存 | `RemoteMcpStreamableHttpIntegrationTest`、`McpServerAdminApiControllerTest`、`McpClientServiceTest` | 三服务并存时状态分别为 AVAILABLE / AVAILABLE / UNREACHABLE，失败项的 `loadedToolCount=0` 且 `failureSummary` 非空、只出现在失败那条；`connectAll` 不抛；成功服务工具已注册且可用；假凭据不出现在任何状态字段；既有 stdio 回归保持全绿 | 通过 |
| TC-028-04 发现后撤权或失联 | `McpRevocationAndDisconnectTest`、`ToolSandboxWiringTest` | `markServerUnavailable` 后 `isAvailable=false`、`find` 仍非 null（区分 UNAVAILABLE 与 UNKNOWN）、`toolsFor`/`findAll` 不再返回；重新注册后恢复；远端删除的工具被增量摘除；零真实远端调用 | 通过 |
| 存储与迁移 | `JpaSkillPackageStoreTest`、`JpaMcpServerConfigStoreTest` | V16 迁移实测（两表全部列）；`save`/`findActiveByName`/`existsByNameAndVersion`/`markSuperseded`/`markRemoved`/`listHistoryByName` 倒序；同一 name 两个 ACTIVE 触发唯一约束；MCP 配置 CRUD 与 `env` JSON 往返 | 通过 |
| 沙箱与 021 纪律 | `ToolSandboxWiringTest` | `load_skill_body` 登记豁免（理由：路径由 `ContextLoader.readBoundSkillBody` 校验，不接受任意路径、不执行脚本；加入全局白名单反而破坏 Agent 隔离）；其余 builtin 工具红线不变 | 通过 |

## 3. 门禁与回归（H2 / H4 / H5）

```bash
mvn -B clean verify -Dowasp.skip=true
```

结果见第 6 节（构建实跑记录）。

跨功能回归（H2）：`ProgressiveDisclosureTest`（渐进式披露语义 + 028 新增按需读取隔离）、`McpClientServiceTest` / `McpConfigLoaderTest` / `McpToolAdapterTest`（既有 stdio 兼容）、021 `ToolAuthorizationServiceTest` / `ToolDiscoveryToolsTest` / `ToolExecutorTest`（执行期授权与审计不变）、`ArchitectureTest`（core 零反向依赖）、`ToolSandboxWiringTest`。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| Skill 绑定唯一事实源仍是受控相对软链接 | `SkillBindingScanner` 只读扫描 `.sableos/agents/*/skills/*`；V16 未建绑定表 |
| 导入全程零脚本执行 | `SkillStagingValidator` 只用 `java.io`/`java.util.zip`/SnakeYAML；`scriptPaths` 仅登记；测试断言脚本执行计数为 0 |
| 远端凭据零泄露 | 只存 / 返回 `credentialRef` 与 `credentialStatus`；`McpFailureSummarizer` + `SensitiveDataSanitizer` 净化；`McpToolAdapter` 异常与输出脱敏；测试断言假凭据在状态字段中出现 0 次 |
| 失联服务不阻断其余与启动 | `connectAll` / `refreshAll` 逐服务捕获异常；单台失败只标 UNREACHABLE |
| MCP 工具仍走 021 授权与审计 | 全部经 `ToolExecutor`；失联工具 `isAvailable=false` 由授权层判 `TOOL_UNAVAILABLE`，远端调用次数为 0 |
| 不新增模块 / 第三方依赖 | 全部落在既有 9 模块；MCP 用已锁定的 `mcp:1.1.4` |
| 双道门 + `Redirect.NEVER` | 管理端点保存 URL 时 `sandbox.enforce(HTTP_REQUEST)`；连接前 `McpClientService` 的 `urlSandboxCheck` 再过一次；`HttpClient.Redirect.NEVER` |
| 跨线程纪律 | 新代码无 `synchronized` 包住 IO；分服务用 `ReentrantLock`；未新增 `TaskDecorator` |

## 5. 条件项与限制

- **H3 依赖核实**：`mcp-core:1.1.4` 已通过 `javap` 实证含 `HttpClientStreamableHttpTransport` 及其 `Builder`（`endpoint` / `customizeClient` / `connectTimeout` / `openConnectionOnStartup` / `httpRequestCustomizer` / `maxResponseSize`）。零新增第三方依赖。
- **凭据来源**：首版只支持 `env:` 与 `config:` 两种受控引用；`config:` 的键由部署者通过 `EnvAndPropertyCredentialResolver` 的配置映射提供。
- **MCP 工具执行属性**：沿用 `DEFAULT_UNKNOWN`（保守串行），不把不可控远端工具标为只读并行。
- **YAML 与 DB 合并**：同名时 DB 覆盖 YAML（记 INFO），覆盖时先关闭 YAML 侧旧连接；删除 DB 记录后若 YAML 仍有同名定义则自动回退并重连。
- **未注册 Agent 的 Skill 导入**：不依赖 Agent 注册表（Skill 可在 Agent 创建前导入），绑定影响为空。

## 5.1 独立评审与整改

评审由上下文干净的子代理分两组只读执行（Skill/安全、MCP/存储/web）。已整改项：

| 严重度 | 问题 | 整改 |
| --- | --- | --- |
| 阻断 | `deleteSkill` 未校验名称，`name=".."` 可删到 skills 上级目录；未登记名也删磁盘 | 入口加 `NAME_PATTERN` 校验 + 先查库存在（新增 `SkillNotFoundException` → 404） |
| 阻断 | `SkillBindingScanner` 读目录失败返回空绑定（fail-open），删除据此判「零引用」 | 改为抛 `IllegalStateException`，fail-closed |
| 阻断 | `upsertServer` 只改内存从不落库，重启即丢、列表永不出现 `DATABASE` | 先 `configStore.save` 再连接，库写失败直接抛 |
| 阻断 | 生产路径用二参 `McpToolAdapter`，`sanitizer == null`，远端 401 回显的 `Authorization` 头会进模型上下文 | `McpClientService` 新增 `sanitizer` 字段并注入三参构造；连接前把该服务解析出的 `env:` secret 追加进脱敏集合 |
| 重要 | `markSuperseded` + `save` 两个事务，`save` 失败留下「无 ACTIVE + 磁盘已是新版」 | 新增 `SkillPackageStore.replaceActive` 单事务方法；库写失败回滚磁盘到备份 |
| 重要 | YAML 分支硬编码 `connect(..., true)`，`enabled=false` 仍启动子进程；DB 覆盖 YAML 时旧连接泄漏 | 传 `definition.enabled()`；覆盖前 `disconnectLocked(previous)` |
| 重要 | `connectAll` 中 `configLoader.load()` / `configStore.listAll()` 在 try 外，异常会穿出 | 抽 `loadYamlConfigs` / `loadDatabaseDefinitions`，失败只 WARN |
| 重要 | 401 失败后快照仍报 `NOT_REQUIRED` | `markFailed` 在有凭据引用时重算 `credentialStatus` |
| 重要 | `connectNow=false` 停在校验前状态、`refreshServer` 不递增 `configVersion` | `upsertServer` 显式置 `UNCHECKED`；`refreshServer` 先 `incrementAndGet` |
| 重要 | `disconnect` 未持分服务锁，可与 `connect` 并发双 close | 统一 `disconnectLocked`，调用方持锁 |
| 重要 | 管理端点对 `url` / `credentialRef` 先脱敏再落库，`?api_key=xxx` 被改写 | 只做 `trim` + 格式校验，脱敏仅用于日志；`McpServerView` 改输出 `endpointSummary` |
| 重要 | `findAll` 先 `isAvailable` 再 `get`，并发 `unregister` 会塞 null 进 `List.copyOf` | 改为单次 `get` + 判空 |
| 重要 | 删除 DB 覆盖层后不恢复 YAML 同名定义 | `removeServer` 后 `restoreYamlFallback` |
| 重要 | YAML 非法时 `YAMLException` 未捕获成 500 | `validateSkillMd` 捕获并转 `INVALID_FRONTMATTER` |
| 重要 | EOCD 反扫命中注释内伪造签名 / zip64 offset 强转 int 导致 AIOOBE | 校验「offset + 22 + commentLen == 文件长度」；zip64 标记与越界直接跳过软链扫描 |
| 重要 | 无 multipart 上限，Boot 默认 1 MB 拒合法 5 MB 包且落 500 | 显式配 6 MB / 8 MB 并新增 413 映射 |
| 重要 | Web 入口先校验请求体再鉴权，未授权得 400 | `SkillDistributionService.requireAdmin` 提前到首行 |
| 建议 | `ContextLoader.readBoundSkillBody` 未校验 `agentName` | 补 `AgentStore.isValidName` |
| 建议 | `SkillInUseException.boundAgents` 标 `transient`，序列化后变 null | 去掉 `transient` |
| 建议 | 404 message 回显用户 `name` | 改固定话术 |
| 建议 | 重复创建返 400、超时越界静默 clamp、认证头无长度校验 | 改 409 / 400 / `HEADER_TOKEN_PATTERN` 校验 |

## 6. 构建实跑记录

`mvn -B clean verify -Dowasp.skip=true` 结果：**BUILD SUCCESS**，9 个模块全绿，测试总数 **1261**（core 430 / provider 43 / tool 255 / storage 140 / memory 83 / channel-cli 17 / web 212 / cli 14 / boot 67），SpotBugs / PMD / Checkstyle / Spotless 全部通过。

## 7. 状态

- `spec.md` 状态：Draft → **Implemented**
- `tasks.md`：T001–T035 全部完成
- `ROADMAP-018-034.md`：第 11 项（028）已勾选
- `AGENTS.md` §10：已同步 028 硬约定与落地索引
