# REST API Contract: Skill 分发与远端 MCP 管理接口（028）

> 本契约遵循 `AGENTS.md §5.3` 固定 5 字段响应信封（`code` / `message` / `data` / `timestamp` / `traceId`，禁止 `@JsonInclude(NON_NULL)`）、018 可信身份与管理员鉴权（未认证 `401`、非管理员 `403`），以及凭据零暴露红线。

## 1. 通用鉴权、安全与错误语义

- **身份与授权（承接 018 `AuthenticationResolver` + `AccessAuthorizer`）**：
  - 本契约全部端点均为受保护管理端点，控制器入口首行调用 `accessAuthorizer.requireAdmin(PrincipalContext.current())`：
    - 缺失/无效凭据 → HTTP `401 Unauthorized`（`UnauthenticatedException`）
    - 已认证但非 `ADMIN` 角色/类型 → HTTP `403 Forbidden`（`ForbiddenException`）
  - 即使配置了旧式 `unauthenticated-local`，Skill 导入/删除与 MCP 配置变更仍**必须**经过已验证管理员身份（FR-001、FR-004、TC-028-02）。
- **日志与响应净化**：
  - 所有用户输入（名称、来源、URL 等）入日志前一律经 `SensitiveDataSanitizer.sanitizeForLog(...)`（保留 `String.replaceAll("[\r\n]", "_")` 形态）；
  - 所有响应 DTO、错误 `message` 与状态摘要均**严禁**出现任何解析后的 MCP 凭据值或系统内部绝对路径。
- **固定 5 字段响应信封**：
  ```json
  {
    "code": 200,
    "message": "ok",
    "data": {},
    "timestamp": "2026-12-03T10:00:00Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

---

## 2. Skill 分发管理端点（`SkillAdminApiController`，`/api/v1/skills`）

### 2.1 端点总览

| 方法与路径 | 说明 | 权限 | 成功状态码 | 主要错误码 |
| --- | --- | --- | --- | --- |
| `GET /api/v1/skills` | 列出已登记的生效 Skill 及绑定数量 | `ADMIN` | `200` | `401`, `403` |
| `POST /api/v1/skills/import` | 导入/升级 Skill 包（支持 `multipart/form-data` zip 上传或 `application/json` 文件映射） | `ADMIN` | `200` | `400`, `401`, `403`, `409` |
| `GET /api/v1/skills/{name}` | 查看单个 Skill 的生效版本、版本历史与绑定影响 | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `GET /api/v1/skills/{name}/bindings` | 实时扫描 `.sableos/agents/*/skills/` 相对软链接，返回绑定与断链影响 | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `DELETE /api/v1/skills/{name}` | 删除零引用的 Skill（存在绑定时拒绝并列出影响 Agent） | `ADMIN` | `200` | `400`, `401`, `403`, `404`, `409` |

### 2.2 `POST /api/v1/skills/import`

支持两种请求体形态，均汇入同一 `SkillDistributionService` 校验与原子切换链：

1. **`multipart/form-data`（zip 包分发主路径）**：
   - `file`（`MultipartFile`，必填）：Skill zip 压缩包
   - `version`（`String`，必填）：版本标识（如 `1.0.0`）
   - `sourceRef`（`String`，必填）：可核查来源标识（如 `internal-registry/report-format-1.0.0.zip`）
   - `name`（`String`，可选）：期望 Skill 名；若提供则须与 `SKILL.md` frontmatter `name` 一致
2. **`application/json`（结构化文件映射导入，便于 CI 与自动化验收）**：
   ```json
   {
     "name": "report-format",
     "version": "1.0.0",
     "sourceRef": "repo:skills/report-format@v1.0.0",
     "files": {
       "SKILL.md": "---\nname: report-format\ndescription: 差异报告格式\n---\n\n# 详细规则\n...",
       "scripts/count.sh": "#!/bin/sh\necho invoked >> count.log\n"
     }
   }
   ```

**成功响应（`200 OK`）**：
```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "package": {
      "name": "report-format",
      "version": "1.0.0",
      "sourceType": "ZIP_ARCHIVE",
      "sourceRef": "internal-registry/report-format-1.0.0.zip",
      "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      "description": "差异报告格式",
      "totalBytes": 1420,
      "fileCount": 2,
      "status": "ACTIVE",
      "importedBy": "admin-1",
      "importedAt": "2026-12-03T10:00:00Z",
      "activatedAt": "2026-12-03T10:00:00Z"
    },
    "validation": {
      "valid": true,
      "scriptPaths": ["scripts/count.sh"],
      "issues": []
    },
    "bindingImpact": {
      "skillName": "report-format",
      "currentVersion": null,
      "boundAgents": ["agent-a"],
      "hasBrokenLinks": false,
      "brokenLinkAgents": []
    },
    "upgraded": false,
    "previousVersion": null
  },
  "timestamp": "2026-12-03T10:00:00Z",
  "traceId": "..."
}
```

**校验失败响应（`400 Bad Request`）**：`code = 400`，`message` 明确说明首个失败原因（如 `Skill 包校验失败 [PATH_TRAVERSAL]: 检测到越界路径 ../escape.txt`、`[SYMLINK_ESCAPE]`、`[OVERSIZE_PACKAGE]`、`[MISSING_SKILL_MD]`）；已生效版本与磁盘目录保持原状。

**重复版本响应（`409 Conflict`）**：`code = 409`，`message = "Skill 版本已存在: report-format@1.0.0"`。

### 2.3 `GET /api/v1/skills/{name}/bindings` 与 `DELETE /api/v1/skills/{name}`

- `GET /api/v1/skills/{name}/bindings` 返回 `SkillBindingImpact`（`skillName`、`currentVersion`、`boundAgents`、`hasBrokenLinks`、`brokenLinkAgents`）。
- `DELETE /api/v1/skills/{name}`：
  - 若 `boundAgents` 非空 → HTTP `409 Conflict`：
    ```json
    {
      "code": 409,
      "message": "Skill 仍被以下 Agent 绑定，拒绝移除: [agent-a]",
      "data": {
        "skillName": "report-format",
        "boundAgents": ["agent-a"]
      },
      "timestamp": "2026-12-03T10:00:05Z",
      "traceId": "..."
    }
    ```
  - 若 `boundAgents` 为空 → 移除 `.sableos/skills/{name}`、数据库标记 `REMOVED`，返回 `200 OK`（`data: null`）。

---

## 3. MCP 服务管理与状态端点（`McpServerAdminApiController`，`/api/v1/mcp/servers`）

### 3.1 端点总览

| 方法与路径 | 说明 | 权限 | 成功状态码 | 主要错误码 |
| --- | --- | --- | --- | --- |
| `GET /api/v1/mcp/servers` | 列出所有 MCP 服务配置（含来源 `YAML_FILE`/`DATABASE`、零明文凭据） | `ADMIN` | `200` | `401`, `403` |
| `POST /api/v1/mcp/servers` | 新增 MCP 服务配置（支持 `stdio` 与 `streamable_http`），可选立即连接或保持 `UNCHECKED` | `ADMIN` | `200` | `400`, `401`, `403`, `409` |
| `PUT /api/v1/mcp/servers/{name}` | 更新 MCP 服务配置并同步连接状态 | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `DELETE /api/v1/mcp/servers/{name}` | 断开连接、注销归属工具并删除数据库配置 | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `POST /api/v1/mcp/servers/{name}/refresh` | 显式重连/刷新单台服务的工具清单与健康状态 | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `POST /api/v1/mcp/servers/{name}/disconnect` | 显式断开单台服务并将其归属工具标为 `UNAVAILABLE` | `ADMIN` | `200` | `400`, `401`, `403`, `404` |
| `GET /api/v1/mcp/servers/status` | **只读**查询全部 MCP 服务分服务状态快照（消费 `McpServerRegistry.listStatuses()`，零网络 IO） | `ADMIN` | `200` | `401`, `403` |

### 3.2 新增 / 更新请求体（`POST /api/v1/mcp/servers`、`PUT /api/v1/mcp/servers/{name}`）

```json
{
  "name": "remote-analytics",
  "transport": "streamable_http",
  "enabled": true,
  "url": "https://mcp.internal.example/mcp",
  "credentialRef": "env:MCP_ANALYTICS_TOKEN",
  "authHeaderName": "Authorization",
  "authScheme": "Bearer",
  "connectTimeoutMs": 5000,
  "readTimeoutMs": 15000,
  "connectNow": true
}
```

- **请求校验规则**：
  - `transport = "streamable_http"`：`url` 必填且须过 `Sandbox.enforce(HTTP_REQUEST, url)`（不在部署者允许域名范围 → `403 Forbidden` 或 `400`，统一以 `SandboxViolationException` 映射 `403` 并说明域名未在允许连接范围）；`url` 含 `userInfo` → `400`；`credentialRef` 非空时必须以 `env:` 或 `config:` 开头，否则 `400`（拒绝明文密钥入参）。
  - `transport = "stdio"`：`command` 必填，`url` 与 `credentialRef` 必须为空。
  - `connectNow`（boolean，缺省 `true`）：设为 `false` 时仅落库并登记为 `UNCHECKED`（不发起网络连接）。
  - 即使 `connectNow = true` 且远端当前不可达，配置保存仍成功返回 `200`，响应体中 `status` 字段如实报告 `UNREACHABLE` 或 `UNCONFIGURED` 及净化后的 `failureSummary`，不阻塞管理操作。

### 3.3 分服务状态响应（`GET /api/v1/mcp/servers/status`）

```json
{
  "code": 200,
  "message": "ok",
  "data": [
    {
      "serverName": "local-stdio",
      "transport": "STDIO",
      "enabled": true,
      "source": "YAML_FILE",
      "endpointSummary": "mcp-stdio-helper",
      "credentialStatus": "NOT_REQUIRED",
      "credentialRef": null,
      "status": "AVAILABLE",
      "loadedToolCount": 2,
      "loadedToolNames": ["local_echo", "local_sum"],
      "failureSummary": null,
      "lastCheckedAt": "2026-12-03T10:00:01Z",
      "configVersion": 1
    },
    {
      "serverName": "remote-healthy",
      "transport": "STREAMABLE_HTTP",
      "enabled": true,
      "source": "DATABASE",
      "endpointSummary": "https://mcp.internal.example/mcp",
      "credentialStatus": "CONFIGURED",
      "credentialRef": "env:MCP_ANALYTICS_TOKEN",
      "status": "AVAILABLE",
      "loadedToolCount": 1,
      "loadedToolNames": ["remote_query"],
      "failureSummary": null,
      "lastCheckedAt": "2026-12-03T10:00:01Z",
      "configVersion": 1
    },
    {
      "serverName": "remote-bad-auth",
      "transport": "STREAMABLE_HTTP",
      "enabled": true,
      "source": "DATABASE",
      "endpointSummary": "https://bad.internal.example/mcp",
      "credentialStatus": "CONFIGURED",
      "credentialRef": "env:MCP_BAD_TOKEN",
      "status": "UNREACHABLE",
      "loadedToolCount": 0,
      "loadedToolNames": [],
      "failureSummary": "远端 MCP 认证失败（HTTP 401）",
      "lastCheckedAt": "2026-12-03T10:00:02Z",
      "configVersion": 1
    }
  ],
  "timestamp": "2026-12-03T10:00:05Z",
  "traceId": "..."
}
```

> **零凭据硬约束**：响应中绝不包含任何已解析的 token/secret 文本；即便远端服务器在 HTTP 401/500 响应体中回显了客户端发送的 `Authorization` 头，经 `SensitiveDataSanitizer` 处理后也会被替换为 `[REDACTED]`，保证 SC-002 凭据泄露次数恒为 0。

---

## 4. `GlobalExceptionHandler` 新增异常映射增量

| 异常类 | HTTP 状态码 | 响应 `data` / `message` 语义 |
| --- | --- | --- |
| `SkillValidationException` | `400` | `message` 含首个结构化原因码（不含原始未净化输入）；`data` 为 `SkillValidationReport`（仅问题码与相对路径） |
| `SkillDuplicateVersionException` | `409` | `message` 点名重复的 `name@version` |
| `SkillInUseException` | `409` | `message` 列出影响 Agent；`data` 含 `{skillName, boundAgents}` |
| `SandboxViolationException`（管理端点预检） | `403` | `message` 固定安全说明（域名不在允许连接范围，不反射任意输入） |
| `UnauthenticatedException` / `ForbiddenException` | `401` / `403` | 沿用 018 统一映射 |
