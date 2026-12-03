package com.sableos.storage.prompt;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** tool_result_refs 仓库。所有按引用读取的方法都以 {@code session_id} 为必选条件（跨会话隔离硬边界）。 */
public interface ToolResultRefRepository extends JpaRepository<ToolResultRefEntity, String> {

  /** 按会话 + 历史下标定位（幂等登记用）；与唯一约束 {@code (session_id, message_index)} 同键。 */
  Optional<ToolResultRefEntity> findBySessionIdAndMessageIndex(String sessionId, int messageIndex);

  /** 按会话 + 引用 ID 查询；跨会话返回空。 */
  Optional<ToolResultRefEntity> findBySessionIdAndRefId(String sessionId, String refId);

  /** 同一会话下的全部引用，按创建时间倒序。 */
  List<ToolResultRefEntity> findBySessionIdOrderByCreatedAtDesc(String sessionId);

  /** 034 缓存清理回调：把外置到该 artifact 的引用标为缓存过期，不删行、不碰原文。 */
  @Modifying
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "update ToolResultRefEntity r set r.status = 'CACHE_EXPIRED', r.cachedContent = null "
          + "where r.artifactId = :artifactId and r.status = 'AVAILABLE'")
  int markCacheExpiredByArtifactId(String artifactId);
}
