# REST API, 018/022 Integration & Configuration Contract (`025-safe-file-changes`)

> 所有 HTTP 端点严格返回统一 **5 字段 `ApiResponse<T>` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`，不加 `@JsonInclude(NON_NULL)`），严格接入 018 可信身份与对象授权，所有写入日志的用户可控路径与参数必须经 `String.replaceAll("[\r\n]", "_")` 净化。

---

## 1. 认证与授权前置规则（复用 018 `com.sableos.core.security`）

| 端点 | 认证要求 | 对象授权规则（`AccessAuthorizer`） | 未认证 / 越权响应 |
| --- | --- | --- | --- |
| `GET /api/v1/runs/{runId}/file-changes` | 强制已认证主体 | `requireRunAccess(principal, run, RunAction.READ)` | `401` / `403` |
| `GET /api/v1/runs/{runId}/file-changes/preview` | 强制已认证主体 | `requireRunAccess(principal, run, RunAction.READ)` | `401` / `403` |
| `POST /api/v1/runs/{runId}/file-changes/rollback` | 强制已认证主体 | `requireRunAccess(principal, run, RunAction.CANCEL)`（归属者或 `ADMIN`，且须通过 `Sandbox.enforce`） | `401` / `403` |
| `POST /api/v1/workspaces/tasks/{workspaceId}` | 强制已认证主体 | 要求归属该 `runId`/`sessionId` 写权限或 `ADMIN` | `401` / `403` |
| `GET /api/v1/workspaces/tasks/{workspaceId}` | 强制已认证主体 | 工作区 `ownerPrincipalId == principal.id` 或 `ADMIN` | `401` / `403` |
| `DELETE /api/v1/workspaces/tasks/{workspaceId}` | 强制已认证主体 | 工作区 `ownerPrincipalId == principal.id` 或 `ADMIN` | `401` / `403` |

---

## 2. 文件变更查询、预览与回退端点（`FileChangeApiController`）

### 2.1 查询运行已记录的文件变更：`GET /api/v1/runs/{runId}/file-changes`

- **响应 `200 OK`**：
  ```json
  {
    "code": 200,
    "message": "ok",
    "data": {
      "runId": "run_01j...",
      "sessionId": "web:user-a:coder",
      "changes": [
        {
          "changeId": "chg_01j...",
          "changeSeq": 1,
          "toolCallId": "call_01",
          "toolName": "edit_file",
          "operationType": "EDIT",
          "attribution": "CONFIRMED",
          "requestedPath": "src/App.java",
          "resolvedRealPath": "/workspace/tasks/ws-1/src/App.java",
          "preExists": true,
          "preVersionHash": "a1b2...64hex",
          "postExists": true,
          "postVersionHash": "c3d4...64hex",
          "diffSha256": "e5f6...64hex",
          "approvalInteractionId": "int_01j...",
          "snapshotArtifactId": "art_01j...",
          "protectionLevel": "FULL_LOCAL_COOPERATIVE",
          "rollbackStatus": "ACTIVE",
          "rollbackConflictReason": null,
          "rolledBackBy": null,
          "rolledBackAt": null,
          "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
          "createdAt": "2026-12-03T10:15:30Z"
        }
      ]
    },
    "timestamp": "2026-12-03T10:16:00Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```
- **错误响应**：`runId` 不存在 → `404 Not Found`。

### 2.2 预览运行变更与回退覆盖范围：`GET /api/v1/runs/{runId}/file-changes/preview`

- **语义**：只读操作（零磁盘修改、零状态变更）。返回每条已确认变更的脱敏 diff 预览、与当前实盘版本的匹配状态，以及同运行中未能确认归属的外部/Shell 变更提示。
- **响应 `200 OK`**：
  ```json
  {
    "code": 200,
    "message": "ok",
    "data": {
      "runId": "run_01j...",
      "sessionId": "web:user-a:coder",
      "rollbackableCount": 1,
      "conflictedCount": 1,
      "uncoveredCount": 1,
      "confirmedChanges": [
        {
          "changeId": "chg_01",
          "changeSeq": 1,
          "toolName": "edit_file",
          "operationType": "EDIT",
          "attribution": "CONFIRMED",
          "requestedPath": "F1.txt",
          "resolvedRealPath": "/tmp/ws/F1.txt",
          "preVersionHash": "1111...64hex",
          "postVersionHash": "2222...64hex",
          "currentDiskHash": "2222...64hex",
          "currentVersionMatchesPost": true,
          "rollbackEligible": true,
          "ineligibleReason": null,
          "rollbackStatus": "ACTIVE",
          "diffSha256": "aaaa...64hex",
          "diffPreview": "--- a/F1.txt\n+++ b/F1.txt\n@@ -1,1 +1,1 @@\n-old\n+new\n"
        },
        {
          "changeId": "chg_02",
          "changeSeq": 2,
          "toolName": "edit_file",
          "operationType": "EDIT",
          "attribution": "CONFIRMED",
          "requestedPath": "F2.txt",
          "resolvedRealPath": "/tmp/ws/F2.txt",
          "preVersionHash": "3333...64hex",
          "postVersionHash": "4444...64hex",
          "currentDiskHash": "5555...64hex",
          "currentVersionMatchesPost": false,
          "rollbackEligible": false,
          "ineligibleReason": "FILE_MODIFIED_EXTERNALLY",
          "rollbackStatus": "ACTIVE",
          "diffSha256": "bbbb...64hex",
          "diffPreview": "--- a/F2.txt\n+++ b/F2.txt\n@@ -1,1 +1,1 @@\n-a\n+b\n"
        }
      ],
      "uncoveredNotices": [
        {
          "source": "SHELL_TOOL",
          "toolCallId": "call_shell_01",
          "summary": "本次运行曾执行 shell 工具，其产生的文件改动归属未确认，不在自动回退覆盖范围内",
          "attribution": "UNCONFIRMED"
        }
      ]
    },
    "timestamp": "2026-12-03T10:16:05Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

### 2.3 回退已确认归属的文件变更：`POST /api/v1/runs/{runId}/file-changes/rollback`

- **请求体（可选字段）**：
  ```json
  {
    "changeIds": ["chg_01", "chg_02"]
  }
  ```
  - `changeIds` 省略或为空数组时，按 `changeSeq DESC` 逆序处理该 `runId` 下全部 `CONFIRMED` 记录。
  - 若指定 `changeIds` 中包含不属于该 `runId` 的 ID → `400 Bad Request`。
- **响应 `200 OK`**（逐文件独立报告结果；部分冲突不阻断其他可恢复文件回退，便于调用方精确查看 F1 已恢复、F2 保留冲突与 Shell 未覆盖）：
  ```json
  {
    "code": 200,
    "message": "ok",
    "data": {
      "runId": "run_01j...",
      "rollbackTraceId": "9af12c34...",
      "operatorPrincipalId": "user-a",
      "executedAt": "2026-12-03T10:17:00Z",
      "restoredCount": 1,
      "conflictCount": 1,
      "blockedCount": 0,
      "skippedCount": 0,
      "results": [
        {
          "changeId": "chg_02",
          "resolvedRealPath": "/tmp/ws/F2.txt",
          "outcome": "CONFLICT_PRESERVED",
          "expectedPostVersionHash": "4444...64hex",
          "actualCurrentVersionHash": "5555...64hex",
          "restoredVersionHash": null,
          "detail": "文件已被外部修改，已保留当前内容未覆盖"
        },
        {
          "changeId": "chg_01",
          "resolvedRealPath": "/tmp/ws/F1.txt",
          "outcome": "ROLLED_BACK",
          "expectedPostVersionHash": "2222...64hex",
          "actualCurrentVersionHash": "2222...64hex",
          "restoredVersionHash": "1111...64hex",
          "detail": "已通过受保护提交恢复至写前快照版本"
        }
      ],
      "uncoveredNotices": [
        {
          "source": "SHELL_TOOL",
          "toolCallId": "call_shell_01",
          "summary": "本次运行曾执行 shell 工具，其产生的文件改动归属未确认，未被自动回退",
          "attribution": "UNCONFIRMED"
        }
      ]
    },
    "timestamp": "2026-12-03T10:17:00Z",
    "traceId": "9af12c34..."
  }
  ```

---

## 3. 任务隔离工作区端点（`TaskWorkspaceApiController`）

### 3.1 创建或绑定任务工作区：`POST /api/v1/workspaces/tasks/{workspaceId}`

- **路径参数**：`workspaceId` 必须匹配 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`（非法返回 `400 Bad Request`）。
- **请求体**：
  ```json
  {
    "workOrderId": "wo_01j...",
    "runId": "run_01j...",
    "sessionId": "web:user-a:coder",
    "type": "DIRECTORY",
    "sourceRepoPath": null,
    "baseRef": null
  }
  ```
  - 当 `type = "GIT_WORKTREE"` 时，`sourceRepoPath` 必填且须在 `WhitelistSandbox` 白名单内且为合法本地 Git 仓库，且服务端 `sableos.filechange.git-worktree.enabled=true`；未启用或非 Git 仓库时返回 `400 Bad Request`（明确告知启用条件）。
- **响应 `200 OK`**（已存在同 `workspaceId` 且参数一致时幂等返回；若 `workspaceId` 已被其他活动配置占用返回 `409 Conflict`）：
  ```json
  {
    "code": 200,
    "message": "ok",
    "data": {
      "workspaceId": "task-alpha",
      "workOrderId": "wo_01j...",
      "runId": "run_01j...",
      "sessionId": "web:user-a:coder",
      "ownerPrincipalId": "user-a",
      "type": "DIRECTORY",
      "rootPath": "/data/.sableos/workspaces/task-alpha",
      "sourceRepoPath": null,
      "baseRef": null,
      "branchName": null,
      "status": "ACTIVE",
      "createdAt": "2026-12-03T10:10:00Z",
      "updatedAt": "2026-12-03T10:10:00Z",
      "cleanedAt": null
    },
    "timestamp": "2026-12-03T10:10:00Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

### 3.2 查询任务工作区状态：`GET /api/v1/workspaces/tasks/{workspaceId}`

- **响应 `200 OK`**：返回同上 `TaskWorkspaceView` 结构；不存在返回 `404 Not Found`。

### 3.3 核对并清理任务工作区：`DELETE /api/v1/workspaces/tasks/{workspaceId}?force=false`

- **查询参数**：`force`（布尔，默认 `false`）。
- **安全清理判定**：
  - 存在其他运行/工单的活动引用 → **`409 Conflict`**（`data` 含 `activeReferenceIds`，零删除；即使 `force=true` 亦拒绝打断运行中的活动引用）。
  - 存在未提交改动/未合入提交且 `force=false` → **`409 Conflict`**（`data` 含 `uncommittedFiles` 与 `unmergedCommitCount`，零删除）：
    ```json
    {
      "code": 409,
      "message": "任务工作区存在未提交改动，已阻止清理；请先提交/备份或显式传 force=true 确认清理",
      "data": {
        "workspaceId": "task-alpha",
        "status": "ACTIVE",
        "cleaned": false,
        "activeReferenceIds": [],
        "uncommittedFiles": ["M src/Main.java", "?? draft.txt"],
        "unmergedCommitCount": 1,
        "detail": "UNCOMMITTED_CHANGES_EXIST"
      },
      "timestamp": "2026-12-03T10:20:00Z",
      "traceId": "7bc89..."
    }
    ```
  - 核查通过（无引用且无未提交改动，或无引用且显式 `force=true`）→ **`200 OK`**，`status = "CLEANED"`，`cleaned = true`。

---

## 4. 与 022 审批系统的目标版本绑定格式

当配置要求文件写操作经 022 审批时，`FileTargetVersionResolver` 向 022 `RunInteraction` 写入结构化绑定字段：

```json
{
  "toolName": "edit_file",
  "requestedPath": "config/app.yaml",
  "resolvedRealPath": "/workspace/tasks/ws-1/config/app.yaml",
  "preVersionHash": "a1b2c3d4...64hex",
  "diffSha256": "f0e1d2c3...64hex",
  "targetVersionToken": "file:/workspace/tasks/ws-1/config/app.yaml@a1b2c3d4...64hex#f0e1d2c3...64hex",
  "diffPreview": "--- a/config/app.yaml\n+++ b/config/app.yaml\n@@ -3,1 +3,1 @@\n-timeout: 10s\n+timeout: 30s\n",
  "redacted": false
}
```

**审批恢复后的锁内验签规则（FR-004 & TC-025-03 / TC-025-05）**：
1. 新建文件 `preVersionHash` 恒为 `"ABSENT"`。
2. 批准后执行进入 `ProtectedFileCommitter` 临界区锁，复核以下四项全部成立才允许写入：
   - 实盘 `NOFOLLOW_LINKS` + 祖先 `toRealPath()` 等于 `approvedRealPath`；
   - 实盘当前文件哈希等于 `approvedPreVersionHash`；
   - 按最新内容重算的 `diffSha256` 等于 `approvedDiffSha256`；
   - 当前 `Sandbox.enforce(FILE_WRITE, ...)` 与 021 `ToolAuthorizationService` 均仍为 `ALLOW`。
3. 任一项不符 → 立即抛 `ApprovalTargetMismatchException`，零写入，通知 022 原批准失效并按需重新发起针对新实际目标版本的审批。

---

## 5. `GlobalExceptionHandler` 新增映射

| 异常 | HTTP 状态码 | 响应 `message` 约定 |
| --- | --- | --- |
| `FileVersionConflictException` | `409 Conflict` | 说明目标版本已变化或新建路径已存在，要求重新读取（不含敏感内容） |
| `UnprotectedFilesystemException` | `409 Conflict` | 说明目标所在文件系统/共享目录无法提供受并发保护的提交，建议切换受保护工作区 |
| `ApprovalTargetMismatchException` | `409 Conflict` | 说明已批准目标路径、基准版本或变更摘要已变化，原批准失效 |
| `WorkspaceCleanupBlockedException` | `409 Conflict` | 返回明确阻断原因（`ACTIVE_REFERENCES_EXIST` / `UNCOMMITTED_CHANGES_EXIST`）及清单 |
| `TaskWorkspaceBoundaryException` | `403 Forbidden` | 说明目标路径超出当前获准的任务工作区边界 |

---

## 6. 配置属性契约（`sableos.filechange.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `sableos.filechange.interactive-write-requires-read` | `boolean` | `true` | 交互模式下 `write_file` 覆写存量文件是否要求先经 `read_file` 记录版本 |
| `sableos.filechange.unattended-overwrite-paths` | `List<String>` | `[]` | 允许无人值守按旧约定直接覆盖生成的 glob 路径白名单（如 `reports/**/*.md`）；定时入口默认继承无人值守覆盖约定 |
| `sableos.filechange.version-checked-generated-paths` | `List<String>` | `[]` | 部署者显式启用版本校验的生成路径 glob 列表（**优先级高于**无人值守覆盖，命中则强制验版本，对应 FR-003） |
| `sableos.filechange.unprotected-paths` | `List<String>` | `[]` | 部署者显式标记为「不受保护共享目录」的路径前缀，命中即 `UNPROTECTED` 拒绝写入 |
| `sableos.filechange.extra-trusted-fs-types` | `List<String>` | `[]` | 可选追加信任的本地文件系统类型名（如受控容器内的本地 `overlay`） |
| `sableos.filechange.max-snapshot-bytes` | `long` | `10485760` (10 MB) | 单文件写前快照体积上限；超过后按 `oversized-snapshot-behavior` 处置 |
| `sableos.filechange.oversized-snapshot-behavior` | `enum` | `SKIP_SNAPSHOT_NON_ROLLBACKABLE` | `SKIP_SNAPSHOT_NON_ROLLBACKABLE` 或 `REJECT_WRITE` |
| `sableos.filechange.max-diff-preview-bytes` | `int` | `8192` | 入库与 022 审批展示的脱敏 diff 预览最大字节数 |
| `sableos.filechange.max-tracked-versions-per-session` | `int` | `1024` | 单会话 `FileVersionTracker` 最大缓存条目数 |
| `sableos.filechange.approval-required-tools` | `List<String>` | `[]` | 需强制经过 022 审批的文件工具名列表（如 `["write_file","edit_file","multi_edit"]`） |
| `sableos.filechange.workspaces-root` | `String` | `${workspace.root:.sableos}/workspaces` | 隔离任务目录根目录（必须在 `WhitelistSandbox` 白名单策略覆盖范围内或由管理员显式放行） |
| `sableos.filechange.snapshots-root` | `String` | `${workspace.root:.sableos}/snapshots` | 写前快照存储根目录（纳入 034 `TASK_SNAPSHOT` 管理） |
| `sableos.filechange.locks-root` | `String` | `${workspace.root:.sableos}/locks` | 跨进程 `FileChannel.lock()` 锁文件根目录（不污染业务仓库目录） |
| `sableos.filechange.git-worktree.enabled` | `boolean` | `false` | 条件启用 Git worktree 隔离工作区开关（仅在本地 Git 仓库且本机具备 `git` 可执行文件时生效） |
| `sableos.filechange.git-worktree.command-timeout` | `Duration` | `30s` | Git worktree 创建/状态检查/清理命令超时上限 |
| `sableos.filechange.git-worktree.branch-prefix` | `String` | `sableos/task-` | 自动创建的工作树分支名前缀 |
