package com.sableos.core.artifact;

/**
 * 清理执行的停点（契约 §2 第 3–4 步；自动化验收的时序夹具）。
 *
 * <p>生产实现全部空转；验收夹具用门闩在「取得资格前 / 物理删除前 / 删除后」停住线程，从而在不依赖睡眠的前提下验证互斥与时序。
 */
public interface ArtifactCleanupGate {

  /** 取得删除资格前。 */
  default void beforeClaim(String cleanupRunId, String artifactId) {}

  /** 物理删除前（资格已提交）。 */
  default void beforePhysicalDelete(String cleanupRunId, String artifactId) {}

  /** 物理删除返回后、终态事务前。 */
  default void afterPhysicalDelete(String cleanupRunId, String artifactId) {}

  /** 生产实现：全空转。 */
  ArtifactCleanupGate NONE = new ArtifactCleanupGate() {};
}
