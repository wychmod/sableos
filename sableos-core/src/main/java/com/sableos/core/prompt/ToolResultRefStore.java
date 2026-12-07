package com.sableos.core.prompt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 超预算工具结果引用的持久化与受权回查端口（契约 §3.2，由 {@code sableos-storage} 实现）。
 *
 * <p><b>所有读操作都必须以 sessionId 为必选过滤条件</b>，杜绝跨会话越权读取；只凭 {@code refId} 反查的实现视为违约。
 *
 * <p>本接口只登记引用与派生缓存，<b>绝不</b>修改 {@code sessions.messages_json} 或 {@code
 * tool_invocations.result_json} ——原始历史与审计始终是权威原文（FR-003）。
 */
public interface ToolResultRefStore {

  /**
   * 按 {@code (sessionId, messageIndex)} 幂等登记或复用已有引用。
   *
   * <p>同一条工具结果在多轮 ReAct 中会反复超预算，必须复用同一 {@code refId}，不重复膨胀表行。
   *
   * @param command 登记参数
   * @return 已存在或新建的引用
   */
  ToolResultRef getOrCreate(CreateToolResultRefCommand command);

  /** 查询同一会话下的全部结果引用元数据（按创建时间倒序）。 */
  List<ToolResultRef> listBySession(String sessionId);

  /** 按会话与引用 ID 查询元数据；跨会话（或不存在）返回 {@link Optional#empty()}。 */
  Optional<ToolResultRef> find(String sessionId, String refId);

  /**
   * 按会话与引用 ID 分页读取完整原始工具返回内容。
   *
   * <p>解析顺序：派生缓存有效 → {@code AVAILABLE}；派生缓存失效或被 034 清理 → 回退读原会话历史 / 工具审计记录并返回 {@code
   * FALLBACK_RAW_RECORD}；源头也不可访问 → {@code EXPIRED} / {@code UNAVAILABLE} 与可读原因，<b>不抛
   * NPE、不返回伪造空串</b>。
   *
   * @param sessionId 会话标识（必选过滤条件）
   * @param refId 引用标识
   * @param offsetChars 起始字符偏移（负数按 0 处理）
   * @param maxChars 本次最多返回字符数（{@code <= 0} 时按默认值处理）
   * @return 回查结果；引用不属于该会话时为空
   */
  Optional<ToolResultRefContent> readContent(
      String sessionId, String refId, int offsetChars, int maxChars);

  /**
   * 由 034 {@code TemporaryArtifactRegistry} 清理回调调用：将关联 {@code artifactId} 的派生缓存置空并标 {@code
   * CACHE_EXPIRED}，<b>不删原文</b>。
   *
   * @param artifactId 034 临时产物标识
   * @return 受影响的引用行数
   */
  int markCacheExpiredByArtifactId(String artifactId);

  /**
   * 登记参数。
   *
   * <p>{@code refId} 由调用方生成并同时写进 {@code snippetText}；存储实现必须原样使用它（不能自行另生成一个），否则入库片段里的 引用 ID
   * 会与注入模型的行内引用不一致，用户按片段里的 ID 回查会 404。为 null 时由存储实现生成（仅测试/兼容路径）。
   *
   * @param refId 引用标识（可为 null，表示由实现生成）
   * @param sessionId 会话标识
   * @param runId 018 运行 ID（可为 null）
   * @param toolInvocationId 工具审计行 ID（可为 null）
   * @param toolCallId 工具调用 ID（可为 null）
   * @param messageIndex 该条工具结果在会话历史中的下标
   * @param toolName 工具名
   * @param originalContent 工具实际返回字符串（已遵循工具自身上限）
   * @param originalTokensEst 裁剪前的估算 token 数
   * @param snippetText 注入模型的受控片段
   * @param expiresAt 派生缓存到期时间（可为 null）
   * @param storageKind 缓存形态（{@code INLINE_CACHE} / {@code ARTIFACT_CACHE} / {@code
   *     RAW_RECORD_ONLY}；null 按内联处理）
   * @param artifactId 034 临时产物标识（{@code ARTIFACT_CACHE} 时必填，其余形态为 null）
   */
  record CreateToolResultRefCommand(
      String refId,
      String sessionId,
      String runId,
      Long toolInvocationId,
      String toolCallId,
      int messageIndex,
      String toolName,
      String originalContent,
      int originalTokensEst,
      String snippetText,
      Instant expiresAt,
      String storageKind,
      String artifactId) {

    /** 兼容 11 参调用：按内联缓存登记。 */
    public CreateToolResultRefCommand(
        String refId,
        String sessionId,
        String runId,
        Long toolInvocationId,
        String toolCallId,
        int messageIndex,
        String toolName,
        String originalContent,
        int originalTokensEst,
        String snippetText,
        Instant expiresAt) {
      this(
          refId,
          sessionId,
          runId,
          toolInvocationId,
          toolCallId,
          messageIndex,
          toolName,
          originalContent,
          originalTokensEst,
          snippetText,
          expiresAt,
          null,
          null);
    }

    /** 兼容旧 10 参调用：由存储实现生成 refId。 */
    public CreateToolResultRefCommand(
        String sessionId,
        String runId,
        Long toolInvocationId,
        String toolCallId,
        int messageIndex,
        String toolName,
        String originalContent,
        int originalTokensEst,
        String snippetText,
        Instant expiresAt) {
      this(
          null,
          sessionId,
          runId,
          toolInvocationId,
          toolCallId,
          messageIndex,
          toolName,
          originalContent,
          originalTokensEst,
          snippetText,
          expiresAt,
          null,
          null);
    }
  }
}
