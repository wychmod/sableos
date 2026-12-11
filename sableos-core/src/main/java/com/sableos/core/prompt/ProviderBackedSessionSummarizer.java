package com.sableos.core.prompt;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.run.RunContext;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import java.util.ArrayList;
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
 * <p><b>047：摘要请求按摘要模型的窗口组包</b>。019 的实现先把「已有摘要 + 全部待覆盖消息」拼成一段文本，再按 {@code REQUEST_LIMIT}
 * 字符硬截断——截断点既可能落在半条消息中间，也可能落在 {@code ASSISTANT(toolCalls)} 与其 {@code TOOL}
 * 结果之间，于是「摘要覆盖到哪里」与「模型实际收到什么」对不上。现在改为：
 *
 * <ol>
 *   <li>用<b>摘要实际使用的 provider / model</b> 解析窗口，扣掉预留输出（至少 {@code maxSummaryTokens}）；
 *   <li>剩余输入预算里先扣固定说明 + 已有摘要 + 输出要求；
 *   <li>把待覆盖消息按 {@link HistoryUnit} 切成<b>不可分单元</b>，按顺序取能容纳的<b>连续前缀</b>——装不下整组即停，绝不拆散工具配对；
 *   <li>只有被选中的单元才进请求；{@link SummaryGenerationResult#coveredMessageCount()} 告诉调用方实际覆盖了多少条消息。
 * </ol>
 *
 * <p>一个完整单元都装不下时返回失败（调用方沿用原覆盖边界），不做任何截断后仍强行发送的降级。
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

  /** 装不下任何完整历史单元时的失败原因（不含任何历史正文）。 */
  static final String NO_UNIT_FITS_MESSAGE = "摘要模型窗口装不下任何完整历史单元，本次不推进覆盖边界";

  private final ProviderService providerService;
  private final String summaryProvider;
  private final String summaryModel;
  private final ContextBudgetPolicy policy;
  private final TokenEstimator estimator;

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
    this(providerService, summaryProvider, summaryModel, null, null);
  }

  /**
   * 047 完整装配：额外注入预算策略与估算器，用于按<b>摘要模型</b>的窗口计算输入预算。
   *
   * <p>两者均可为 null（轻量装配 / 单测）：此时退回 {@link ContextBudgetPolicy#defaults()} 与对应的 {@link
   * CalibratingTokenEstimator}，仍按窗口预算组包，不做字符硬截断。
   *
   * @param providerService 模型调用统一入口
   * @param summaryProvider 摘要专用 provider 名（空白 = 复用 Agent 配置）
   * @param summaryModel 摘要专用模型名（空白 = 复用 Agent 配置）
   * @param policy 预算策略（可空）
   * @param estimator token 估算器（可空）
   */
  public ProviderBackedSessionSummarizer(
      ProviderService providerService,
      String summaryProvider,
      String summaryModel,
      ContextBudgetPolicy policy,
      TokenEstimator estimator) {
    this.providerService = Objects.requireNonNull(providerService, "providerService 不能为空");
    this.summaryProvider = summaryProvider == null ? "" : summaryProvider.trim();
    this.summaryModel = summaryModel == null ? "" : summaryModel.trim();
    this.policy = policy == null ? ContextBudgetPolicy.defaults() : policy;
    this.estimator = estimator == null ? new CalibratingTokenEstimator(this.policy) : estimator;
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
          true, summaryText(previousActive), previousActiveTokens(previousActive), null, null, 0);
    }
    Profile callProfile = effectiveProfile(profile);
    String providerName = providerName(callProfile);
    String modelName = modelName(callProfile);
    int outputReserve = Math.max(1, maxSummaryTokens);

    String fixedHead = fixedHead(previousActive);
    String fixedTail = outputRequirement(maxSummaryTokens);
    int fixedTokens =
        estimated(providerName, modelName, fixedHead)
            + estimated(providerName, modelName, fixedTail);
    int inputBudget = inputBudget(providerName, modelName, outputReserve);
    int remaining = inputBudget - fixedTokens;

    List<HistoryUnit> units = HistoryUnit.slice(messagesToCover);
    List<HistoryUnit> selected = new ArrayList<>();
    int used = 0;
    for (HistoryUnit unit : units) {
      int unitTokens = estimated(providerName, modelName, render(unit));
      if (used + unitTokens > remaining) {
        // 047：整组装不下就停——不跳过、不拆分，保证覆盖范围是一段连续完整单元。
        break;
      }
      selected.add(unit);
      used += unitTokens;
    }
    if (selected.isEmpty()) {
      LOG.warn(
          "会话摘要跳过：摘要模型窗口装不下任何完整历史单元 sessionId={} runId={} provider={} model={} budget={} fixed={} units={}",
          safe(session.id()),
          safe(RunContext.currentRunId()),
          safe(providerName),
          safe(modelName),
          inputBudget,
          fixedTokens,
          units.size());
      return new SummaryGenerationResult(false, null, 0, null, NO_UNIT_FITS_MESSAGE, 0);
    }

    List<SessionMessage> covered = new ArrayList<>();
    for (HistoryUnit unit : selected) {
      covered.addAll(unit.messages());
    }
    int coveredMessageCount = covered.size();
    String requestContent = fixedHead + render(selected) + fixedTail;
    ProviderRequest request = new ProviderRequest(requestContent, List.of());
    String runId = RunContext.currentRunId();
    try {
      ProviderResponse response = providerService.chat(session.id(), callProfile, request);
      String text =
          response == null || response.content() == null ? "" : response.content().strip();
      if (text.isEmpty()) {
        return new SummaryGenerationResult(false, null, 0, null, "摘要模型返回空内容", 0);
      }
      return new SummaryGenerationResult(
          true, text, estimateTokens(text), null, null, coveredMessageCount);
    } catch (ProviderFailureException failure) {
      LOG.warn(
          "会话摘要失败，沿用最近有效摘要或有界裁剪：sessionId={} runId={} coveredUntil={} coveredMessages={}",
          safe(session.id()),
          safe(runId),
          targetCoveredUntilIndex,
          coveredMessageCount);
      return new SummaryGenerationResult(
          false, null, 0, null, safeMessage(failure.getMessage()), 0);
    } catch (RuntimeException failure) {
      LOG.warn("会话摘要异常，沿用最近有效摘要或有界裁剪：sessionId={} runId={}", safe(session.id()), safe(runId));
      return new SummaryGenerationResult(
          false, null, 0, null, safeMessage(failure.getMessage()), 0);
    }
  }

  /** 可用输入预算 = 模型窗口 − max(预留输出, 摘要目标 token)；为负时按 0 处理。 */
  private int inputBudget(String providerName, String modelName, int outputReserve) {
    ContextBudgetPolicy.EffectiveWindow window = policy.effectiveWindow(providerName, modelName);
    int reserve = Math.max(window.reservedOutputTokens(), outputReserve);
    return Math.max(0, window.windowTokens() - reserve);
  }

  /** 固定前言 + 已有摘要段（两者都计入预算）。 */
  private static String fixedHead(SessionSummary previousActive) {
    StringBuilder out = new StringBuilder(INSTRUCTION.length() + 64);
    out.append(INSTRUCTION);
    out.append("\n\n## 已有摘要（可能为空）\n");
    out.append(
        previousActive == null || previousActive.summaryText() == null
            ? "（无）"
            : previousActive.summaryText());
    out.append("\n\n## 新增待覆盖对话\n");
    return out.toString();
  }

  /** 输出要求段（计入预算，避免「固定说明 + 已有摘要」把输出空间吃干净）。 */
  private static String outputRequirement(int maxSummaryTokens) {
    return "\n## 输出要求\n摘要不超过 " + maxSummaryTokens + " tokens，必要时压缩低价值寒暄。\n";
  }

  private int estimated(String providerName, String modelName, String text) {
    return estimator.estimateText(providerName, modelName, text);
  }

  /** 把一段（连续的）历史单元渲染为摘要请求里的对话正文。 */
  private static String render(List<HistoryUnit> units) {
    StringBuilder out = new StringBuilder();
    for (HistoryUnit unit : units) {
      out.append(render(unit)).append('\n');
    }
    return out.toString();
  }

  private static String render(HistoryUnit unit) {
    StringBuilder out = new StringBuilder();
    for (SessionMessage message : unit.messages()) {
      if (out.length() > 0) {
        out.append('\n');
      }
      out.append(render(message));
    }
    return out.toString();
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

  private static String providerName(Profile profile) {
    return profile.provider() == null ? null : profile.provider().name();
  }

  private static String modelName(Profile profile) {
    return profile.provider() == null ? null : profile.provider().model();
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
