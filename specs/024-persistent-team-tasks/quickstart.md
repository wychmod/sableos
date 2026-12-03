# Quickstart & Verification Guide: 任务清单与团队协作（024-persistent-team-tasks）

> 本手册将 `spec.md` 中全部 4 条必验验收用例（`TC-024-01` ~ `TC-024-04`）与 H2 跨功能回归映射到具体可执行场景、夹具配置与 Maven 验证命令，供实现期联调与 H5/H6 验收留证直接执行。

## 1. 环境与前置配置

1. **JDK / 构建环境**：JDK 21（`java -version` 为 21.x），仓库根 `D:\idea\sableos`。
2. **隔离测试数据库**：所有自动化验收使用 `@TempDir` 下的独立临时 SQLite 文件（`jdbc:sqlite:<tempDir>/sableos-024.db`），启动时由 Flyway 自动执行 `V1` ~ `V13`（含 `V13__todos_and_team_tasks.sql`），禁用 `ddl-auto`。
3. **测试身份与范围授权夹具**（复用 018 `sableos.security.tokens.*` 与 024 `sableos.tasks.scopes.*`）：

```yaml
sableos:
  security:
    mode: enforced
    tokens:
      token-lead-a:
        id: member-a
        type: USER
        roles: [USER]
      token-viewer-b:
        id: member-b
        type: USER
        roles: [USER]
      token-outsider-c:
        id: member-c
        type: USER
        roles: [USER]
      token-worker-d:
        id: member-d
        type: USER
        roles: [USER]
  tasks:
    scopes:
      wo_test_01:
        members:
          member-a: LEAD
          member-b: VIEWER
          member-d: MEMBER
```

> 说明：成员 `member-c` 未加入 `wo_test_01`；无 `Authorization` 头的请求解析为 `Principal.ANONYMOUS`。

---

## 2. 验收用例验证剧本（1-to-1 对应 `spec.md`）

### TC-024-01 · 会话清单持久化、隔离、清空与归档回看（FR-001 / FR-002 / SC-001）

- **目标**：验证旧 `todo_write` 写入落库于 `session_todos`，进程重启后按会话完整恢复，空列表清空只影响当前会话，会话软归档（017）后清单仍可按权读取。
- **执行步骤**：
  1. 在临时 SQLite 库启动实例 #1，创建会话 `sess-a` 与 `sess-b`（归属 `member-a`，`visibility=protected`）。
  2. 以原 `todo_write` 工具协议分别写入：
     - `sess-a`：`[{"content":"A1 读规格","status":"completed"},{"content":"A2 写迁移","status":"in_progress","activeForm":"正在写迁移"}]`
     - `sess-b`：`[{"content":"B1 核对配置","status":"pending"}]`
     - 断言工具返回格式仍为 `[x] 已完成 A1 读规格\n[~] 进行中 A2 写迁移（正在写迁移）\n已完成 1/2`。
  3. **模拟进程重启**：关闭实例 #1 的 Spring `ConfigurableApplicationContext`，使用**同一临时 SQLite 文件路径**启动实例 #2（确保无进程内内存缓存残留）。
  4. 调用 `GET /api/v1/sessions/{sess-a}/todos` 与 `GET /api/v1/sessions/{sess-b}/todos`（携带 `Bearer token-lead-a`）：
     - 断言两份清单与重启前逐项一致且互不串扰。
  5. 对 `sess-a` 以旧 `todo_write` 提交空列表 `[]`：
     - 断言返回 `已完成 0/0`；再查 `sess-a` 清单为空，同时 `sess-b` 清单仍含 `B1 核对配置`。
  6. 调用 `DELETE /api/v1/sessions/{sess-b}` 软归档 `sess-b`（017），随后以原 `sess-b` 标识调用 `GET /api/v1/sessions/{sess-b}/todos`：
     - 携带 `Bearer token-lead-a` → 返回 `200 OK`，`sessionStatus = "archived"`，清单仍含 `B1 核对配置`；
     - 无凭证 → 返回 `401`；携带 `Bearer token-outsider-c` → 返回 `403`。

### TC-024-02 · 依赖阻断、判环、身份与范围授权（FR-003 / FR-004 / SC-002）

- **目标**：验证未满足前置启动拦截、DFS 成环拒绝、四类调用方权限矩阵（`LEAD` / `VIEWER` / 非成员 / 未认证），以及前置完成后合法领取且 `taskId` 稳定。
- **执行步骤**：
  1. 以 `member-a`（`LEAD`）在 `wo_test_01` 创建 `T1`（无依赖）与 `T2`（`dependsOnTaskIds: [T1]`），记录各自稳定的 `taskId` 与 `version=1`。
  2. **提前启动拦截**：以 `member-d`（`MEMBER`）调用 `POST /api/v1/tasks/{T2}/claim`（`expectedVersion=1, startImmediately=true`）：
     - 断言返回 `409 Conflict`（5 字段 `ApiResponse`），`message` 点名未完成前置 `T1` 及状态 `PENDING`；`T2` 状态仍为 `PENDING`、`version` 仍为 `1`。
  3. **成环拦截**：以 `member-a` 调用 `PATCH /api/v1/tasks/{T1}`（`expectedVersion=1, dependsOnTaskIds: [T2]`）：
     - 断言返回 `409 Conflict`，`message` 明确指出循环依赖路径（`T1 -> T2 -> T1`）；`T1` 依赖保持空、`version` 仍为 `1`。
  4. **权限矩阵拦截**：
     - `member-b`（`VIEWER`）尝试 `PATCH /api/v1/tasks/{T1}` 或 `POST /api/v1/tasks/{T1}/claim` → 断言返回 `403 Forbidden`；
     - `member-c`（非成员）尝试 `GET /api/v1/tasks/{T1}`、`GET /api/v1/scopes/wo_test_01/tasks`、`PATCH /api/v1/tasks/{T1}` → 全部返回 `403 Forbidden`，响应体不含任务标题或描述；
     - 未认证调用方（无头或伪造裸 `X-User-Id: member-a`）尝试查询或更新 → 全部返回 `401 Unauthorized`。
  5. **前置完成后合法领取**：
     - `member-a` 将 `T1` 领取并推进 `IN_PROGRESS` → `COMPLETED`；
     - `member-d`（`MEMBER`）再次调用 `POST /api/v1/tasks/{T2}/claim`（`If-Match: "1"`, `startImmediately=true`）：
     - 断言返回 `200 OK`，`T2.taskId` 保持不变、`status = "IN_PROGRESS"`、`assigneePrincipalId = "member-d"`、`version = 2`、响应头 `ETag: "2"`。

### TC-024-03 · 并发更新与来源隔离（FR-005 / SC-002）

- **目标**：验证不同共享任务并发修改全部保留、同一共享任务基于同旧版本并发修改必有一方获明确 `409` 冲突、且 `todo_write` 全量覆盖/清空不触碰任何共享任务。
- **执行步骤**：
  1. 在 `wo_test_01` 准备两项无前置阻塞的共享任务 `T1`（`version=1`）和 `T2`（`version=1`），并在会话 `sess-a` 准备一份会话清单。
  2. **不同任务并发写**：使用 2 条虚拟线程 + `CountDownLatch` 同时分别 `PATCH` 更新 `T1`（`expectedVersion=1`）与 `T2`（`expectedVersion=1`）：
     - 断言两条请求均返回 `200 OK`，`T1` 与 `T2` 均升至 `version=2` 且各自修改内容均持久化保留（零丢写）。
  3. **同任务同版本竞争**：读取 `T1` 当前快照（`version=2`），使用 2 条虚拟线程 + `CountDownLatch` 基于同一 `expectedVersion=2` 并发提交两次不同内容且不同（或无）`Idempotency-Key` 的 `PATCH`：
     - 断言**恰好 1 条成功**（`200 OK`，`version=3`），**恰好 1 条失败**返回 `409 Conflict`（`message` 明确说明期望版本 `2` 与当前版本 `3`，响应头附最新 `ETag: "3"`）；
     - 失败方读取最新 `ETag: "3"` 后重新提交 `expectedVersion=3` → 断言成功升至 `version=4`。
  4. **来源严格隔离**：在同一会话 `sess-a` 调用 `todo_write` 写入新列表、再传空列表 `[]` 清空：
     - 断言 `sess-a` 的 `session_todos` 已清空，而 `team_tasks` 中的 `T1`（`version=4`）与 `T2`（`version=2`）状态、标题、负责人与审计条数完全未发生任何变化。

### TC-024-04 · 工单对账与幂等重试（FR-003 / FR-006 / SC-002）

- **目标**：验证对账视图完整呈现负责人、进度、阻塞原因、关联 023 工单与 018 子运行、真实操作人与时间戳，且带同一 `Idempotency-Key` 重试原更新不产生重复状态变化或重复审计。
- **执行步骤**：
  1. 准备一条 023 工单 `wo_test_01` 及关联的 018 子运行 `run_child_01`（终态 `COMPLETED`），以及带前置阻塞依赖的两项任务 `T1`、`T2`。
  2. 以 `member-a` 分派 `T1` 给 `member-d` 并关联 `childRunId = run_child_01`；以 `member-d` 携带 `Idempotency-Key: idem-t1-complete` 将 `T1` 推进至 `COMPLETED`（`expectedVersion=2` → `version=3`）。
  3. **幂等重试**：使用完全相同的 `Idempotency-Key: idem-t1-complete`、`expectedVersion=2` 与相同请求体再次发送 `PATCH /api/v1/tasks/{T1}`：
     - 断言返回 `200 OK` 且 `X-Idempotent-Replay: true`、`version` 仍为 `3`、`team_task_audit` 未新增重复记录；
     - 若复用 `idem-t1-complete` 但篡改请求字段（如改标题）→ 断言返回 `409 Conflict`。
  4. **失权后追溯校验**：将 `member-d` 从 `wo_test_01` 范围移除，确认 `member-d` 再次请求被 `403` 拒绝；随后由 `member-a` 调用 `GET /api/v1/scopes/wo_test_01/tasks/reconcile`：
     - 断言响应包含 `workOrder`（关联工单摘要）、`T1` 的 `childRun`（`run_child_01` 与终态 `COMPLETED`）、`T2` 的依赖与阻塞原因、每条重要变更的真实 `actorPrincipalId`（`member-a` / `member-d`）与单调递增时间戳，且 `member-d` 的历史审计完整保留。

---

## 3. 自动化测试与质量门禁命令

### 3.1 定向单元测试（开发期快速反馈）

```powershell
# 1. Core 领域与 DAG 判环/服务单测
mvn -B -pl sableos-core -Dtest="TeamTaskDagValidatorTest,TeamTaskServiceTest" test

# 2. Storage Flyway V13 与 SQLite 持久化/并发 CAS 单测
mvn -B -pl sableos-storage -Dtest="JpaSessionTodoStoreTest,JpaTeamTaskStoreTest" test

# 3. Tool 回归（含既有 TodoToolsTest 与沙箱红线 ToolSandboxWiringTest）
mvn -B -pl sableos-tool -Dtest="TodoToolsTest,TeamTaskToolsTest,ToolSandboxWiringTest" test

# 4. Web 控制器、401/403/404/409 与 5 字段信封单测
mvn -B -pl sableos-web -Dtest="SessionTodoApiControllerTest,TeamTaskApiControllerTest" test
```

### 3.2 跨功能回归与架构红线（H2 / H4）

```powershell
# 架构红线（core 零反向依赖、模块切片无环、禁 JUL）+ 017 会话归档 + 定时任务回归
mvn -B -pl sableos-boot -Dtest="ArchitectureTest" test
```

### 3.3 必验集成测试（`@Tag("integration")`，对应 H5）

```powershell
# 显式解除默认 integration 排除，实跑临时 SQLite 端到端 TC-024-01 ~ TC-024-04
mvn -B -pl sableos-boot -am "-DexcludedGroups=" "-Dgroups=integration" -Dtest="PersistentTeamTasksIntegrationTest" test
```

### 3.4 全量工程质量门禁（H5 提交前必绿）

```powershell
# 格式化（如需）
mvn spotless:apply

# 四层质量门槛：Spotless + P3C(PMD 6.55) + Checkstyle + SpotBugs/FindSecBugs + 全量单测
mvn -B clean verify
```

> 验收留证提醒（H6）：实跑通过后，在 `specs/024-persistent-team-tasks/acceptance-report.md` 登记每条 `TC-024-01` ~ `TC-024-04` 的测试类/方法、实际执行的 Maven 命令、Surefire 报告实跑数（含 `integration` 实跑计数）、H2 回归（017 归档与隔离、023 工单、既有 `TodoToolsTest`、定时记录）与 CI/OWASP Dependency-Check 结果。
