package com.sableos.storage;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * sessions 表仓储（18 节）。主键为 {@code session_id}（{@code channel:user:profile}，非自增）。
 *
 * <p>由 {@code JpaSessionManager} 消费；{@code SessionManager.get/getOrCreate/save} 的存取都经此。
 */
public interface SessionRepository extends JpaRepository<SessionEntity, String> {

  /** First write in the transaction avoids upgrading a SQLite read snapshot to a writer. */
  @Modifying
  @Transactional(rollbackFor = Exception.class)
  @Query(
      value =
          """
          INSERT INTO sessions
            (session_id, channel, user_id, profile_name, messages_json, status, created_at, last_active_at)
          VALUES (:id, :channel, :userId, :profileName, '[]', 'active', :now, :now)
          ON CONFLICT (session_id) DO NOTHING
          """,
      nativeQuery = true)
  void insertIfAbsent(String id, String channel, String userId, String profileName, Timestamp now);

  /** 按状态取一页（27 节会话列表用）：排序与条数由 {@link Pageable} 决定，过滤在 SQL 里做。 */
  List<SessionEntity> findByStatus(String status, Pageable pageable);
}
