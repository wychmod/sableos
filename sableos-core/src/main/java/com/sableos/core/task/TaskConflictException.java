package com.sableos.core.task;

/**
 * 409 — 乐观并发版本冲突或 Idempotency-Key 指纹不匹配（024）。
 *
 * <p>message 由服务层按原因码构造，<b>不含调用方输入</b>；响应头由 Web 层附带最新 {@code ETag}。
 */
public final class TaskConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 期望版本与当前版本不一致。 */
  public static final String VERSION_CONFLICT = "VERSION_CONFLICT";

  /** 同一幂等键被复用于不同请求载荷或不同目标任务。 */
  public static final String IDEMPOTENCY_KEY_CONFLICT = "IDEMPOTENCY_KEY_CONFLICT";

  private final String taskId;
  private final Long expectedVersion;
  private final Long currentVersion;
  private final String conflictCode;

  private TaskConflictException(
      String message,
      String taskId,
      Long expectedVersion,
      Long currentVersion,
      String conflictCode) {
    super(message);
    this.taskId = taskId;
    this.expectedVersion = expectedVersion;
    this.currentVersion = currentVersion;
    this.conflictCode = conflictCode;
  }

  /** 版本 CAS 失败：期望 {@code expectedVersion}，当前 {@code currentVersion}。 */
  public static TaskConflictException versionConflict(
      String taskId, long expectedVersion, long currentVersion) {
    return new TaskConflictException(
        "共享任务版本冲突：期望版本 " + expectedVersion + "，当前版本 " + currentVersion + "；请读取最新版本后重试",
        taskId,
        expectedVersion,
        currentVersion,
        VERSION_CONFLICT);
  }

  /** 幂等键冲突：同一 {@code (scopeId, key)} 已被不同载荷或不同任务占用。 */
  public static TaskConflictException idempotencyKeyConflict(String taskId) {
    return new TaskConflictException(
        "Idempotency-Key 已被同一范围内的不同请求占用；请换用新的幂等键", taskId, null, null, IDEMPOTENCY_KEY_CONFLICT);
  }

  /** 目标任务标识（只进日志）。 */
  public String taskId() {
    return taskId;
  }

  /** 期望版本号；幂等键冲突时为 null。 */
  public Long expectedVersion() {
    return expectedVersion;
  }

  /** 当前最新版本号；幂等键冲突时为 null。 */
  public Long currentVersion() {
    return currentVersion;
  }

  /** 冲突原因码。 */
  public String conflictCode() {
    return conflictCode;
  }
}
