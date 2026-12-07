package com.sableos.core.artifact;

/**
 * 同一主体在同一幂等键上并发提交（034 / 契约 §3）。
 *
 * <p>受理批次时唯一约束挡住并发的第二次插入。此时数据库事务已被约束冲突污染，不能再在同一事务里回查， 因此由持久层抛出本异常，调用方在**新事务**里重读原批次并走重放路径。
 */
public class ArtifactConcurrentSubmitException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ArtifactConcurrentSubmitException(String message) {
    super(message);
  }

  public ArtifactConcurrentSubmitException(String message, Throwable cause) {
    super(message, cause);
  }
}
