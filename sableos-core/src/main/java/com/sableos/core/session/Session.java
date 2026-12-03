package com.sableos.core.session;

import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.tool.ToolResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 会话聚合：一次对话的状态载体（技术方案 §4）。
 *
 * <p>字段口径与 18 节 {@code sessions} 表一一对应（{@code session_id}/{@code profile_name}/{@code
 * channel}/{@code user_id}/{@code messages_json}/{@code status}/三个时间戳）。历史只增不减，时间戳单调不减。
 *
 * <p>17 节为进程内前身（调用方构造、{@code AgentService} 处理时就地累积）；18 节起由 {@code SessionManager} 负责跨重启持久化： 新建走
 * {@link #Session(String, String, String, String)}，从持久化态重建走 {@link #rehydrate}（追加式，既有构造与方法签名不变）。
 */
public final class Session {

  private static final String STATUS_ACTIVE = "active";

  private final String id;
  private final String profileName;
  private final String channel;
  private final String userId;
  private final String status;
  private final Instant createdAt;
  private final List<SessionMessage> messages;
  private Instant lastActiveAt;
  private String ownerPrincipalId;
  private SessionVisibility visibility;
  private long historyVersion;

  /**
   * 新建一个 {@code active} 空历史会话。
   *
   * @param id 会话标识（{@code llm_calls.session_id} 与 {@code tool_invocations.session_id} 的取值来源；由
   *     {@link SessionManager#sessionId} 拼接）
   * @param profileName 所属 Agent 运行配置名（{@link com.sableos.core.profile.ProfileRegistry} 索引键）
   * @param channel 触发渠道（cli / web / scheduler；可空，与 {@code TraceContext.CHANNEL_*} 同口径）
   * @param userId 用户标识（可空）
   */
  public Session(String id, String profileName, String channel, String userId) {
    this(
        id,
        profileName,
        channel,
        userId,
        STATUS_ACTIVE,
        Instant.now(),
        null,
        List.of(),
        null,
        SessionVisibility.UNPROTECTED,
        0L);
  }

  /**
   * 从持久化态重建会话（18 节 {@code SessionManager.get/getOrCreate} 命中既有行时用）：还原历史与原始时间戳， 而非把 {@code
   * createdAt} 刷成 now、历史清空。
   *
   * @param id 会话标识
   * @param profileName 所属 Agent 运行配置名
   * @param channel 触发渠道
   * @param userId 用户标识
   * @param status 会话状态（核心阶段固定 {@code active}）
   * @param createdAt 原始创建时间
   * @param lastActiveAt 原始最后活跃时间（为空则回落 {@code createdAt}）
   * @param messages 已持久化的对话历史（按序；空历史传空表）
   * @return 与持久化态一致的会话聚合
   */
  public static Session rehydrate(
      String id,
      String profileName,
      String channel,
      String userId,
      String status,
      Instant createdAt,
      Instant lastActiveAt,
      List<SessionMessage> messages) {
    return rehydrate(
        id,
        profileName,
        channel,
        userId,
        status,
        createdAt,
        lastActiveAt,
        messages,
        null,
        SessionVisibility.UNPROTECTED,
        0L);
  }

  /**
   * 从持久化态重建，并带回归属、可见性和历史版本。
   *
   * @param ownerPrincipalId 已认证创建者；旧行可为 null
   * @param visibility 可见性；null 按未受保护
   * @param historyVersion 对话版本，缺省 0
   */
  public static Session rehydrate(
      String id,
      String profileName,
      String channel,
      String userId,
      String status,
      Instant createdAt,
      Instant lastActiveAt,
      List<SessionMessage> messages,
      String ownerPrincipalId,
      SessionVisibility visibility,
      long historyVersion) {
    return new Session(
        id,
        profileName,
        channel,
        userId,
        status,
        createdAt,
        lastActiveAt,
        messages,
        ownerPrincipalId,
        visibility,
        historyVersion);
  }

  private Session(
      String id,
      String profileName,
      String channel,
      String userId,
      String status,
      Instant createdAt,
      Instant lastActiveAt,
      List<SessionMessage> messages,
      String ownerPrincipalId,
      SessionVisibility visibility,
      long historyVersion) {
    this.id = Objects.requireNonNull(id, "id 不能为空");
    this.profileName = Objects.requireNonNull(profileName, "profileName 不能为空");
    this.channel = channel;
    this.userId = userId;
    this.status = (status == null) ? STATUS_ACTIVE : status;
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt 不能为空");
    this.lastActiveAt = (lastActiveAt == null) ? this.createdAt : lastActiveAt;
    this.messages = new ArrayList<>(messages == null ? List.of() : messages);
    this.ownerPrincipalId = ownerPrincipalId;
    this.visibility = visibility == null ? SessionVisibility.UNPROTECTED : visibility;
    this.historyVersion = historyVersion;
  }

  public String id() {
    return id;
  }

  public String profileName() {
    return profileName;
  }

  public String channel() {
    return channel;
  }

  public String userId() {
    return userId;
  }

  public String status() {
    return status;
  }

  public Instant createdAt() {
    return createdAt;
  }

  public Instant lastActiveAt() {
    return lastActiveAt;
  }

  /** 已认证创建者。旧的无认证会话为 null。 */
  public String ownerPrincipalId() {
    return ownerPrincipalId;
  }

  /** 可见性。缺省未受保护。 */
  public SessionVisibility visibility() {
    return visibility;
  }

  /** 对话历史版本。每次成功保存后由存储层递增。 */
  public long historyVersion() {
    return historyVersion;
  }

  /** 022：存储层保存成功后回写新的历史版本，供挂起快照记录并校验恢复边界。 */
  public void updateHistoryVersion(long version) {
    this.historyVersion = version;
  }

  /** 绑定属主。只在属主仍为空时由存储层调用。 */
  public void bindOwnership(String owner, SessionVisibility nextVisibility) {
    if (owner == null || owner.isBlank()) {
      return;
    }
    this.ownerPrincipalId = owner;
    this.visibility = nextVisibility == null ? SessionVisibility.PROTECTED : nextVisibility;
  }

  /** 对话历史不可变视图。 */
  public List<SessionMessage> messages() {
    return List.copyOf(messages);
  }

  /** 追加一条用户消息。 */
  public void appendUserMessage(String content) {
    messages.add(SessionMessage.user(content));
    touch();
  }

  /** 追加一条模型输出（含其提出的工具调用请求）。 */
  public void appendAssistantMessage(ProviderResponse response) {
    messages.add(SessionMessage.assistant(response));
    touch();
  }

  /** 追加一条工具结果（旧路径：不带工具调用标识）。 */
  public void appendToolResult(String toolName, ToolResult result) {
    messages.add(SessionMessage.tool(toolName, result));
    touch();
  }

  /** 追加一条工具结果并记录上游 {@code toolCallId}（020 起 ReActLoop 使用）。 */
  public void appendToolResult(String toolCallId, String toolName, ToolResult result) {
    messages.add(SessionMessage.tool(toolCallId, toolName, result));
    touch();
  }

  /**
   * 用存储侧的最新历史替换本实例的内存快照（并发串行化拿到锁之后立即调用）。
   *
   * <p><b>为什么需要</b>：入口层先 {@code get} 会话再交给 {@code AgentService.process}，拿到的是加载时刻的快照。同一会话的两个并发请求
   * 各自持有自己的旧快照；即使 {@code process} 内部串行，后一个仍会用旧快照覆盖前一个的新增历史（丢失更新）。所以在拿到会话锁之后、跑循环之前， 必须把本实例刷成存储里的最新态。
   *
   * <p>只替换历史，不动时间戳：时间戳由本轮的 {@code append*} → {@code touch()} 推进，刷新不会让时间线倒退。
   *
   * @param history 存储侧的最新历史（按序；空历史传空表）
   */
  public void replayHistory(List<SessionMessage> history) {
    messages.clear();
    if (history != null) {
      messages.addAll(history);
    }
  }

  private void touch() {
    lastActiveAt = Instant.now();
  }
}
