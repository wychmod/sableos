package com.sableos.core.prompt;

import com.sableos.core.profile.Profile;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import java.util.List;

/**
 * 会话摘要生成契约（契约 §4.2）。
 *
 * <p>实现必须通过 {@code ProviderService.chat(...)} 发起调用（自动落 {@code llm_calls} 并携带当前 {@code
 * RunContext.runId()}），且<b>严禁</b>向任何长期记忆存储写入数据（FR-006）。
 */
public interface SessionSummarizer {

  /**
   * 基于既有有效摘要（可空）与新增待覆盖历史片段生成新摘要。
   *
   * <p><b>047：覆盖范围由实现自己决定</b>——实现必须按<b>摘要所用 provider / model 的窗口</b>计算输入预算（固定说明 + 已有摘要 + 输出预留），并从
   * {@code messagesToCover} 里按完整历史单元整组选取能容纳的<b>连续前缀</b>。返回的 {@link
   * SummaryGenerationResult#coveredMessageCount()} 是「本次真正送进摘要请求的、{@code messagesToCover}
   * 的前缀消息条数」，调用方 <b>不得</b>再假定覆盖到 {@code targetCoveredUntilIndex}。
   *
   * @param session 当前会话（用于 id / profileName / 指纹计算，不修改其历史）
   * @param profile 摘要调用使用的运行配置
   * @param previousActive 既有 ACTIVE 摘要（可空）
   * @param messagesToCover 本次允许纳入覆盖范围的消息（按序，取自 {@code [previousCovered, targetCovered)}，两端都是完整单元边界）
   * @param targetCoveredUntilIndex 本次允许覆盖的最大半开上界（仅作上界参考，实际覆盖可能更短）
   * @param maxSummaryTokens 摘要目标最大 token
   * @return 生成结果；失败时 {@code success=false} 且带可读原因，{@code coveredMessageCount=0}
   */
  SummaryGenerationResult summarize(
      Session session,
      Profile profile,
      SessionSummary previousActive,
      List<SessionMessage> messagesToCover,
      int targetCoveredUntilIndex,
      int maxSummaryTokens);

  /**
   * 一次摘要生成的结果。
   *
   * @param success 是否成功
   * @param summaryText 摘要正文（失败时为 null）
   * @param summaryTokens 摘要正文估算 token（失败时为 0）
   * @param llmCallId 对应 {@code llm_calls.id}（无法取得时为 null）
   * @param errorMessage 失败的可读原因（已脱敏）
   * @param coveredMessageCount 实际送入摘要请求的 {@code messagesToCover} 前缀消息条数（成功时恒为正且落在完整历史单元边界上；
   *     失败或装不下任何完整单元时为 0）
   */
  record SummaryGenerationResult(
      boolean success,
      String summaryText,
      int summaryTokens,
      Long llmCallId,
      String errorMessage,
      int coveredMessageCount) {}
}
