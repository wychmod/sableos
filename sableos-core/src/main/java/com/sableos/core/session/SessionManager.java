package com.sableos.core.session;

import com.sableos.core.security.Principal;
import com.sableos.core.security.SessionVisibility;
import java.util.List;
import java.util.Optional;

/**
 * 会话身份与持久化的唯一收口（18 节）：三种触发源（CLI / Web / 定时）共用。
 *
 * <p>契约在 core、JPA 实现 {@code JpaSessionManager} 在 storage（依赖倒置，沿用 §28 {@code ScheduledTaskStore}
 * 先例）。 本接口 {@code extends} 17 节的 {@link SessionStore}（追加式，{@code SessionStore} 零改动）：{@code
 * AgentService} 仍按 {@code SessionStore} 注入， 运行期拿到的即本接口的实现。
 *
 * <p>{@code session_id} 的拼接只允许发生在 {@link #sessionId} 这一处（不变量 H4④）——所有入口（CLI 传 {@code "cli"}、Web 传
 * {@code "web"}、定时传 {@code "scheduler"}）只提供三元组、绝不各自拼串：两处各拼一遍、格式差一个分隔符，同一个人就会出现两条互不相认的历史。
 */
public interface SessionManager extends SessionStore {

  /**
   * 打开会话时调用方能表达的三种意图。调用方不拼标识。
   *
   * <ul>
   *   <li>{@link #STICKY}：永远是三段式那一条，归档只是标记。定时任务和管理台固定会话只用它。
   *   <li>{@link #USAGE}：使用面默认。粘性会话活动或不存在时与 {@code getOrCreate} 相同；已归档则另开一条，不改归档行。
   *   <li>{@link #NEW}：无论粘性会话是否活动，都另开一条空历史，不改已有行。
   * </ul>
   */
  enum OpenIntent {
    STICKY,
    USAGE,
    NEW
  }

  /**
   * 会话标识的唯一拼接公式：{@code channel:user:profile}（如 {@code cli:wang:default}）。
   *
   * <p>channel 取值与 {@link com.sableos.core.trace.TraceContext} 的 {@code CHANNEL_CLI/WEB/SCHEDULER}
   * 同口径。 全代码库只此一处按该公式拼接（H4④）。新开的会话在此基础上再加一段，仍由本方法拼出。
   *
   * @param channel 触发渠道（cli / web / scheduler）
   * @param userId 用户标识
   * @param profileName Agent 运行配置名
   * @return 稳定、可读、跨入口一致的会话标识
   */
  static String sessionId(String channel, String userId, String profileName) {
    return sessionId(channel, userId, profileName, null);
  }

  /**
   * 唯一拼接点。{@code instance} 为空时就是三段式标识；非空时再追加一段，供显式新开使用。
   *
   * @param channel 触发渠道
   * @param userId 用户标识
   * @param profileName Agent 运行配置名
   * @param instance 新开会话的实例段；粘性会话传 null 或空白
   * @return 会话标识
   */
  static String sessionId(String channel, String userId, String profileName, String instance) {
    String base = channel + ":" + userId + ":" + profileName;
    if (instance == null || instance.isBlank()) {
      return base;
    }
    return base + ":" + instance;
  }

  /**
   * 子工单会话标识（023）：内部<b>唯一调用</b> 4 参 {@link #sessionId}，不碰三段式粘性 / 定时 / 管理台固定会话身份。
   *
   * @param channel 触发渠道（继承父会话）
   * @param userId 用户标识（继承父会话）
   * @param targetProfileName 目标 Agent 名
   * @param workOrderId 工单标识，作为实例段
   * @return 形如 {@code web:user-a:researcher:wo-wo_xxx} 的子会话标识
   */
  static String childSessionId(
      String channel, String userId, String targetProfileName, String workOrderId) {
    if (workOrderId == null || workOrderId.isBlank()) {
      throw new IllegalArgumentException("workOrderId 不能为空");
    }
    return sessionId(channel, userId, targetProfileName, "wo-" + workOrderId);
  }

  /**
   * 023：创建工单专属子会话，继承父会话的属主与可见性，绝不改动任何既有会话行。
   *
   * <p>默认实现让尚未覆盖该能力的测试替身保持可编译；持久化实现必须覆盖。
   *
   * @param channel 触发渠道
   * @param userId 用户标识
   * @param targetProfileName 目标 Agent 名
   * @param workOrderId 工单标识
   * @param ownerPrincipalId 继承自父会话的属主；可为空（未受保护会话）
   * @param visibility 继承自父会话的可见性
   * @return 新建的空历史子会话
   */
  default Session createChildSession(
      String channel,
      String userId,
      String targetProfileName,
      String workOrderId,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    throw new UnsupportedOperationException("当前实现不支持创建受控子会话");
  }

  /**
   * 按三元组取回既有会话或新建（幂等：同三元组收敛到同一 {@code session_id}）。
   *
   * <p>命中既有行时返回带完整历史与原始时间戳的会话（跨重启连续）；未命中时新建 {@code active} 空历史会话。
   *
   * @param channel 触发渠道（cli / web / scheduler）
   * @param userId 用户标识
   * @param profileName Agent 运行配置名
   * @return 该三元组对应的会话（多轮对话靠它串接）
   */
  Session getOrCreate(String channel, String userId, String profileName);

  /**
   * 按意图打开会话。
   *
   * <p>默认只实现 {@link OpenIntent#STICKY}，让尚未覆盖新意图的测试替身保持可编译。持久化实现必须覆盖全部意图。
   *
   * @param channel 触发渠道
   * @param userId 用户标识
   * @param profileName Agent 运行配置名
   * @param intent 粘性、使用面默认，或显式新开
   * @return 打开到的会话
   */
  default Session open(String channel, String userId, String profileName, OpenIntent intent) {
    if (intent != OpenIntent.STICKY) {
      throw new UnsupportedOperationException("当前实现只支持粘性打开");
    }
    return getOrCreate(channel, userId, profileName);
  }

  /**
   * 按意图打开会话，并在新建时写入属主和可见性。
   *
   * <p>默认实现只在返回的内存对象上绑定属主，持久化实现必须把这两列写进数据库。
   */
  default Session openOwned(
      String channel,
      String userId,
      String profileName,
      OpenIntent intent,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    Session session = open(channel, userId, profileName, intent);
    if (ownerPrincipalId != null && !ownerPrincipalId.isBlank()) {
      session.bindOwnership(ownerPrincipalId, visibility);
    }
    return session;
  }

  /**
   * 属主仍为空时绑定。已经有属主则保持不变。
   *
   * @return 绑定后的会话；会话不存在返回 empty
   */
  default Optional<Session> bindOwnerIfAbsent(String sessionId, String ownerPrincipalId) {
    return get(sessionId)
        .map(
            session -> {
              if (session.ownerPrincipalId() == null) {
                session.bindOwnership(ownerPrincipalId, SessionVisibility.PROTECTED);
              }
              return session;
            });
  }

  /**
   * 把固定控制台会话的属主归一为共享哨兵。
   *
   * <p>与 {@link #bindOwnerIfAbsent} 的区别：<strong>已有属主也会覆盖</strong>。018 早期版本把 {@code
   * admin:console:<agent>} 绑给了第一个登录用户，升级后若沿用「只填空值」的规则，该用户仍会独占固定会话、其余用户继续 403。本方法只应作用于固定控制台会话（{@code
   * admin:console:*}）。
   *
   * @param sessionId 会话标识
   * @param sharedOwnerId 共享哨兵属主（{@code console}）
   * @return 归一后的会话；会话不存在返回 empty
   */
  default Optional<Session> ensureSharedOwner(String sessionId, String sharedOwnerId) {
    if (sharedOwnerId == null || sharedOwnerId.isBlank()) {
      throw new IllegalArgumentException("共享属主不能为空");
    }
    return get(sessionId)
        .map(
            session -> {
              if (!sharedOwnerId.equals(session.ownerPrincipalId())) {
                session.bindOwnership(sharedOwnerId, SessionVisibility.PROTECTED);
              }
              return session;
            });
  }

  /**
   * 按会话标识取回。
   *
   * @param sessionId 会话标识
   * @return 命中则为带历史的会话，否则 {@link Optional#empty()}
   */
  Optional<Session> get(String sessionId);

  /**
   * 软归档：把会话状态置为 {@code archived}，首次归档记录 {@code archived_at}，物理行保留（26 节）。
   *
   * <p>重复归档幂等：已归档的会话保持原 {@code archived_at} 并同样返回 {@code true}。归档不阻止后续消息，也不改变历史可读性——
   * 它只是一个生命周期标记，供列表过滤与审计使用。
   *
   * @param sessionId 会话标识
   * @return 命中并（或已）归档返回 {@code true}；会话不存在返回 {@code false}
   */
  boolean archive(String sessionId);

  /**
   * 列出最近活跃的会话（27 节）：按 {@code lastActiveAt} 倒序取前 {@code limit} 条。
   *
   * <p>只服务列表视图；调用方据此渲染摘要（不读完整对话正文）。{@code limit <= 0} 返回空列表，不把"取 0 条"解释成"取全部"。
   *
   * @param limit 最多返回条数
   * @return 按最后活跃时间倒序的会话；存储为空时返回空列表
   */
  default List<Session> listRecent(int limit) {
    return listRecent(limit, null);
  }

  /**
   * 列出最近活跃的会话，可按状态过滤（27 节）。
   *
   * <p>过滤必须与排序、截断一起在存储侧完成：若先取前 N 条再在内存里筛状态，归档一多， {@code status=archived} 只因未命中行占掉名额而返回不足 N 条。
   *
   * @param limit 最多返回条数
   * @param status 只要该状态的会话；{@code null} 或空白表示不过滤
   * @return 按最后活跃时间倒序、符合该状态的会话
   */
  List<Session> listRecent(int limit, String status);

  /**
   * 按调用者可见范围列出最近会话。
   *
   * <p>默认在 {@link #listRecent} 的结果上过滤。持久化实现应把过滤下推到 SQL，避免受保护会话占掉名额。
   */
  default List<Session> listRecentVisible(int limit, String status, Principal principal) {
    if (limit <= 0) {
      return List.of();
    }
    return listRecent(limit, status).stream()
        .filter(
            session ->
                com.sableos.core.security.DefaultAccessAuthorizer.visible(principal, session))
        .toList();
  }

  /**
   * 按多维条件搜索会话并做 Keyset 分页（026）。
   *
   * <p>默认实现让尚未覆盖搜索能力的测试替身保持可编译；持久化实现必须覆盖，并把 018 可见性过滤与游标锚点校验下推到存储侧。
   *
   * @param query 搜索条件
   * @param principal 调用主体（决定可见范围与游标指纹）
   * @return 当前页结果；零匹配时为空页
   * @throws InvalidSessionCursorException 游标非法、失配、过期或锚点漂移
   */
  default SessionPage search(SessionQuery query, Principal principal) {
    throw new UnsupportedOperationException("当前 SessionManager 实现不支持分页搜索");
  }

  // void save(Session) 继承自 SessionStore：序列化历史后 upsert 到 sessions 表（处理完成后调用）。
}
