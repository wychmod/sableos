package com.sableos.storage;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

  /** 可见会话。空状态表示不过滤。管理员看到全部受保护会话，其他人只看到自己的和未受保护的。 */
  @Query(
      """
      select s from SessionEntity s
      where (:status = '' or s.status = :status)
        and (s.visibility = 'unprotected' or :admin = true or s.ownerPrincipalId = :owner)
        and s.channel <> :excludedChannel
        and s.channel <> :excludedChannel2
      """)
  List<SessionEntity> findVisible(
      String status,
      String owner,
      boolean admin,
      @Param("excludedChannel") String excludedChannel,
      @Param("excludedChannel2") String excludedChannel2,
      Pageable pageable);

  /**
   * 026：多维筛选 + 018 可见性 + Keyset 分页。
   *
   * <p>所有用户输入都以参数绑定；关键词用 {@code !} 作转义符，避免 {@code %} / {@code _} 被当作通配符。排序固定为 {@code lastActiveAt
   * DESC, sessionId DESC}，与游标条件严格一致。
   */
  @Query(
      """
      select s from SessionEntity s
      where (s.visibility = 'unprotected' or :admin = true
             or s.ownerPrincipalId = :owner or s.profileName in :allowedAgents)
        and s.channel <> :excludedChannel
        and s.channel <> :excludedChannel2
        and (:profileName is null or s.profileName = :profileName)
        and (:status is null or s.status = :status)
        and (:activeAfter is null or s.lastActiveAt >= :activeAfter)
        and (:activeBefore is null or s.lastActiveAt <= :activeBefore)
        and (:keyword is null
             or lower(s.sessionId) like :keyword escape '!'
             or lower(s.profileName) like :keyword escape '!'
             or lower(s.status) like :keyword escape '!'
             or lower(s.channel) like :keyword escape '!')
        and (:hasCursor = false
             or s.lastActiveAt < :cursorLastActive
             or (s.lastActiveAt = :cursorLastActive and s.sessionId < :cursorSessionId))
      order by s.lastActiveAt desc, s.sessionId desc
      """)
  List<SessionEntity> search(
      @Param("owner") String owner,
      @Param("admin") boolean admin,
      @Param("allowedAgents") Set<String> allowedAgents,
      @Param("excludedChannel") String excludedChannel,
      @Param("excludedChannel2") String excludedChannel2,
      @Param("profileName") String profileName,
      @Param("status") String status,
      @Param("activeAfter") Instant activeAfter,
      @Param("activeBefore") Instant activeBefore,
      @Param("keyword") String keyword,
      @Param("hasCursor") boolean hasCursor,
      @Param("cursorLastActive") Instant cursorLastActive,
      @Param("cursorSessionId") String cursorSessionId,
      Pageable pageable);
}
