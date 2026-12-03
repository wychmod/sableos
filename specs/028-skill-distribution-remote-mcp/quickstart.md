# Quickstart & Verification Guide: Skill 分发与远端 MCP（028）

> 本手册给出 `028-skill-distribution-remote-mcp` 全部 4 个必验验收用例（`TC-028-01`–`TC-028-04`）与 H2 跨功能回归的可复现验证方案、断言判据和 Maven 命令。全部自动化夹具使用隔离临时工作区（`@TempDir`）、独立 SQLite 测试库与本地受控模拟服务，**不依赖外网或真实第三方凭据**。

## 1. 前置环境与配置核对

1. 确认本机 JDK 21 与 Maven 工具链：
   ```powershell
   java -version
   mvn -version
   ```
2. 确认 MCP SDK 1.1.4 传输类存在（H3 实证命令，已在规划阶段通过）：
   ```powershell
   $jar = "$env:USERPROFILE\.m2\repository\io\modelcontextprotocol\sdk\mcp-core\1.1.4\mcp-core-1.1.4.jar"
   javap -cp $jar io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport 'io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport$Builder' io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer
   ```
   **预期**：输出 `HttpClientStreamableHttpTransport`、`Builder.endpoint` / `customizeClient` / `httpRequestCustomizer` / `connectTimeout` / `openConnectionOnStartup` 与 `McpSyncHttpClientRequestCustomizer.customize(...)`。

## 2. 验收用例验证步骤（1-to-1 对应 `spec.md`）

### TC-028-01 · 合法导入与绑定（FR-001、FR-002、FR-003、SC-001）

- **测试夹具**：
  - 隔离 `@TempDir` 工作区包含 `.sableos/agents/agent-a/AGENT.md`、`.sableos/agents/agent-b/AGENT.md`、`.sableos/skills/`。
  - 构造合法 zip 包 `report-format@1.0.0`：包含合法 `SKILL.md`（frontmatter 含 `name: report-format`、`description: 差异报告格式`，正文含独有段落 `# 完整分级细则\nP0 立即阻断`）与一个计数脚本 `scripts/counter.sh`（若被执行会在临时计数文件追加一行并递增计数）。
  - 仅在 `agent-a/skills/report-format` 建立指向 `../../../skills/report-format` 的受控相对软链接；`agent-b` 不建立该软链接。
- **执行步骤**：
  1. 以 `ADMIN` 身份调用 `POST /api/v1/skills/import`（或 `SkillDistributionService.importZip`）导入 `report-format@1.0.0`（`sourceRef = "repo:skills/report-format@1.0.0"`）。
  2. 调用 `GET /api/v1/skills/report-format` 与 `GET /api/v1/skills/report-format/bindings` 核对登记结果。
  3. 分别用 `ContextLoader.systemPrompt(profileA)` 与 `ContextLoader.systemPrompt(profileB)` 组装上下文。
  4. 分别在 `agent-a` 与 `agent-b` 运行上下文中显式调用工具 `load_skill_body("report-format")`。
  5. 检查计数脚本的执行计数文件。
- **必验通过判据**：
  - 登记记录包含 `name = "report-format"`、`version = "1.0.0"`、`sourceRef = "repo:skills/report-format@1.0.0"`、`status = ACTIVE` 与非空 `sha256`；`boundAgents = ["agent-a"]`。
  - `agent-a` 的 `systemPrompt` **仅含元数据**（`report-format` 与 `差异报告格式`），**不含正文**（`P0 立即阻断`）且不含脚本代码；显式调用 `load_skill_body("report-format")` 成功返回正文 `P0 立即阻断`。
  - `agent-b` 的 `systemPrompt` 不含 `report-format`；显式调用 `load_skill_body("report-format")` 抛出 `SkillNotBoundException`（经 `ToolExecutor` 收敛为失败结果并记 `tool_invocations`）。
  - 计数脚本在导入、登记、组装和按需读取全过程执行次数 **严格为 `0`**。

### TC-028-02 · 导入失败与有引用移除（FR-001、FR-002、SC-001）

- **测试夹具**：
  - 承接已生效且被 `agent-a` 相对软链接引用的 `report-format@1.0.0`；预先记录工作区内所有文件快照与哈希。
  - 准备 5 组坏输入：① 越界路径 zip（含 `../escape.txt`）；② 符号链接逃逸 zip（POSIX `0120000` 软链条目）；③ 超体积包（解压超过配置阈值）；④ 缺失 `SKILL.md` 的 zip；⑤ 重复版本 `1.0.0`；⑥ 未认证调用方（无凭据）与普通非管理员调用方（`PrincipalType.USER`）。
- **执行步骤**：
  1. 用未认证身份与非管理员身份分别调用 `POST /api/v1/skills/import` → 预期返回 `401` 与 `403`。
  2. 用管理员身份依次提交上述坏包尝试升级 `report-format@2.0.0` 与重复导入 `1.0.0`。
  3. 用管理员身份调用 `DELETE /api/v1/skills/report-format` 尝试移除仍被 `agent-a` 引用的 Skill。
  4. 重核工作区磁盘目录、软链接有效性、数据库 `skill_packages` 生效行以及暂存目录清理情况。
- **必验通过判据**：
  - 未授权请求返回 `401`/`403` 且未触及磁盘。
  - 每个坏包均返回 `400`（重复版本返回 `409`），`message` / `validationReport.issues` 含准确失败码（`PATH_TRAVERSAL` / `SYMLINK_ESCAPE` / `OVERSIZE_PACKAGE` / `MISSING_SKILL_MD` / `DUPLICATE_VERSION`）。
  - 有引用删除返回 `409 Conflict`，明确列出受影响方 `boundAgents: ["agent-a"]`。
  - 全程结束后 `.sableos/skills/report-format` 仍为 v1 完整内容，`agent-a` 的相对软链接有效可读，`.staging/skills/` 已清理，**临时工作区以外无任何文件被创建或修改**。

### TC-028-03 · 三个 MCP 服务并存（FR-004、FR-005、SC-002）

- **测试夹具**：
  - `WhitelistSandbox` HTTP 白名单显式放行 `127.0.0.1` / `localhost`（模拟部署者授权连接范围）。
  - 在同一运行时并列配置 3 台 MCP 服务：
    1. `local-stdio`（`STDIO`）：可控测试工厂/轻量 stdio 服务，暴露 1 个工具 `stdio_echo`。
    2. `remote-ok`（`STREAMABLE_HTTP`）：进程内 `com.sun.net.httpserver.HttpServer` 模拟 MCP Streamable HTTP 服务端（校验 `Authorization: Bearer FAKE-VALID-TOKEN-028`），暴露 1 个工具 `remote_sum` 并记录调用次数。
    3. `remote-fail`（`STREAMABLE_HTTP`）：指向错误凭据（服务端返回 HTTP `401` 且在错误体里故意回显请求头中的假凭据 `FAKE-SECRET-LEAK-TEST-999`）或人为延迟触发 `connectTimeoutMs` / `readTimeoutMs` 超时的本地模拟端点。
  - 所有凭据仅经 `env:` / `config:` 受控引用配置（`FAKE-VALID-TOKEN-028`、`FAKE-SECRET-LEAK-TEST-999` 均注入 `CredentialResolver` 并注册到 018 `SensitiveDataSanitizer`）。
- **执行步骤**：
  1. 启动/调用 `McpClientService.connectAll(toolRegistry)`（验证不抛异常、不阻塞启动）。
  2. 分别经 `ToolExecutor` 执行 `stdio_echo` 与 `remote_sum`。
  3. 调用 `GET /api/v1/mcp/servers/status`（管理员身份）与 `McpServerRegistry.listStatuses()`。
  4. 扫描捕获的日志（Logback `ListAppender`）、API 状态响应 JSON、SSE 事件负载和模拟模型输入，检索 `FAKE-VALID-TOKEN-028` 与 `FAKE-SECRET-LEAK-TEST-999`。
- **必验通过判据**：
  - 运行时正常启动；`stdio_echo` 与 `remote_sum` 均调用成功并返回预期结果。
  - 三服务状态分别为：`local-stdio -> AVAILABLE (loadedToolCount=1)`、`remote-ok -> AVAILABLE (loadedToolCount=1)`、`remote-fail -> UNREACHABLE (loadedToolCount=0, failureSummary 非空且仅归属 remote-fail)`；每条记录均带 `lastCheckedAt`。
  - 日志、API 响应、状态摘要、事件及模型输入中两个假凭据出现次数 **严格为 `0`**。

### TC-028-04 · 发现后撤权或失联（FR-006、SC-002）

- **测试夹具**：
  - 已连接的本地模拟 Streamable HTTP 服务 `remote-ok`，暴露工具 `remote_sum`，服务端维护 `AtomicInteger remoteInvocationCount`（初值 0）。
  - 构造会话 `session-028-04` 与运行 `run-028-04`（带 018 `RunContext` 与 021 `SessionToolDiscoveryState`），先经 021 `discover_tools` 发现 `remote_sum` 并验证初始状态下可成功调用 1 次（`remoteInvocationCount == 1`）。
- **执行步骤**：
  1. **第一轮（发现后撤权）**：对本次运行通过 `ToolGrant.revoke("remote_sum")` 撤销权限，随后尝试经 `ToolExecutor.execute(...)` 调用已发现的 `remote_sum`。
  2. **第二轮（服务断连并刷新可用性）**：恢复授权但停止模拟远端服务并调用 `POST /api/v1/mcp/servers/remote-ok/refresh`（或 `disconnectServer("remote-ok")`），确认服务状态变为 `UNREACHABLE` 且 `ToolRegistry.isAvailable("remote_sum") == false`；随后再次请求调用 `remote_sum`。
  3. 查询 `tool_invocations` 审计表与 `McpServerRegistry.findStatus("remote-ok")`。
- **必验通过判据**：
  - 第一轮返回拒绝结果（原因码 `TOOL_REVOKED`），`remoteInvocationCount` 仍为 `1`（零新增真实远端调用）。
  - 第二轮返回拒绝/不可用结果（原因码 `TOOL_UNAVAILABLE`），`remoteInvocationCount` 仍为 `1`（零新增真实远端调用）。
  - `tool_invocations` 中可查到两轮拒绝记录，均准确关联 `session_id = "session-028-04"`、`run_id`、`tool_call_id`、`tool_name = "remote_sum"`、`execution_mode = "DENIED"`、`success = false`，且 `error_message` 分别标明撤权与失联/不可用。

## 3. 回归与构建门禁命令（H2 & H5）

### 3.1 定向单元测试与 H2 重点回归

```powershell
# 1. Core：Skill 分发、软链绑定扫描与既有渐进式披露回归
mvn -pl sableos-core -Dtest=SkillStagingValidatorTest,SkillBindingScannerTest,DefaultSkillDistributionServiceTest,ProgressiveDisclosureTest test

# 2. Tool：MCP stdio 兼容回归、远端三服务、撤权与断连、沙箱首行守卫、021 发现与授权回归
mvn -pl sableos-tool -Dtest=McpClientServiceTest,RemoteMcpStreamableHttpIntegrationTest,McpRevocationAndDisconnectTest,ToolSandboxWiringTest test

# 3. Storage：Flyway V16 迁移与 JPA 持久化
mvn -pl sableos-storage -Dtest=JpaSkillPackageStoreTest,JpaMcpServerConfigStoreTest test

# 4. Web：Skill 与 MCP 管理 API 鉴权、5 字段信封、零凭据泄露
mvn -pl sableos-web -Dtest=SkillAdminApiControllerTest,McpServerAdminApiControllerTest test

# 5. Boot：架构红线（ArchUnit）
mvn -pl sableos-boot -Dtest=ArchitectureTest test
```

### 3.2 格式化与全量质量门禁

```powershell
# 自动格式化（Spotless google-java-format）
mvn spotless:apply

# 全模块构建 + Spotless + PMD P3C + Checkstyle + SpotBugs/FindSecBugs + 全量单测
mvn -B clean verify

# 若存在标注 @Tag("integration") 的远端 MCP 集成验收测试，显式解除排除单独运行并核对实跑数
mvn -B -pl sableos-tool -DexcludedGroups= -Dgroups=integration -Dtest=RemoteMcpStreamableHttpIntegrationTest,McpRevocationAndDisconnectTest test
```
