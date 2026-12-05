package com.sableos.memory.extraction;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryCorrelationIds;
import com.sableos.core.memory.MemoryExtractionConfig;
import com.sableos.core.memory.MemoryExtractor;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.SensitiveExtractionPolicy;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.trace.TraceContext;
import com.sableos.storage.LlmCall;
import com.sableos.storage.LlmCallRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 终态后有界异步候选提取实现（027）。
 *
 * <p><b>确认前正式写入为零</b>：本类只写 {@code memory_candidates}，绝不调用 {@code LongTermMemoryStore}。
 *
 * <p><b>资格门禁</b>（不可被 Agent 配置绕过）：实例级总开关关闭、Agent 未启用、非 {@code COMPLETED}、{@code RunMode.PREFLIGHT}、
 * 渠道 / 可见性不在允许范围，一律跳过并记可读原因。
 *
 * <p><b>独立审计</b>：提取调用走既有 {@link ProviderService#chat}（空工具列表、{@code
 * internalToolExecutionEnabled(false)} 由 provider 侧固定），自动落 {@code llm_calls}；随后读该会话最新一条审计行回填 {@code
 * extraction_llm_call_id}。
 *
 * <p><b>异常隔离</b>：提交与执行路径的一切异常都只记日志，绝不回流主运行。
 */
public class LlmMemoryExtractor implements MemoryExtractor {

  private static final Logger LOG = LoggerFactory.getLogger(LlmMemoryExtractor.class);

  private static final String UNPROTECTED = "unprotected";
  private static final String PROTECTED = "protected";
  private static final int MAX_SUMMARY_LENGTH = 2000;
  private static final int MAX_CONVERSATION_CHARS = 6000;

  /** 常见凭据形状：命中即按策略跳过或脱敏。 */
  private static final Pattern SENSITIVE =
      Pattern.compile(
          "(?i)(sk-[A-Za-z0-9_\\-]{12,}|gh[pousr]_[A-Za-z0-9]{16,}|AKIA[0-9A-Z]{16}"
              + "|(api[_-]?key|secret|token|password|passwd|access[_-]?key)\\s*[:=]\\s*\\S+"
              + "|-----BEGIN [A-Z ]*PRIVATE KEY-----)");

  private final MemoryCandidateStore candidateStore;
  private final ProviderService providerService;
  private final MemoryExtractionExecutor executor;
  private final MemoryExtractionProperties properties;
  private final SensitiveDataSanitizer sanitizer;
  private final LlmCallRepository llmCallRepository;
  private final Clock clock;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用，本类不暴露它们也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public LlmMemoryExtractor(
      MemoryCandidateStore candidateStore,
      ProviderService providerService,
      MemoryExtractionExecutor executor,
      MemoryExtractionProperties properties,
      SensitiveDataSanitizer sanitizer,
      LlmCallRepository llmCallRepository,
      Clock clock) {
    this.candidateStore = Objects.requireNonNull(candidateStore, "candidateStore 不能为空");
    this.providerService = Objects.requireNonNull(providerService, "providerService 不能为空");
    this.executor = Objects.requireNonNull(executor, "executor 不能为空");
    this.properties = properties == null ? MemoryExtractionProperties.defaults() : properties;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.llmCallRepository = llmCallRepository;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public SubmitOutcome submitAsync(ExtractionRequest request) {
    SubmitOutcome gate = gate(request);
    if (gate != null) {
      return gate;
    }
    RuntimeContextSnapshot snapshot;
    String traceId = TraceContext.traceId();
    String runId = request.runId();
    try {
      snapshot = RuntimeContextSnapshot.capture();
    } catch (RuntimeException captureFailure) {
      LOG.warn("记忆提取上下文捕获失败（已隔离）：runId={}", safe(runId));
      return SubmitOutcome.SKIPPED_SCOPE_EXCLUDED;
    }
    boolean accepted;
    try {
      accepted = executor.submit(snapshot, () -> executeGuarded(request, traceId));
    } catch (RuntimeException submitFailure) {
      LOG.warn("记忆提取提交失败（已隔离）：runId={}", safe(runId));
      return SubmitOutcome.SKIPPED_QUEUE_FULL;
    }
    return MemoryExtractionExecutor.toOutcome(accepted);
  }

  @Override
  public List<MemoryCandidate> extractNow(ExtractionRequest request) {
    SubmitOutcome gate = gate(request);
    if (gate != null) {
      return List.of();
    }
    String traceId = TraceContext.traceId();
    return executeGuarded(request, traceId);
  }

  /** 门禁：返回非 null 表示应跳过。 */
  private SubmitOutcome gate(ExtractionRequest request) {
    if (request == null || request.profile() == null || request.sessionSnapshot() == null) {
      return SubmitOutcome.SKIPPED_SCOPE_EXCLUDED;
    }
    if (!properties.enabled()) {
      return SubmitOutcome.SKIPPED_DISABLED;
    }
    Profile profile = request.profile();
    MemoryExtractionConfig config = profile.memoryExtraction();
    if (config == null || !config.enabled()) {
      return SubmitOutcome.SKIPPED_DISABLED;
    }
    if (request.runMode() == RunMode.PREFLIGHT) {
      return SubmitOutcome.SKIPPED_PREFLIGHT;
    }
    if (request.terminalStatus() != RunStatus.COMPLETED) {
      return SubmitOutcome.SKIPPED_NON_COMPLETED;
    }
    Session session = request.sessionSnapshot();
    if (!channelAllowed(config, session.channel())) {
      return SubmitOutcome.SKIPPED_SCOPE_EXCLUDED;
    }
    String visibility =
        session.visibility() == com.sableos.core.security.SessionVisibility.PROTECTED
            ? PROTECTED
            : UNPROTECTED;
    if (!visibilityAllowed(config, visibility)) {
      return SubmitOutcome.SKIPPED_SCOPE_EXCLUDED;
    }
    return null;
  }

  private static boolean channelAllowed(MemoryExtractionConfig config, String channel) {
    if (config.allowedChannels().isEmpty()) {
      return true;
    }
    return channel != null && config.allowedChannels().contains(channel);
  }

  /**
   * 可见性白名单判定。
   *
   * <p>{@code equalsIgnoreCase} 在此只比较 {@code protected} / {@code unprotected} 两个 ASCII 常量，
   * 不参与任何安全边界判定（真正的鉴权在 {@code AccessAuthorizer}）——SpotBugs {@code IMPROPER_UNICODE} 属误判。
   */
  @SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：只比较 protected / unprotected 两个 ASCII 字面量，不承担安全判定；"
              + "真正的会话可见性鉴权在 AccessAuthorizer。撤销条件：改用归一化结果做权限比较。")
  private static boolean visibilityAllowed(MemoryExtractionConfig config, String visibility) {
    if (config.allowedVisibilities().isEmpty()) {
      return true;
    }
    for (String allowed : config.allowedVisibilities()) {
      if (allowed.equalsIgnoreCase(visibility)) {
        return true;
      }
    }
    return false;
  }

  /** 后台执行入口：吞掉一切异常，绝不回流主运行。 */
  private List<MemoryCandidate> executeGuarded(ExtractionRequest request, String traceId) {
    try {
      return execute(request, traceId);
    } catch (Throwable extractionFailure) {
      LOG.warn(
          "记忆候选提取失败（已隔离，不影响主运行终态）：runId={} reason={}",
          safe(request == null ? null : request.runId()),
          safe(describe(extractionFailure)));
      return List.of();
    }
  }

  private List<MemoryCandidate> execute(ExtractionRequest request, String traceId) {
    Session session = request.sessionSnapshot();
    Profile profile = request.profile();
    String conversation = renderConversation(session);
    if (conversation.isBlank()) {
      return List.of();
    }
    int maxCandidates = request.profile().memoryExtraction().maxCandidatesPerRun();
    String prompt = ExtractionPromptTemplates.build(conversation, maxCandidates);
    ProviderRequest providerRequest = new ProviderRequest(prompt, List.of());
    Profile callProfile = extractionProfile(profile);
    ProviderResponse response = callWithTimeout(session.id(), callProfile, providerRequest);
    if (response == null || response.content() == null || response.content().isBlank()) {
      return List.of();
    }
    List<ExtractedFact> facts = ExtractionPromptTemplates.parse(response.content());
    if (facts.isEmpty()) {
      return List.of();
    }
    Long llmCallId = latestLlmCallId(session.id());
    Instant now = clock.instant();
    List<MemoryCandidate> persisted = new ArrayList<>();
    int accepted = 0;
    for (ExtractedFact fact : facts) {
      if (accepted >= maxCandidates) {
        break;
      }
      MemoryCandidate candidate = toCandidate(fact, session, profile, llmCallId, traceId, now);
      if (candidate == null) {
        continue;
      }
      try {
        candidateStore.insert(candidate);
        persisted.add(candidate);
        accepted++;
      } catch (RuntimeException insertFailure) {
        LOG.warn("候选入库失败（已隔离）：sessionId={}", safe(session.id()));
      }
    }
    return List.copyOf(persisted);
  }

  /**
   * 有界执行一次提取调用：{@code sableos.memory.extraction.timeout} 到点即中断并返回 null。
   *
   * <p>没有超时时，挂死的上游会长期占住提取工作线程（默认只有 4 条），把后续所有会话的候选都饿死。
   */
  private ProviderResponse callWithTimeout(
      String sessionId, Profile callProfile, ProviderRequest request) {
    java.time.Duration timeout = properties.timeout();
    if (timeout == null || timeout.isNegative() || timeout.isZero()) {
      return providerService.chat(sessionId, callProfile, request);
    }
    // 提取路径自带超时，不再叠加主运行的取消令牌（两者语义不同：主运行可能已终结）。
    java.util.concurrent.CompletableFuture<ProviderResponse> future =
        new java.util.concurrent.CompletableFuture<>();
    Thread worker =
        Thread.ofVirtual()
            .name("sableos-memory-extract-call")
            .start(
                () -> {
                  try {
                    future.complete(providerService.chat(sessionId, callProfile, request));
                  } catch (Throwable callFailure) {
                    future.completeExceptionally(callFailure);
                  }
                });
    try {
      return future.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
    } catch (java.util.concurrent.TimeoutException timeoutFailure) {
      worker.interrupt();
      future.cancel(true);
      LOG.warn("记忆提取调用超时（已中断）：sessionId={}", safe(sessionId));
      return null;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      future.cancel(true);
      return null;
    } catch (java.util.concurrent.ExecutionException executionFailure) {
      Throwable cause = executionFailure.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw new IllegalStateException("记忆提取调用失败", cause);
    }
  }

  /** 把一条提取结果转成候选；敏感命中按策略跳过或脱敏标记。返回 null 表示跳过。 */
  private MemoryCandidate toCandidate(
      ExtractedFact fact,
      Session session,
      Profile profile,
      Long llmCallId,
      String traceId,
      Instant now) {
    String summary = truncate(fact.summary() == null ? "" : fact.summary().strip());
    if (summary.isEmpty()) {
      return null;
    }
    SensitiveExtractionPolicy policy = profile.memoryExtraction().sensitivePolicy();
    boolean sensitive = SENSITIVE.matcher(summary).find() || sanitizer.sanitize(summary).redacted();
    if (sensitive) {
      if (policy == SensitiveExtractionPolicy.SKIP) {
        LOG.info("候选命中敏感策略被跳过：profile={}", safe(profile.name()));
        return null;
      }
      summary = sanitizer.sanitize(summary).text();
    }
    MemoryFactScope suggestedScope =
        fact.suggestedScope() == null ? MemoryFactScope.ARCHIVAL : fact.suggestedScope();
    String fingerprint =
        MemoryCorrelationIds.factFingerprint(profile.name(), suggestedScope, summary);
    Instant suggestedExpiresAt = suggestedExpiry(profile, fact.ttlDays(), now);
    String visibility =
        session.visibility() == com.sableos.core.security.SessionVisibility.PROTECTED
            ? PROTECTED
            : UNPROTECTED;
    return new MemoryCandidate(
        com.sableos.core.memory.MemoryCandidateIds.newCandidateId(),
        profile.name(),
        null,
        session.id() == null ? "" : session.id(),
        session.ownerPrincipalId(),
        visibility,
        llmCallId,
        traceId,
        summary,
        null,
        fact.category(),
        suggestedScope,
        null,
        fingerprint,
        null,
        CandidateStatus.PENDING,
        CandidateWriteStage.NONE,
        null,
        sensitive,
        sensitive ? "SENSITIVE_CONTENT_REDACTED" : null,
        0,
        suggestedExpiresAt,
        suggestedExpiresAt,
        null,
        null,
        now,
        now);
  }

  private Instant suggestedExpiry(Profile profile, Integer ttlDays, Instant now) {
    Integer effectiveTtl = ttlDays != null ? ttlDays : profile.memoryExtraction().defaultTtlDays();
    if (effectiveTtl == null || effectiveTtl <= 0) {
      return null;
    }
    return now.plus(effectiveTtl, ChronoUnit.DAYS);
  }

  /** 提取专用 Profile：显式 provider / model 覆盖，否则沿用该 Agent 自身显式映射（不做类型扫描）。 */
  private Profile extractionProfile(Profile profile) {
    String provider =
        properties.provider().isBlank()
            ? profile.memoryExtraction().providerName()
            : properties.provider();
    String model =
        properties.model().isBlank() ? profile.memoryExtraction().model() : properties.model();
    boolean providerMissing = provider == null || provider.isBlank();
    boolean modelMissing = model == null || model.isBlank();
    if (providerMissing && modelMissing) {
      return profile;
    }
    Profile.ProviderRef base = profile.provider();
    String resolvedProvider = providerMissing ? base.name() : provider;
    String resolvedModel = modelMissing ? base.model() : model;
    return new Profile(
        profile.name(),
        profile.description(),
        profile.identity(),
        new Profile.ProviderRef(resolvedProvider, resolvedModel, base.temperature()),
        profile.tools(),
        profile.mcpServers(),
        profile.channels(),
        profile.schedules(),
        profile.bootstrap(),
        profile.settings(),
        profile.toolDiscovery(),
        profile.delegation(),
        profile.memoryExtraction());
  }

  private Long latestLlmCallId(String sessionId) {
    if (llmCallRepository == null || sessionId == null || sessionId.isBlank()) {
      return null;
    }
    try {
      return llmCallRepository
          .findTopBySessionIdOrderByIdDesc(sessionId)
          .map(LlmCall::getId)
          .orElse(null);
    } catch (RuntimeException readFailure) {
      return null;
    }
  }

  /** 会话正文渲染：只带用户与助手文本，工具结果截断，整体限制长度。 */
  private static String renderConversation(Session session) {
    StringBuilder builder = new StringBuilder();
    for (SessionMessage message : session.messages()) {
      String label;
      if (message.role() == MessageRole.USER) {
        label = "User: ";
      } else if (message.role() == MessageRole.ASSISTANT) {
        label = "Assistant: ";
      } else {
        continue;
      }
      String content = message.content() == null ? "" : message.content();
      if (content.isBlank()) {
        continue;
      }
      builder.append(label).append(content).append('\n');
      if (builder.length() >= MAX_CONVERSATION_CHARS) {
        break;
      }
    }
    String conversation = builder.toString();
    return conversation.length() > MAX_CONVERSATION_CHARS
        ? conversation.substring(0, MAX_CONVERSATION_CHARS)
        : conversation;
  }

  private static String truncate(String value) {
    return value.length() > MAX_SUMMARY_LENGTH ? value.substring(0, MAX_SUMMARY_LENGTH) : value;
  }

  private static String describe(Throwable failure) {
    String message = failure.getMessage();
    if (message == null || message.isBlank()) {
      return failure.getClass().getSimpleName().toLowerCase(Locale.ROOT);
    }
    return message;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 供装配层判断是否启用（实例级总开关）。 */
  public boolean enabled() {
    return properties.enabled();
  }
}
