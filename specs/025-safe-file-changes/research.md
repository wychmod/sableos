# Research: 文件编辑保护、预览与回退（`025-safe-file-changes`）

> Phase 0 技术决策清单（`D-01`–`D-09`）。每条决策均明确「问题 → 决策（Decision）→ 理由（Rationale）→ 被否方案（Alternatives considered）」，直接消解并发竞争、跨平台文件系统语义、既有契约兼容、022 审批绑定与 034 快照清理耦合中的全部不确定性。

---

## D-01 `FileVersion` 表示与会话级读取追踪（`FileVersionTracker`）

- **问题**：如何在不引入外部依赖的前提下，准确识别「读取与写入之间文件被外部修改或替换」，同时兼容 `read_file(offset, limit)` 分页读取、Windows/POSIX 时间戳精度差异与连续多步编辑？
- **决策（Decision）**：
  1. 定义不可变值对象 `FileVersion`：
     - `resolvedRealPath`（规范真实路径，统一 `/` 逻辑展示与平台 `Path` 比较）
     - `exists`（布尔值；新建目标基线为 `exists = false`）
     - `sha256`（64 位小写十六进制全文件内容摘要；不存在时为 `null`）
     - `sizeBytes`（字节长度；不存在时为 `-1`）
     - `lastModifiedAt`（`Instant`，可空）
     - `fileKey`（`BasicFileAttributes.fileKey()` 字符串化，POSIX 为 `(dev,ino)`，NTFS 为卷+文件索引，不支持时为 `null`）
  2. **版本匹配判定**：`expected.matches(current)` 要求 `exists` 一致、规范真实路径一致；若存在，则**以 `sha256` 与 `sizeBytes` 相等作为权威内容一致判据**，并将 `fileKey` / `lastModifiedAt` 一并记录于审计与冲突诊断（若 `sha256` 变化，即使同一毫秒内改写且字节数相同也必定检出；若仅 `mtime` 抖动但字节未变不误伤，若 `fileKey` 变化则强制重新核对实路径与软链状态）。
  3. **会话级追踪器（`FileVersionTracker`）**：按 `sessionId` 分桶（`ConcurrentHashMap<String, LruVersionBucket>`，单会话上限默认 `1024` 条，防止长会话 OOM），键为规范真实路径。
     - `read_file` 即使带 `offset`/`limit` 分页，也在同一次读取中流式计算整文件 `FileVersion` 并登记到当前会话，确保基于任意已读片段发起 `edit_file`/`multi_edit` 时都有精确整文件基线。
     - 同一会话的 `write_file` / `edit_file` / `multi_edit` / `rollback` 成功提交后，自动将追踪器更新为本次 `postVersion`，保证 Agent 连续多轮编辑同一文件平滑推进（`v1 → v2 → v3`）而不被迫重复全量 `read_file`。
- **理由（Rationale）**：仅依赖 `mtime + size` 在 Windows/容器快速连续写入中存在同毫秒漏检风险（尤其 `TC-025-01` 与 `TC-025-05` 自动化测试都在毫秒级内完成外部修改）；流式 `DigestInputStream(SHA-256)` 零额外依赖、内存恒定（8 KB buffer），可 100% 检出任何字节级变化。
- **被否方案（Alternatives considered）**：
  - 仅用 `lastModifiedTime + size`：毫秒级并发编辑会漏检。
  - 在返回给模型的文本里拼接隐藏 token 要求模型回传：污染既有 `FileToolsTest` 输出格式且易被模型幻觉篡改；改由服务端按 `sessionId` 持有权威版本状态更安全且零破坏工具 schema。

---

## D-02 受并发保护的单操作提交协议（`ProtectedFileCommitter`）与支持文件系统边界

- **问题**：`FR-001` 与 `TC-025-05` 要求「最终沙箱校验、真实目标及文件版本核对与受保护提交形成同一个受并发保护的操作」，且必须在预校验后、提交前两处门闩验证竞态拦截，同时明确不受保护文件系统并拒绝提交。
- **决策（Decision）**：
  1. **支持文件系统探测（`FilesystemProtectionProbe` → `CommitProtectionLevel`）**：
     - 提交前按最近已存在祖先真实目录调用 `Files.getFileStore(dir).type()` 与锁能力探测：
       - Windows 本地 `NTFS` / `ReFS` → `FULL_LOCAL_MANDATORY`。
       - Linux / macOS 本地 `ext4` / `ext3` / `xfs` / `btrfs` / `zfs` / `tmpfs` / `apfs` / `hfs`（及显式允许的本地 `overlay`）→ `FULL_LOCAL_COOPERATIVE`。
       - 网络/分布式/FUSE 远端文件系统（`nfs` / `nfs4` / `cifs` / `smb*` / `webdav` / `fuse.sshfs` / `fuse.s3fs` / `fuse.gcsfuse` / `9p` / `vboxsf` / 未显式信任的 `virtiofs`）、锁探测异常或命中 `sableos.filechange.unprotected-paths` → `UNPROTECTED`。
     - `UNPROTECTED` 一律 **fail-closed 抛 `UnprotectedFilesystemException`**，零写入并提示切换至受保护的本地任务工作区。
  2. **双层互斥锁（JDK 21 虚拟线程安全，全程禁用 `synchronized`）**：
     - **进程内锁**：按规范路径加锁的引用计数 `ReentrantLock` 表（`ConcurrentHashMap<Path, RefCountedLock>`）。
     - **跨进程锁**：在 `<workspaceRoot>/.sableos/locks/<sha256(canonicalPath)>.lock` 上获取排他 `FileChannel.lock()`（放 `.sableos/locks/` 而非目标文件同目录，绝不污染业务仓库与 `git status`）。
     - **锁后重解析循环**（最多 3 次）：获取锁后以 `LinkOption.NOFOLLOW_LINKS` + 祖先 `toRealPath()` 复核当前真实路径；若请求路径是符号链接且在加锁瞬间被改指其他目标，则释放旧锁并针对新规范路径重新加锁复核，彻底关闭软链重指窗口。
  3. **临界区内原子步骤序列（严禁拆散）**：
     1. 最终实路径解析（含符号链接目标检测）。
     2. 最终边界校验：`PathBoundaryChecker.verifyWrite(requestedPath, resolvedRealPath)`（即刻重调 `Sandbox.enforce(FILE_WRITE, ...)` + 活动 `TaskWorkspace` 边界校验）。
     3. 最终版本核对：读取当前文件真实版本，核验 `VersionCheckMode`（`REQUIRE_VERSION_MATCH` / `MUST_NOT_EXIST` / `UNATTENDED_OVERWRITE`）与可选 `ApprovalBinding`（`approvedRealPath` + `approvedPreVersionHash` + `approvedDiffSha256`）。
     4. 写前快照捕获（D-06）与内容变换/匹配校验（D-03）。
     5. **测试门闩钩子位 2（`CommitStageHook.afterFinalCheckBeforeCommit`）**：此时所有锁均处于**已持有状态**，竞争写入无法插入。
     6. **平台物理提交**：
        - **POSIX（`FULL_LOCAL_COOPERATIVE`）**：同目录 `CREATE_NEW` 临时文件写入 → `FileChannel.force(true)` → 保留原文件 POSIX 权限 → `Files.move(tmp, realTarget, ATOMIC_MOVE, REPLACE_EXISTING)`；异常在 `finally` 清理临时文件。
        - **Windows（`FULL_LOCAL_MANDATORY`）**：
          - 存量文件：步骤 3 之前即以 `FileChannel.open(realTarget, READ, WRITE)` 打开目标并获取 Windows 内核**强制排他 `FileLock`**，直接从该已锁通道计算并核对 `FileVersion`（零句柄 TOCTOU），先写入同目录暂存校验文件验证编码与磁盘空间，再经同一已锁通道 `position(0)` → `write` → `truncate(len)` → `force(true)`，最后清理暂存文件并关闭释放锁。
          - 新建文件（`MUST_NOT_EXIST`）：用 `FileChannel.open(realTarget, CREATE_NEW, WRITE)` 内核原子建文件（若已并发创建则直接抛 `FileAlreadyExistsException` → 转为 `FileVersionConflictException`），持有排他锁写入并 `force(true)`。
     7. 计算 `postVersion`、落库 `FileChangeRecord`、更新 `FileVersionTracker`。
  4. **测试门闩位（服务 `TC-025-05`）**：提供 `CommitStageHook`（生产默认 `NO_OP`）：
     - `afterPrecheckBeforeLock(Path requestedPath)`：位于 `FileTools` 入口预校验 / 审批完成后、进入 `ProtectedFileCommitter` 加锁之前（Latch 1）。
     - `afterFinalCheckBeforeCommit(Path resolvedRealPath)`：位于临界区内最终校验全部通过后、物理落盘之前（Latch 2）。
- **理由（Rationale）**：兼顾 JDK 21 虚拟线程不钉住、POSIX 原子替换、Windows NTFS 不允许移动覆盖已打开句柄的现实约束、以及跨平台 CI 可确定性复现 `TC-025-05` 的双门闩验证。
- **被否方案（Alternatives considered）**：
  - 使用 `synchronized (path.intern())`：JDK 21 下在 `synchronized` 内做文件 I/O 会钉住虚拟线程载体线程，直接违背 `AGENTS.md` §5.2 硬约束。
  - Windows 上强行对打开文件执行 `Files.move(..., ATOMIC_MOVE)`：必抛 `AccessDeniedException`，在 Windows 环境不可运行。
  - 在目标文件旁放 `.lock` 文件：污染 Git 仓库，导致 `git status --porcelain` 误报未提交改动。

---

## D-03 `edit_file` 与 `multi_edit` 精确替换与全有或全无预校验（FR-002）

- **问题**：如何确保 `edit_file` 与 `multi_edit` 严格保持既有精确匹配、唯一性约束、顺序应用和 `MAX_EDITS = 50` 语义，同时在 `multi_edit` 任一步校验失败时保证「零部分写入、零临时产物残留、零变更记录」？
- **决策（Decision）**：
  1. `edit_file` 与 `multi_edit` 将「在内存校验并计算完整目标内容」封装为纯函数 `ContentTransform`，提交给 `ProtectedFileCommitter`。
  2. 在**进入物理写入之前**（既在审批预览阶段预计算 diff，也在临界区锁内基于最新实盘内容重跑或校验内容一致），顺序执行全部 edit（复用既有 `applyAll` / `applyOne` 逻辑与报错文案）。
  3. 任一步出现空 `oldString`、未找到匹配或未开启 `replaceAll` 的多处匹配，直接抛 `IllegalArgumentException`；此时尚未创建临时文件、未触发物理写、未写 `file_change_records`、未更新 `FileVersionTracker`，原文件字节保持一字不变。
  4. 全部步骤通过后，一次性将最终文本交由 D-02 的原子/句柄锁定提交落盘。
- **理由（Rationale）**：单次原子替换天然具备全有或全无特性，且完全复用既有 `FileTools` 匹配算法与错误信息，确保 `FileToolsTest` 全量回归零退化。
- **被否方案（Alternatives considered）**：
  - 逐条 edit 写盘失败再回滚：增加竞态窗口与中途损坏风险，违背 FR-002「全部匹配校验完成后才写入」。

---

## D-04 新建文件、无人值守覆盖兼容与显式版本检查选择（FR-003）

- **问题**：既要保护交互编辑不覆盖他人改动，又要不破坏「普通新建文件」「既有无人值守定时日报按路径覆盖生成报告」以及「既有 `FileToolsTest` 单元测试」的既有契约，还要允许部署者对生成路径显式开启版本检查。
- **决策（Decision）**：
  1. 按请求上下文与配置 `FileChangePolicy` 确定 `VersionCheckMode`（优先级从高到低）：
     - **规则 1（显式版本检查白名单优先）**：目标规范路径命中 `sableos.filechange.version-checked-generated-paths`（glob 列表）→ 强制 `REQUIRE_VERSION_MATCH`（即使是无人值守定时任务也必须校验已读版本，版本漂移即拒）。
     - **规则 2（存量文件交互编辑）**：`edit_file` / `multi_edit` 始终为 `REQUIRE_VERSION_MATCH`；交互运行（`entryPoint != "schedule"`）下对**已存在文件**的 `write_file` 默认为 `REQUIRE_VERSION_MATCH`（可配置 `interactive-write-requires-read=true`）。
     - **规则 3（无人值守覆盖兼容）**：`entryPoint == "schedule"` 或目标路径命中 `sableos.filechange.unattended-overwrite-paths` 的 `write_file` → `UNATTENDED_OVERWRITE`（跳过已读版本前置要求，直接以当前版本为 `preVersion` 做受保护原子覆盖，仍严格执行 `Sandbox.enforce` 与变更审计）。
     - **规则 4（默认新建文件）**：目标在预校验时不存在的 `write_file` → `MUST_NOT_EXIST`。锁内确认仍不存在才原子创建；若预校验与锁之间被并发创建，立即报 `FileVersionConflictException`（对应 Edge Case 1）。
  2. **既有单参构造器兼容**：保留 `public FileTools(Sandbox sandbox)` 供既有单测与无上下文工具直调使用——内部默认使用本地 `ProtectedFileCommitter` 与 `FileChangePolicy.standaloneCompat()`（若同会话曾调 `read_file` 则强制验版本；若未调用且无活动 `RunContext` 则兼容放行，确保既有 `FileToolsTest` 全部绿灯）。生产装配（`ToolConfiguration`）一律注入完整策略与追踪器。
- **理由（Rationale）**：在「默认安全」与「零破坏既有定时日报及既有测试」之间划出清晰、可配置、可追溯的边界，完全覆盖 `FR-003` 与 `TC-025-02`。
- **被否方案（Alternatives considered）**：
  - 对所有 `write_file` 一刀切要求先 `read_file`：直接破坏定时日报无人值守覆盖与新建文件契约。
  - 对 `write_file` 完全不做版本保护：交互模式下模型整文件覆写会覆盖同事编辑，违反 FR-001。

---

## D-05 变更预览、018 授权与 022 审批目标版本绑定（FR-004）

- **问题**：如何在 Web 端安全预览某次运行的文件变更与覆盖范围，并在开启 022 审批时将「批准决定」牢牢绑定到实际目标路径、基准文件版本与已展示变更，杜绝批准后被掉包？
- **决策（Decision）**：
  1. **受权预览（`FileRollbackService.preview(runId)`）**：
     - 入口必经 018 `AccessAuthorizer.requireRunAccess(principal, run, RunAction.READ)`（未认证 401，非归属/越权 403）。
     - 汇总该 `runId` 下全部 `file_change_records`，逐条给出 `changeId`、`toolName`、`requestedPath`、`resolvedRealPath`、`operationType`、`attribution`、`preVersion`、`postVersion`、脱敏有界 `unifiedDiff`、`rollbackStatus`，并实时探测磁盘当前版本是否仍匹配 `postVersionHash`（`rollbackEligible` 标记）。
     - 同步检查同 `runId` 的 `tool_invocations` 中是否存在 `shell` 或其他非 `FileTools` 写入工具调用；若有，在 `uncoveredNotices` 中明确列出 `UNCONFIRMED` 提示（如 `shell` 调用次数与工具调用 ID），诚实声明自动回退覆盖范围。
  2. **022 审批目标版本绑定（`FileTargetVersionResolver` 实现 022 `TargetVersionResolver`）**：
     - 当配置要求文件写入/编辑经过 022 审批（`sableos.filechange.approval-required-tools` 或策略命中）时，在预校验通过后生成结构化审批载荷：
       - `resolvedRealPath`（经 `NOFOLLOW_LINKS` + `toRealPath` 解析的实际目标）
       - `preVersionHash`（当前文件 SHA-256，新建文件固定为 `"ABSENT"`）
       - `diffSha256`（由 `UnifiedDiffGenerator` 对规范统一 diff 与目标字节计算的 SHA-256）
       - `targetVersionToken = "file:" + resolvedRealPath + "@" + preVersionHash + "#" + diffSha256`
       - `diffPreview`（经 018 `SensitiveDataSanitizer` 脱敏并截断至配置上限，默认 8 KB，绝不泄露凭据）
     - 审批通过并恢复执行时，将 `ApprovalBinding(interactionId, resolvedRealPath, preVersionHash, diffSha256)` 传入 `ProtectedFileCommitter`。
     - **在临界区锁内二次核对**：若此时 `currentRealPath != approvedRealPath`（软链重指）、或 `currentVersionHash != approvedPreVersionHash`（文件已被修改）、或重算 `diffSha256 != approvedDiffSha256`、或 `Sandbox.enforce` / 021 授权已撤销，一律抛 `ApprovalTargetMismatchException` 阻断写入（零写入），交由 022 发起重新审批或拒绝该动作。
- **理由（Rationale）**：把审批决定从易变的「入参字符串」升级为不可伪造的「实路径 + 基准版本 + 变更摘要」三元组，在锁内完成最终验签，彻底封死 `TC-025-03` 与 `TC-025-05` 的 TOCTOU 绕过面。
- **被否方案（Alternatives considered）**：
  - 仅绑定工具名与原始 `path` 入参：软链改指或文件内容变化后旧批准仍被误执行，违反 022 FR-005/FR-006 与 025 FR-004。

---

## D-06 写前快照捕获与 034 临时产物登记（`TASK_SNAPSHOT`）

- **问题**：回退需要准确还原写前字节，且快照文件不能无限膨胀，同时必须与 034 临时产物清理并发互斥，防止「清理刚删掉快照而回退拿到损坏或缺失文件」。
- **决策（Decision）**：
  1. `FileSnapshotManager` 在 `ProtectedFileCommitter` 锁内、物理写盘**之前**执行写前快照：
     - 若原文件存在且 `sizeBytes <= maxSnapshotBytes`（默认 10 MB）：以原子临时文件方式将原文件字节写入 `<workspaceRoot>/.sableos/snapshots/<runId>/<changeId>.snap`，校验写入字节 SHA-256 等于 `preVersion.sha256`。
     - 若原文件不存在（`CREATE`）：`snapshotPath = null`、`preExists = false`（回退动作是条件删除，无需字节快照）。
     - 若原文件超过 `maxSnapshotBytes`：按配置 `oversizedSnapshotBehavior`（默认 `SKIP_SNAPSHOT_NON_ROLLBACKABLE`，标记 `rollbackStatus = NOT_APPLICABLE` 并在预览明确说明超大文件不支持自动回退；可选 `REJECT_WRITE`）。
  2. **接入 034 `TemporaryArtifactRegistry`**：
     - 写前快照落盘后，通过核心接口 `TemporaryArtifactRegistry.register(...)`（若 034 尚未装配则降级为 `NoOpTemporaryArtifactRegistry`，保证 025 可独立测试与交付）登记一条 `ArtifactCategory.TASK_SNAPSHOT` 记录，关联 `runId`、`sessionId`、文件路径与字节数，将返回的 `artifactId` 写入 `file_change_records.snapshot_artifact_id`。
     - 回退读取快照前，调用 `TemporaryArtifactRegistry.acquireProtectedReference(snapshotArtifactId, rollbackRefId)`（并在 `finally` 释放）：
       - 若 034 清理已先取得 `CLAIMING_DELETE` 或快照状态已是 `DELETED`，立即返回 `RollbackStatus.SNAPSHOT_EXPIRED` 并给出明确过期提示，不执行盲写。
- **理由（Rationale）**：与 `cross-feature-baseline.md` 及 034 FR-003 严格对齐，既控制磁盘占用又保证高并发清理与回退之间零竞态撕裂。
- **被否方案（Alternatives considered）**：
  - 把文件全文大字段直接塞进 SQLite `file_change_records` 表：大文件会迅速撑爆单库 SQLite 且无法纳入 034 统一临时产物生命周期治理。

---

## D-07 确认归属回退语义（`FileRollbackService`）与审计闭环（FR-005）

- **问题**：用户希望撤回某次运行中 Agent 的误改，但绝对不能覆盖自己在那之后手工修改的文件，也不能误动 Shell 或外部进程改过的内容，且回退动作自身必须可追溯。
- **决策（Decision）**：
  1. **归属判定**：只有经 `FileTools` + `ProtectedFileCommitter` 成功落库、且 `attribution == CONFIRMED` 的 `file_change_records` 进入可回退候选集合；同一运行中检测到的 `shell` 调用或其他外部变动一律列为 `UNCONFIRMED` / `uncoveredNotices`，绝不自动恢复。
  2. **逆序逐条受保护回退**：默认按 `change_seq DESC` 逆序处理（支持同一运行内多次修改同一文件逐步退回至该运行前的原始状态，也支持通过 `changeIds` 精确选择单条）。
  3. **复用同一 `ProtectedFileCommitter`**：
     - 对每条候选记录，重新在临界区锁内执行：`NOFOLLOW_LINKS` 实路径解析 → `PathBoundaryChecker`（`Sandbox.enforce` + 任务目录边界）→ 核对当前磁盘版本 `currentVersion.sha256 == record.postVersionHash` 且 `currentRealPath == record.resolvedRealPath`。
     - **版本匹配**：
       - 原文件存在（`preExists == true`）：通过 034 获取快照保护引用，校验快照字节 SHA-256 == `preVersionHash`，使用与编辑**完全相同的受保护提交协议**恢复原文，状态更新为 `ROLLED_BACK`。
       - 原文件不存在（`preExists == false`，本次运行新建）：在锁内再次确认当前文件哈希匹配 `postVersionHash` 后执行受保护删除（`Files.delete`），状态更新为 `ROLLED_BACK`。
     - **版本不匹配（例如用户修改了 F2）**：零写入，保留用户当前内容，状态更新为 `ROLLBACK_CONFLICT`，记录 `expectedPostVersionHash`、`actualCurrentVersionHash` 与 `conflictReason = "FILE_MODIFIED_EXTERNALLY"`。
     - **沙箱撤销或软链越界**：零写入，状态更新为 `ROLLBACK_BLOCKED` 并记录拒绝原因。
  4. **双轨审计闭环**：
     - 更新 `file_change_records` 的回退字段（`rollback_status`、`rolled_back_by`、`rolled_back_at`、`rollback_trace_id`、`rollback_conflict_reason`）。
     - 同步写入 `tool_invocations`（`tool_name = "file_rollback"`、`run_id`、`trace_id`、`execution_mode = REAL` 或 `DENIED`，输入含 `changeId` / `resolvedRealPath` / `expectedPostVersionHash`，结果含实际执行动作与恢复后版本哈希），满足 FR-005「审计回退及其实际写入」。
- **理由（Rationale）**：回退与编辑共享同一把锁、同一套沙箱与版本校验代码，不存在「回退比编辑少一层保护」的漏洞；F1 成功恢复与 F2 保留用户改动并报冲突互不连坐（单文件独立提交、独立报告）。
- **被否方案（Alternatives considered）**：
  - 使用 `git checkout -- <file>` 直接回退：非 Git 目录不可用，且会把用户未提交的后续改动一并静默冲掉，直接违背 FR-005。
  - 遇到 F2 冲突就拒绝回退 F1：不符合 `TC-025-03`「F1 恢复，F2 的用户改动保留并报告冲突」的逐文件可恢复判定。

---

## D-08 隔离任务工作区（`TaskWorkspace`）与条件式 Git Worktree 生命周期（FR-006）

- **问题**：多研发任务并行或 023 委派子运行需要各自独立目录，避免同名文件互相践踏；若启用 Git worktree，如何在清理前可靠核对未提交改动及其他任务的引用？
- **决策（Decision）**：
  1. **两种工作区模式与触发条件**：
     - `TaskWorkspaceType.DIRECTORY`（默认恒可用）：在 `<workspaceRoot>/.sableos/workspaces/<workspaceId>/` 创建受控独立目录；`workspaceId` 遵循安全目录段正则 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`（复用 `AgentStore.isValidName` 同口径规则，绝无路径穿越）。
     - `TaskWorkspaceType.GIT_WORKTREE`（**条件启用**）：仅当 `sableos.filechange.git-worktree.enabled=true`、调用请求指定 `type=GIT_WORKTREE`（带 `sourceRepoPath` 与 `baseRef`）、`sourceRepoPath` 已在 `WhitelistSandbox` 白名单内且为合法 Git 仓库、且本机可运行 `git` 时启用。通过 `ProcessBuilder("git", "-C", repoRealPath, "worktree", "add", "-b", branchName, worktreeRealPath, baseRef)`（纯 argv，无 shell 解释，超时 30s）建立独立工作树。
  2. **工具边界强制收窄（绝不放大沙箱）**：
     - 任务执行期间通过 `TaskWorkspaceContext.open(workspace)` 绑定当前运行线程（并随 018 `RuntimeContextSnapshot` 传播至子线程/并行只读批次/023 委派运行）。
     - 当 `TaskWorkspaceContext.current()` 非空时：
       - `FileTools` 所有读写/列目录/搜索方法先将相对路径基于 `workspace.rootPath()` 解析，再核验真实路径**同时落在 `workspace.rootPath()` 与 `WhitelistSandbox` 允许根的交集内**；越出本任务目录（包括试图访问另一任务目录）一律抛 `TaskWorkspaceBoundaryException` / `SandboxViolationException`，写入次数为零。
       - `ShellTools` 在启动 `ProcessBuilder` 时设置 `.directory(workspace.rootPath().toFile())`，确保子进程默认工作目录落在获准任务目录内（并说明进程级 OS 隔离归属治理阶段）。
  3. **清理前双重核查（`TaskWorkspaceService.cleanup(workspaceId, force, principal)`）**：
     - 获取 per-workspace `ReentrantLock`：
     - **核查 1（活动引用）**：查询 `task_workspaces` 与活动运行/工单引用表（通过核心引用检查器 `WorkspaceReferenceChecker`，检查是否存在除清理方外仍处于非终态 `ACCEPTED`/`RUNNING`/`WAITING_INPUT` 的 `runId` 或 `workOrderId` 绑定到该 `workspaceId`）。若存在其他任务引用 → 拒绝清理（`409 Conflict`，`reason = ACTIVE_REFERENCES_EXIST`，列出引用 ID，**即使 `force=true` 默认也不允许打断其他运行中的活跃引用**，除非先取消引用运行）。
     - **核查 2（未提交改动）**：
       - `GIT_WORKTREE`：执行 `git -C <rootPath> status --porcelain` 检查未暂存/已暂存/未跟踪文件，以及 `git -C <rootPath> rev-list --count <baseRef>..HEAD` 检查未合入提交。
       - `DIRECTORY`：检查该 `workspaceId` 下是否存在未回退/未确认归档的 `file_change_records` 或目录非空变更标记。
       - 若存在未提交改动且 `force == false` → 拒绝清理（`409 Conflict`，`reason = UNCOMMITTED_CHANGES_EXIST`，返回改动文件列表与数量，零删除）。
       - 仅当无未提交改动，或调用方已确认并显式传入 `force == true`（经 018 授权）时，才执行清理（`git worktree remove [--force] <rootPath>` + 按策略清理临时分支 / 递归安全删除目录），并将状态更新为 `CLEANED` 落库审计。
- **理由（Rationale）**：满足 `FR-006`、`SC-003` 与 `TC-025-04`，并直接衔接 023 委派并行写入前置条件（「开放并行写入前须有受沙箱约束的任务工作区」）。
- **被否方案（Alternatives considered）**：
  - 将工作区动态注入全局 `WhitelistSandbox` 白名单：一旦某个任务目录被放进全局白名单，其他并发任务也能访问它，破坏双任务隔离！改为「任务根需位于父白名单根（如 `.sableos/workspaces`）下，再由 `TaskWorkspaceContext` 做单任务收窄交集」，天然隔离零越权。

---

## D-09 依赖倒置、`ToolSandboxWiringTest` 零豁免与上下文传播

- **问题**：`Sandbox` 接口在 `sableos-tool`，而 `ProtectedFileCommitter` 与 `FileRollbackService` 在 `sableos-core`；同时 `ToolSandboxWiringTest` 强制 `com.sableos.tool.builtin` 下每个 `@Tool` 方法首行必须是 `sandbox.enforce(...)`。
- **决策（Decision）**：
  1. 在 `com.sableos.core.filechange` 定义函数式接口 `PathBoundaryChecker { void verifyRead(Path requested, Path resolvedReal); void verifyWrite(Path requested, Path resolvedReal); }`。
  2. 在 `sableos-tool` 实现 `SandboxPathBoundaryChecker`：内部先调用 `sandbox.enforce(new SandboxAction(FILE_READ/FILE_WRITE, requested))` 与 `sandbox.enforce(new SandboxAction(..., resolvedReal))`，再校验 `TaskWorkspaceContext.current()` 边界。
  3. `FileTools` 全部 7 个 `@Tool` 方法（`read_file`、`write_file`、`list_dir`、`edit_file`、`multi_edit`、`grep`、`glob`）**第一条可执行语句继续保持 `sandbox.enforce(new SandboxAction(...))`**；随后才进入任务路径解析、版本追踪与 `ProtectedFileCommitter`（锁内再次调用 `PathBoundaryChecker` 完成二次沙箱核查）。由此 `ToolSandboxWiringTest` **零新增豁免**，`ArchitectureTest` 保持全绿。
  4. `TaskWorkspaceContext` 使用普通 `ThreadLocal<TaskWorkspace>`，纳入 018 `RuntimeContextSnapshot` 第 6 个槽位（向后兼容 5 参构造器），跨虚拟线程（021 并行只读工具、023 委派运行）显式传递并在 `finally` 恢复原值。
- **理由（Rationale）**：零破坏现有全部结构红线与架构测试，实现核心算法可脱离 Spring / Web 独立单测。
- **被否方案（Alternatives considered）**：
  - 把 `Sandbox` 从 `sableos-tool` 整体搬迁至 `sableos-core`：牵动全仓库既有测试与 008/020/024 契约类路径，改动面过大且无必要。
  - 在 `ToolSandboxWiringTest.EXEMPTIONS` 给 `FileTools` 加豁免：削弱既有安全门禁，不可接受。
