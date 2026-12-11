package com.sableos.core.prompt;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.run.RunContext;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 默认 {@link SessionSummarizer}：统一走 {@code ProviderService.chat(...)}（research D-07）。
 *
 * <p>因调用发生在当前 {@code RunContext} 与 {@code TraceContext} 作用域内，既有 {@code LlmCallAuditor} 会自动把 {@code
 * session_id}、{@code trace_id}、{@code run_id}、成功 / 失败、token 用量写入 {@code llm_calls}（FR-006）。
 *
 * <p><b>长期记忆零耦合</b>：本类不注入 {@code MemoryService}、{@code LongTermMemoryStore} 或 {@code
 * MemoryTools}；自动提炼长期 事实由 027 处理。
 *
 * <p>失败收敛为 {@link SummaryGenerationResult#success()} = false，绝不向上抛：摘要失败不中断用户对话，由 {@link
 * PromptBuilder} 沿用最近有效摘要并在有界范围内裁剪可裁减历史（Edge Cases）。
 */
public final class ProviderBackedSessionSummarizer implements SessionSummarizer {

  private static final Logger LOG = LoggerFactory.getLogger(ProviderBackedSessionSummarizer.class);

  /** 摘要提示词的固定前言（不含任何长期记忆写入指令）。 */
  static final String INSTRUCTION =
      "你是会话压缩器。请把下方较早的对话压缩为一段简明、事实准确的中文摘要，"
          + "保留用户身份偏好、已确认的决定、进行中的任务与关键结论。"
          + "只输出摘要正文，不要复述本指令，不要编造未出现的信息。";

  private static final int REQUEST_LIMIT = 200_000;

  private final ProviderService providerService;
  private final String summaryProvider;
  private final String summaryModel;

  /**
   * @param providerService 模型调用统一入口；摘要调用与普通对话一样落 {@code llm_calls}
   */
  public ProviderBackedSessionSummarizer(ProviderService providerService) {
    this(providerService, "", "");
  }

  /**
   * @param providerService 模型调用统一入口
   * @param summaryProvider 摘要专用 provider 名；空白时复用当前 Agent 的 {@code Profile.provider()}
   * @param summaryModel 摘要专用模型名；空白时复用当前 Agent 的 {@code Profile.provider()}
   */
  public ProviderBackedSessionSummarizer(
      ProviderService providerService, String summaryProvider, String summaryModel) {
    this.providerService = Objects.requireNonNull(providerService, "providerService 不能为空");
    this.summaryProvider = summaryProvider == null ? "" : summaryProvider.trim();
    this.summaryModel = summaryModel == null ? "" : summaryModel.trim();
  }

  @Override
  public SummaryGenerationResult summarize(
      Session session,
      Profile profile,
      SessionSummary previousActive,
      List<SessionMessage> messagesToCover,
      int targetCoveredUntilIndex,
      int maxSummaryTokens) {
    if (messagesToCover == null || messagesToCover.isEmpty()) {
      return new SummaryGenerationResult(
          true, summaryText(previousActive), previousActiveTokens(previousActive), null, null);
    }
    StringBuilder prompt = new StringBuilder(INSTRUCTION);
    prompt.append("\n\n## 已有摘要（可能为空）\n");
    prompt.append(
        previousActive == null || previousActive.summaryText() == null
            ? "（无）"
            : previousActive.summaryText());
    prompt.append("\n\n## 新增待覆盖对话\n");
    for (SessionMessage message : messagesToCover) {
      prompt.append(render(message)).append('\n');
    }
    prompt.append("\n## 输出要求\n摘要不超过 ");
    prompt.append(maxSummaryTokens);
    prompt.append(" tokens，必要时压缩低价值寒暄。\n");
    String requestContent = prompt.toString();
    if (requestContent.length() > REQUEST_LIMIT) {
      requestContent = requestContent.substring(0, REQUEST_LIMIT);
    }
    ProviderRequest request = new ProviderRequest(requestContent, List.of());
    String runId = RunContext.currentRunId();
    Profile callProfile = effectiveProfile(profile);
    try {
      ProviderResponse response = providerService.chat(session.id(), callProfile, request);
      String text =
          response == null || response.content() == null ? "" : response.content().strip();
      if (text.isEmpty()) {
        return new SummaryGenerationResult(false, null, 0, null, "摘要模型返回空内容");
      }
      return new SummaryGenerationResult(true, text, estimateTokens(text), null, null);
    } catch (ProviderFailureException failure) {
      LOG.warn(
          "会话摘要失败，沿用最近有效摘要或有界裁剪：sessionId={} runId={} coveredUntil={}",
          safe(session.id()),
          safe(runId),
          targetCoveredUntilIndex);
      return new SummaryGenerationResult(false, null, 0, null, safeMessage(failure.getMessage()));
    } catch (RuntimeException failure) {
      LOG.warn("会话摘要异常，沿用最近有效摘要或有界裁剪：sessionId={} runId={}", safe(session.id()), safe(runId));
      return new SummaryGenerationResult(false, null, 0, null, safeMessage(failure.getMessage()));
    }
  }

  /** 摘要专用 provider / model 均非空时覆盖为临时 Profile，否则复用当前 Agent 配置。 */
  private Profile effectiveProfile(Profile profile) {
    if (summaryProvider.isBlank() || summaryModel.isBlank()) {
      return profile;
    }
    return new Profile(
        profile.name(),
        profile.description(),
        profile.identity(),
        new Profile.ProviderRef(
            summaryProvider,
            summaryModel,
            profile.provider() == null ? null : profile.provider().temperature()),
        profile.tools(),
        profile.mcpServers(),
        profile.channels(),
        profile.schedules(),
        profile.bootstrap(),
        profile.settings());
  }

  /** 摘要正文的粗略 token 估算（失败路径也要落 {@code summary_tokens}，这里与核心估算器保持同一量级即可）。 */
  static int estimateTokens(String text) {
    return text == null ? 0 : Math.max(1, (int) Math.ceil(text.length() / 2.0));
  }

  private static String summaryText(SessionSummary previous) {
    return previous == null ? null : previous.summaryText();
  }

  private static int previousActiveTokens(SessionSummary previous) {
    return previous == null ? 0 : previous.summaryTokens();
  }

  private static String render(SessionMessage message) {
    return switch (message.role()) {
      case USER -> "User: " + text(message.content());
      case ASSISTANT -> "Assistant: " + text(message.content());
        // 044：摘要请求同样不携带版本元信息（机读数据对压缩没有价值）。
      case TOOL ->
          "Tool["
              + text(message.toolName())
              + "]: "
              + StaleReadNotice.stripMeta(text(message.content()));
    };
  }

  private static String text(String value) {
    return value == null ? "" : value;
  }

  private static String safeMessage(String message) {
    if (message == null || message.isBlank()) {
      return "摘要调用失败";
    }
    String cleaned = message.replaceAll("[\r\n]", "_");
    return cleaned.length() > 1000 ? cleaned.substring(0, 1000) : cleaned;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
