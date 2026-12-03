# 契约 · 产物登记、引用与清理

## 1. 内核接口

位置 `sableos-core/src/main/java/com/sableos/core/artifact/`。身份、作用域、来源实体及物理路径由可信服务解析。该端口供生产端调用。

```java
enum ArtifactCategory { TOOL_RESULT_CACHE, TASK_SNAPSHOT, PREFLIGHT_ARTIFACT }
enum ArtifactStatus { ACTIVE, CLAIMING_DELETE, DELETED, FAILED }
enum ArtifactAvailability { AVAILABLE, CLEANUP_IN_PROGRESS, EXPIRED, UNAVAILABLE }
enum ReferenceKind { ACTIVE_RUN, SESSION_USE, ROLLBACK, READ }

record PublishArtifact(
    ArtifactCategory category, String storageKey, String sourceRunId,
    String sourceObjectId, String sourceSessionId, Instant retainUntil) {}

record ArtifactReference(ReferenceKind kind, String referenceId, String ownerId) {}

interface ArtifactLease extends AutoCloseable {
  InputStream openStream() throws IOException;
  @Override void close();
}

record ArtifactAcquisition(ArtifactAvailability availability, ArtifactLease lease) {}

interface TemporaryArtifactRegistry {
  TemporaryArtifact register(PublishArtifact publishArtifact);
  ArtifactAvailability availability(String artifactId);
  ArtifactAcquisition acquire(String artifactId, ArtifactReference reference);
  ArtifactAvailability protect(String artifactId, ArtifactReference reference);
  void releaseProtection(String artifactId, ArtifactReference reference);
  boolean extendRetention(String artifactId, Instant retainUntil, String reasonCode);
}

interface ArtifactCleanupService {
  ArtifactPreview preview(ArtifactPreviewQuery query, Principal principal);
  CleanupRun submit(CleanupSelection selection, String idempotencyKey, Principal principal);
  Optional<CleanupRun> getRun(String cleanupRunId, Principal principal);
}
```

- `register` 仅接受登记生产端已发布的完整、不可变文件，校验类别、工作区、来源运行与唯一存储键，采集时间、大小及身份。先将文件可靠发布到受管路径，再在同一数据库事务内登记并挂接生产端引用，事务成功后才对外暴露 ID。失败的未登记文件留在专用目录，清理入口仅操作可溯源的登记项。
- `acquire` 先检查归属与当前可用性。在同一写事务内持久化有效引用，取得后可读取受管文件。调用方确保 `close()` 覆盖所有读流、文件变更和退出路径，操作自身读取的文件句柄先关闭。`openStream()` 复核登记对象和现用 `ActionType.FILE_READ` 校验。`protect`、`releaseProtection` 与业务依赖同事务，用于引用跨调用保存的场景。`availability` 单独用于显示状态，不能作为读文件凭证。工作区边界和生产端原有权限同时成立，精确到 `artifactId`，不存在的 ID 返回 `UNAVAILABLE`。
- `extendRetention` 仅用于授权生产端或已认证的工作区管理服务，时刻只向后推。已经持久化的删除资格阻止更新。类别策略配置按一次服务启动加载，重启后重新评估。
- `ArtifactCleanupService` 先按 018 校验可信身份和全工作区管理权限，再访问登记及清理记录。内部异步任务使用明确的 `cleanupRunId`、可信执行者和显式跨线程运行上下文。工作区清理执行器的限额与 Agent 的运行分开，不增加新的 `TaskDecorator` bean。

## 2. 删除协议

1. 将归一后的显式 ID、执行者及请求令牌持久化为一个清理批次，同时写入逐项 `PENDING` 记录。
2. 对每一项以 `workspaceKey` 和 `artifactId` 锁住登记。复核登记类别、范围、时钟、二次延长记录、活跃来源运行、有效会话和回退引用。未知来源运行按受保护处理。满足资格才在同一事务写入唯一 `claimToken` 与 `CLAIMING_DELETE`。已完成的批次项直接复用结果。
3. 资格提交后，在受控目录锁下确认物理根、父目录链、文件身份及现行 `Sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path.toString()))`。采用受管私有目录及所有生产端共用的锁，且要求已验证任何 Agent 工具或其他进程无法更改受保护目录及其祖先。支持目录句柄的平台在句柄上相对删除。身份不匹配、链接、目录重定位、无权限与无法验证均留下可读失败原因。只解绑登记的单个普通文件。
4. 以 `claimToken` 作为条件，在一个事务内更新登记、生产端派生状态与逐项流水。调查结果不能确认文件完好时进入 `FAILED / UNKNOWN`。判断确定未被删除且原身份完整时进入 `FAILED / PRESENT`。删除结果与回调提交之间的失败保留资格，重入时先对账并避免在 DB 状态不明时重复派发删除。
5. 启动对账必须在新实例开始管理同一工作区前执行，前置条件是可确认上一个实例与文件操作均已退出。孤儿资格只能复核现状与补记结果，本进程的活动资格不按墙钟夺取。旧批次仍未执行的项标记保留及 `RESTART_INTERRUPTED`，批次按中断结算，后续显式重试。

第 2 步写事务与保护引用申请及保留期延长共用登记行锁。第 3 步前取得引用的操作使清理保留对象。已提交资格期间，新的读与回退收到 `CLEANUP_IN_PROGRESS`，无物理读取或悬空引用。运行超时后仍在退出的文件任务保留持有的引用，直到实际停止。类别写前校验与读取路径遵守 JDK 21 阻塞调用的锁约束。

## 3. 生产端集成

| 类别 | 登记点 | 读取、回退与账目 |
| --- | --- | --- |
| `TOOL_RESULT_CACHE` | 019 大结果引用选择 `ARTIFACT_CACHE` 时，发布到 `${workspace.root}/artifacts/tool-result-cache` 后由 `ToolResultRefStore` 登记并关联。旧 `INLINE_CACHE` / `RAW_RECORD_ONLY` 沿用 019 自身到期语义 | 019 按会话鉴权后申请读取。无法取得文件时按 019 回退到裁剪前原始返回结果，或返回 `EXPIRED` / `UNAVAILABLE`。确认缺失后用 `markCacheExpiredByArtifactId` 清理派生状态，原 `refId` 及历史保留 |
| `TASK_SNAPSHOT` | 025 写前候选快照存于 `sableos.filechange.snapshots-root`，默认 `${workspace.root}/snapshots`，用内部运行及变更 ID 导出存储键 | 025 回退取得 `ROLLBACK` 引用并持有到所有快照读取与文件提交结束。若正在清理，按 025 既有阻止语义报告明确原因，回退可重试。确定过期时报告 `SNAPSHOT_EXPIRED`。针对当前工作树的读写与版本校验仍由 025 处理 |
| `PREFLIGHT_ARTIFACT` | [030](../../030-agent-preflight-run/contracts/preflight-core.md) 将可选临时报告附件发布到 `${workspace.root}/artifacts/preflight` 并登记。试跑基础报告走 V18 | 030 在按 018 校验运行访问后查询附件状态。清理中及过期仅影响附件。基础报告、会话关联及按 `runId` 对账继续可查 |

增补一个生产端前必须有登记、读取保护和其既有权限组合的回归。生产端回查旧内容应验证历史授权；允许重建时使用新 ID，只从现有授权范围内的数据重新生成派生副本。
