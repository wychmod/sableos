# Quickstart & Verification Guide: 文件编辑保护、预览与回退（`025-safe-file-changes`）

> 本指南将 `spec.md` 中的全部 5 个必验用例（`TC-025-01` ~ `TC-025-05`）映射为可自动运行且结果可判定的测试夹具、端到端检查流程与 Maven 验证命令，满足 H0–H6 验收门禁。

---

## 1. 环境前置与基线门禁

- JDK 21（`java -version` 为 `21.x`）+ Maven 3.9+
- Windows（NTFS）或 Linux / macOS（ext4 / xfs / btrfs / apfs / tmpfs）本地工作目录
- 条件式 Git worktree 验收需本机 PATH 存在 `git`（`git --version`）；若未开启 `sableos.filechange.git-worktree.enabled=true`，则验收隔离目录模式并在 `acceptance-report.md` 记录条件适用结论。

---

## 2. 必验用例逐项验证映射（`TC-025-01` ~ `TC-025-05`）

### `TC-025-01` · 并发改动与批量替换（FR-001、FR-002、SC-001）

- **自动化测试落点**：
  - `sableos-tool/src/test/java/com/sableos/tool/builtin/FileToolsProtectionTest.java`
  - `sableos-core/src/test/java/com/sableos/core/filechange/ProtectedFileCommitterConcurrencyTest.java`
- **夹具与步骤**：
  1. 在 `@TempDir`（已加入 `WhitelistSandbox`）创建临时文件 `target.txt`，写入 `v1 = "alpha\nbeta\ngamma\n"`。
  2. 会话 `S1` 调用 `read_file("target.txt")`，验证 `FileVersionTracker` 记录 `v1` 的 `sha256`、`sizeBytes`、`resolvedRealPath`。
  3. 外部写入（独立线程/进程）将 `target.txt` 覆写为 `v2 = "alpha\nbeta-external\ngamma\n"`。
  4. 会话 `S1` 基于旧读版本调用 `edit_file("target.txt", "alpha", "ALPHA")` → **断言**：抛出 `FileVersionConflictException`（提示重新读取），文件实盘仍为 `v2`，`file_change_records` 无新增成功记录。
  5. 会话 `S1` 重新调用 `read_file("target.txt")` 刷新追踪版本至 `v2`。
  6. 调用 `multi_edit` 包含两条替换：`[("alpha" -> "ALPHA"), ("NOT_FOUND" -> "X")]` → **断言**：抛出 `IllegalArgumentException`（第 2 条未命中），文件实盘**仍完整为 `v2`**（零部分写入、零临时文件残留、零变更记录）。
  7. 调用 `multi_edit` 包含两条合法替换：`[("alpha" -> "ALPHA"), ("gamma" -> "GAMMA")]` → **断言**：返回成功，文件实盘同时生效为 `"ALPHA\nbeta-external\nGAMMA\n"`，`file_change_records` 记入 1 条 `CONFIRMED` 记录且前后版本准确。

### `TC-025-02` · 创建、报表覆盖与路径变化（FR-001、FR-003、SC-001）

- **自动化测试落点**：
  - `sableos-tool/src/test/java/com/sableos/tool/builtin/FileToolsProtectionTest.java`
- **夹具与步骤**：
  1. **默认新建文件**：对白名单内尚不存在的 `new-note.txt` 调用 `write_file` → **断言**：创建成功，`operationType=CREATE`，`preExists=false`。
  2. **既有无人值守日报覆盖**：在 `entryPoint = "schedule"`（或路径命中 `unattended-overwrite-paths`）下，未先 `read_file` 直接对已存在的 `reports/daily.md` 调用 `write_file` → **断言**：按既有约定覆盖成功，写入新内容并落 `file_change_records` 审计。
  3. **显式启用生成路径版本检查**：将 `reports/daily.md` 加入 `sableos.filechange.version-checked-generated-paths`，读取 `v1` 后由外部改写为 `v2`，再由定时任务提交基于 `v1` 的 `write_file` → **断言**：抛出 `FileVersionConflictException`，原 `v2` 内容未被覆盖。
  4. **软链接提交前越界重定向**：在白名单目录内创建符号链接 `link.txt -> <whitelist>/safe.txt`，通过预校验后，在 `CommitStageHook.afterPrecheckBeforeLock` 中将 `link.txt` 重指为 `<outside>/secret.txt`（白名单外），恢复提交 → **断言**：锁内 `NOFOLLOW_LINKS` + 实路径解析 + `Sandbox.enforce` 抛出 `SandboxViolationException`，`<outside>/secret.txt` 写入次数为 **0**（内容与存在状态完全未变）。

### `TC-025-03` · 审批版本、预览及回退（FR-004、FR-005、SC-002）

- **自动化测试落点**：
  - `sableos-core/src/test/java/com/sableos/core/filechange/FileRollbackServiceTest.java`
  - `sableos-web/src/test/java/com/sableos/web/api/FileChangeApiControllerTest.java`
- **夹具与步骤**：
  1. **022 审批绑定与篡改阻断**：
     - 对 `F1.txt` 发起需 022 审批的 `edit_file`，记录审批展示的 `resolvedRealPath`、`preVersionHash`、`diffSha256`、`targetVersionToken`。
     - 用例 A（批准后目标变化）：批准通过后、提交前外部修改 `F1.txt`（或改目标路径），恢复执行 → **断言**：锁内验签抛出 `ApprovalTargetMismatchException`，零写入，要求重审或拒绝。
     - 用例 B（批准后无变化）：正常批准并提交 `F1.txt` 与 `F2.txt` 两次编辑；同 `runId` 下另记录一次 `shell` 工具调用产生的外部改动 `F3.txt`。
  2. **受权预览核对**：
     - 未认证请求 `GET /api/v1/runs/{runId}/file-changes/preview` → `401`；非归属用户 → `403`。
     - 归属主体调用预览 → **断言**：返回 `F1.txt` 与 `F2.txt` 的路径、`preVersionHash`、`postVersionHash` 与 `file_change_records` / 022 审批记录完全一致；`uncoveredNotices` 明确包含 `SHELL_TOOL` 未确认提示。
  3. **用户后改 F2 后执行回退**：
     - 外部模拟用户编辑 `F2.txt` 为 `user-edit-v3`。
     - 归属主体调用 `POST /api/v1/runs/{runId}/file-changes/rollback` → **断言**：
       - `F1.txt` 恢复为写前原内容（`outcome = ROLLED_BACK`）；
       - `F2.txt` 保留 `user-edit-v3` 未被覆盖（`outcome = CONFLICT_PRESERVED`，`actualCurrentVersionHash == sha256(user-edit-v3)`）；
       - `F3.txt` / Shell 变更标为未覆盖且未被触碰；
       - `file_change_records` 与 `tool_invocations`（`tool_name = "file_rollback"`）均留存可查审计记录。

### `TC-025-04` · 任务目录及含改动的清理（FR-006、SC-003）

- **自动化测试落点**：
  - `sableos-core/src/test/java/com/sableos/core/filechange/TaskWorkspaceServiceTest.java`
  - `sableos-web/src/test/java/com/sableos/web/api/TaskWorkspaceApiControllerTest.java`
- **夹具与步骤**：
  1. **双任务独立目录隔离**：
     - 创建两个任务工作区 `ws-task-a` 与 `ws-task-b`，均写入同名相对路径 `README.md`（内容分别为 `"from-A"` 与 `"from-B"`）。
     - 并发执行两个虚拟线程任务（各自通过 `TaskWorkspaceContext.open(...)` + `RuntimeContextSnapshot` 绑定上下文）：
       - **断言**：两份 `README.md` 分别落入各自获准目录，互不覆盖。
       - 在 `ws-task-a` 上下文内尝试读写 `ws-task-b/README.md`（相对 `../ws-task-b/README.md` 或绝对路径）→ **断言**：抛出 `TaskWorkspaceBoundaryException` / `SandboxViolationException`，`ws-task-b` 写入次数为 **0**。
  2. **含活动引用的清理阻断**：
     - 模拟另一活动运行 `run-other` 仍引用 `ws-task-a`，调用 `DELETE /api/v1/workspaces/tasks/ws-task-a`（含 `force=false` 与 `force=true`）→ **断言**：均返回 `409 Conflict`（`ACTIVE_REFERENCES_EXIST` 且列出 `run-other`），目录未被删除。
  3. **条件式 Git worktree 未提交改动清理保护**：
     - 开启 `sableos.filechange.git-worktree.enabled=true`，在 `@TempDir` 初始化临时 Git 仓库（`git init` + 初始 commit），创建 `GIT_WORKTREE` 类型工作区 `ws-git-1`。
     - 在 `ws-git-1` 内修改已跟踪文件形成未提交改动，调用 `DELETE /api/v1/workspaces/tasks/ws-git-1?force=false` → **断言**：返回 `409 Conflict`（`UNCOMMITTED_CHANGES_EXIST`，列出脏文件），工作树与改动完整保留。
     - 显式调用 `DELETE /api/v1/workspaces/tasks/ws-git-1?force=true` → **断言**：返回 `200 OK`（`status=CLEANED`），worktree 被干净移除且审计留痕。

### `TC-025-05` · 校验至提交间的竞争（FR-001、FR-004、FR-005、SC-001、SC-002）

- **自动化测试落点**：
  - `sableos-core/src/test/java/com/sableos/core/filechange/ProtectedFileCommitterConcurrencyTest.java`
- **夹具与步骤（三组必验）**：
  1. **门闩 1（`afterPrecheckBeforeLock` — 预校验后、进入临界区锁前）**：
     - **子场景 1a（版本竞争）**：线程 A 读取 `v1`（或完成 022 审批绑定 `v1`）后停在门闩 1；线程 B 将文件更新为 `v2`；放行线程 A 执行编辑或回退 → **断言**：线程 A 锁内复核发现版本漂移，抛出 `FileVersionConflictException` / `ApprovalTargetMismatchException`，文件保持 `v2`，零覆盖。
     - **子场景 1b（软链目标切换）**：线程 A 预校验通过后停在门闩 1；竞争者将软链改指白名单外路径（或另一文件）；放行线程 A → **断言**：锁内实路径重解析 + 二次 `Sandbox.enforce` 拒绝，白名单外零写入，022 审批须按新实际目标重审。
  2. **门闩 2（`afterFinalCheckBeforeCommit` — 临界区锁已持有、最终复核通过后、物理落盘前）**：
     - 线程 A 在锁内通过全部校验并停在门闩 2（此时 `ReentrantLock` + OS 锁均保持持有）。
     - 启动竞争线程 B（基于同一 `v1` 经 `ProtectedFileCommitter` 并发提交 `v-competitor`；Windows 平台另加非协同外部写句柄对照尝试写入）。
     - 等待固定观察窗口（如 150ms），**断言**：线程 B 处于阻塞状态，**无法在线程 A 物理提交前生效**（目标磁盘内容仍为 `v1`，线程 B 完成标志为 `false`）。
     - 放行门闩 2 使线程 A 完成原子提交 `v-A` 并释放锁 → **断言**：目标先变为 `v-A`；随后线程 B 醒来进入临界区，锁内读到 `v-A != v1` 被拒绝（`FileVersionConflictException`），最终磁盘内容确定为 `v-A`。
  3. **不受保护文件系统对照组**：
     - 注入 `FilesystemProtectionProbe` 返回 `CommitProtectionLevel.UNPROTECTED`（及配置 `sableos.filechange.unprotected-paths` 命中样本）。
     - 发起编辑与回退 → **断言**：直接抛出 `UnprotectedFilesystemException`（HTTP `409`），明确报告无法提供受并发保护提交并建议选择受保护工作区，写入次数为 **0**。

---

## 3. Maven 执行命令

> Windows PowerShell 5.1 请勿使用 `&&`，改用 `;` 并检查 `$LASTEXITCODE`。

### 3.1 定向单元测试（实现阶段快速回归）

```powershell
mvn -B -pl sableos-core,sableos-tool,sableos-storage,sableos-web test `
  -Dtest="ProtectedFileCommitterConcurrencyTest,FileRollbackServiceTest,TaskWorkspaceServiceTest,FileToolsTest,FileToolsProtectionTest,ToolSandboxWiringTest,FileChangeMigrationAndStoreTest,FileChangeApiControllerTest,TaskWorkspaceApiControllerTest"
```

### 3.2 架构与沙箱红线专检

```powershell
mvn -B -pl sableos-tool test -Dtest=ToolSandboxWiringTest ; if ($LASTEXITCODE -eq 0) { mvn -B -pl sableos-boot test -Dtest=ArchitectureTest }
```

### 3.3 全量门禁验收（H5 必跑）

```powershell
mvn spotless:apply
mvn -B clean verify
```

### 3.4 集成测试补充执行（H5 若有 `@Tag("integration")` 用例）

```powershell
mvn -B verify -DexcludedGroups= -Dgroups=integration -Dtest="*FileChange*IT,*TaskWorkspace*IT"
```

---

## 4. H0–H6 核对提示

- **H2 重点回归**：021 权限交集、022 审批绑定与状态机、023 独立任务工作区、既有 `FileToolsTest`（零破坏单参构造器与既有错误文案）。
- **H4 重点不变量**：`NOFOLLOW_LINKS` 实路径始终受 `WhitelistSandbox` 约束；`TaskWorkspace` 只收窄不放大沙箱；全程零 `synchronized` 包裹阻塞 I/O；`TaskWorkspaceContext` 走 `RuntimeContextSnapshot` 显式传播；预览、022 审批与回退均绑定确切版本与真实路径。
- **H6 留证**：所有测试命令、实跑计数、Git worktree 条件适用结论与 CI 结果在实现验收后汇总至同目录 `acceptance-report.md`。
