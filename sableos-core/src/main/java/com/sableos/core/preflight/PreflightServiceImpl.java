package com.sableos.core.preflight;

import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunIds;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 试跑受理与报告查询的默认实现（{@code contracts/preflight-core.md} §1）。
 *
 * <p>固定顺序：先 {@code requireAuthenticated}、再 {@code requireAgentAdmin}、然后校验 Agent 已登记；捕获配置快照后建立
 * 受保护的独立临时会话，由 018 以 {@code PREFLIGHT} / {@code web_preflight} 受理，最后在受理事务成功之后才提交执行线程。
 * 任何前置失败都不会产生已接受的试跑。
 */
@SuppressFBWarnings(
    value = {"EI_EXPOSE_REP2", "EI_EXPOSE_REP"},
    justification =
        "确认误报：授权器、注册表、加载器、会话存储、协调器、试跑存储、受理端口、AgentService 与报告组装器都是注入的"
            + "共享协作者；本类不返回它们，也不暴露其内部集合。快照 record 在构造时已固化为不可变字段。"
            + "撤销条件：新增暴露上述字段的 getter 或 public 字段。")
public final class PreflightServiceImpl implements PreflightService {

  private static final Logger LOG = LoggerFactory.getLogger(PreflightServiceImpl.class);
  private static final int MAX_MESSAGE_CHARS = 32768;
  private static final int CONFIG_VERSION_BYTES = 8;

  private final AccessAuthorizer authorizer;
  private final ProfileRegistry profiles;
  private final ContextLoader contextLoader;
  private final SessionManager sessions;
  private final RunCoordinator coordinator;
  private final PreflightStore store;
  private final PreflightAcceptancePort acceptancePort;
  private final AgentService agentService;
  private final PreflightPolicy policy;
  private final PreflightReportAssembler assembler;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;

  public PreflightServiceImpl(
      AccessAuthorizer authorizer,
      ProfileRegistry profiles,
      ContextLoader contextLoader,
      SessionManager sessions,
      RunCoordinator coordinator,
      PreflightStore store,
      AgentService agentService,
      PreflightPolicy policy,
      PreflightReportAssembler assembler,
      Clock clock) {
    this(
        authorizer,
        profiles,
        contextLoader,
        sessions,
        coordinator,
        store,
        new DefaultPreflightAcceptancePort(coordinator, store, sessions),
        agentService,
        policy,
        assembler,
        new SensitiveDataSanitizer(List.of()),
        clock);
  }

  public PreflightServiceImpl(
      AccessAuthorizer authorizer,
      ProfileRegistry profiles,
      ContextLoader contextLoader,
      SessionManager sessions,
      RunCoordinator coordinator,
      PreflightStore store,
      PreflightAcceptancePort acceptancePort,
      AgentService agentService,
      PreflightPolicy policy,
      PreflightReportAssembler assembler,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this.authorizer = authorizer;
    this.profiles = profiles;
    this.contextLoader = contextLoader;
    this.sessions = sessions;
    this.coordinator = coordinator;
    this.store = store;
    this.acceptancePort = acceptancePort;
    this.agentService = agentService;
    this.policy = policy;
    this.assembler = assembler;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /** 便捷构造：按 018 审计与 029 Hook 审计自行组装报告组装器。 */
  public static PreflightServiceImpl create(
      AccessAuthorizer authorizer,
      ProfileRegistry profiles,
      ContextLoader contextLoader,
      SessionManager sessions,
      RunCoordinator coordinator,
      PreflightStore store,
      PreflightAcceptancePort acceptancePort,
      AgentService agentService,
      PreflightPolicy policy,
      RunAuditReader auditReader,
      HookExecutionAuditor hookAuditor,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    SensitiveDataSanitizer effective =
        sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    PreflightReportAssembler assembler =
        new PreflightReportAssembler(
            coordinator,
            store,
            auditReader,
            hookAuditor,
            effective,
            clock,
            (runId, sessionId) -> lastAssistantOutput(sessions, sessionId));
    return new PreflightServiceImpl(
        authorizer,
        profiles,
        contextLoader,
        sessions,
        coordinator,
        store,
        acceptancePort,
        agentService,
        policy,
        assembler,
        effective,
        clock);
  }

  /**
   * 受理结果：018 运行记录 + 受理时采用的配置版本。
   *
   * @param record 018 运行记录（状态 {@code ACCEPTED}）
   * @param configVersion 不透明配置版本
   */
  public record StartedRun(RunRecord record, String configVersion) {}

  @Override
  public RunRecord start(Principal principal, String profileName, String message) {
    return startDetailed(principal, profileName, message).record();
  }

  /** 带配置版本的受理（Web 202 响应需要展示 {@code configVersion}）。 */
  public StartedRun startDetailed(Principal principal, String profileName, String message) {
    // 实现在原有 start 主体中返回 StartedRun；start 只取 record 保持接口稳定。
    return startWithDetails(principal, profileName, message);
  }

  private StartedRun startWithDetails(Principal principal, String profileName, String message) {
    Principal actor = authorizer.requireAuthenticated(principal);
    if (!com.sableos.core.agent.AgentStore.isValidName(profileName)) {
      throw new IllegalArgumentException("非法的 Agent 名");
    }
    authorizer.requireAgentAdmin(actor, profileName);
    if (message == null || message.isBlank()) {
      throw new IllegalArgumentException("试跑指令不能为空");
    }
    if (message.length() > MAX_MESSAGE_CHARS) {
      throw new IllegalArgumentException("试跑指令过长");
    }
    Profile profile = profiles.get(profileName);
    if (profile == null) {
      throw new PreflightTargetNotFoundException(profileName);
    }
    PreflightConfigSnapshot snapshot = capture(profile);
    String runId = RunIds.newRunId();
    PreflightRun extension =
        PreflightRun.accepted(runId, snapshot, policy.revision(), clock.instant());
    PreflightAcceptancePort.Accepted accepted =
        acceptancePort.accept(
            new PreflightAcceptancePort.Acceptance(
                runId,
                extension,
                () ->
                    sessions.openOwned(
                        PreflightSessions.CHANNEL,
                        actor.id(),
                        profileName,
                        SessionManager.OpenIntent.NEW,
                        actor.id(),
                        SessionVisibility.PROTECTED),
                session ->
                    new RunCoordinator.Request(
                        session.id(),
                        profileName,
                        RunCoordinator.PREFLIGHT_ENTRY_POINT,
                        RunMode.PREFLIGHT,
                        actor.id(),
                        TraceContext.traceId(),
                        preflightTimeout(),
                        null)));
    Session session = accepted.session();
    RunRecord record = accepted.record();
    if (session == null || session.id() == null || record == null) {
      throw new IllegalStateException("试跑受理结果不完整");
    }
    // 先发布 ACCEPTED 再提交执行线程：执行器一启动就可能发 TOOL_STARTED 等事件，
    // 若此时 seq 尚未归零，事件序号会从错误基线开始，订阅端只看到尾部。
    RuntimeContextSnapshot runtime =
        new RuntimeContextSnapshot(
            TraceContext.snapshot(),
            snapshot.profile(),
            snapshot.profile().name(),
            actor,
            coordinator.context(runId),
            null);
    coordinator.publishAccepted(runId);
    Thread.ofVirtual()
        .name("sableos-preflight-" + runId)
        .start(() -> execute(runId, session, message, runtime));
    return new StartedRun(record, snapshot.configVersion());
  }

  @Override
  public PreflightReport get(Principal principal, String profileName, String runId) {
    Principal actor = authorizer.requireAuthenticated(principal);
    if (!com.sableos.core.agent.AgentStore.isValidName(profileName)) {
      throw new IllegalArgumentException("非法的 Agent 名");
    }
    authorizer.requireAgentAdmin(actor, profileName);
    if (profiles.get(profileName) == null) {
      // 草稿 / 已注销 Agent 没有可读的试跑；目标存在与否已在授权之后，安全摘要统一为 404。
      throw new PreflightTargetNotFoundException(profileName);
    }
    RunRecord run =
        coordinator
            .find(runId)
            .orElseThrow(() -> new com.sableos.core.run.RunNotFoundException(runId));
    if (run.mode() != RunMode.PREFLIGHT || !profileName.equals(run.profileName())) {
      throw new com.sableos.core.run.RunNotFoundException(runId);
    }
    authorizer.requireRunAccess(actor, run, com.sableos.core.security.RunAction.READ);
    return assembler.assemble(runId);
  }

  private void execute(
      String runId, Session session, String message, RuntimeContextSnapshot runtime) {
    RecordingSink sink = new RecordingSink(runId);
    try (RuntimeContextSnapshot.Scope ignored = runtime.openInCurrentThread();
        PreflightRuntime.Scope sinkScope = PreflightRuntime.open(sink)) {
      agentService.process(session, message);
    } catch (Throwable failure) {
      LOG.warn(
          "试跑执行失败（终态由 018 收敛）：runId={} reason={}",
          safe(runId),
          sanitizer.sanitizeForLog(failure.getMessage()));
      coordinator.fail(runId, failure);
    } finally {
      sink.flush();
    }
  }

  private PreflightConfigSnapshot capture(Profile profile) {
    Instant observedAt = clock.instant();
    String staticContext;
    try {
      staticContext = contextLoader.systemPrompt(profile);
    } catch (com.sableos.core.context.ContextRuleFileTooLargeException tooLarge) {
      // 046：规则文件超限要原样上抛，保留「相对路径 + 上限」与稳定错误码，不被折成「配置无法读取」。
      throw tooLarge;
    } catch (RuntimeException unavailable) {
      throw new IllegalStateException("Agent 配置无法读取，试跑无法开始", unavailable);
    }
    return new PreflightConfigSnapshot(
        profile, staticContext, configVersion(profile, staticContext), observedAt);
  }

  /**
   * 不透明配置版本：只对 Profile 结构字段与净化后的静态上下文取摘要。
   *
   * <p>静态上下文先经 {@link SensitiveDataSanitizer} 脱敏，再把整条 URL 替换为占位符——URL 里的凭据与可变目标既不入库
   * 也不参与版本号。版本号只暴露摘要，原始密钥不落库。
   */
  private String configVersion(Profile profile, String staticContext) {
    String sanitized = sanitizer.sanitize(staticContext == null ? "" : staticContext).text();
    String withoutUrls = sanitized.replaceAll("https?://\\S+", "[URL]");
    String material = profile.toString() + "\u0000" + withoutUrls;
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(material.getBytes(StandardCharsets.UTF_8));
      return "cfg_" + hex(hash, CONFIG_VERSION_BYTES);
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("SHA-256 不可用，无法生成配置版本", missing);
    }
  }

  private static String hex(byte[] bytes, int length) {
    char[] digits = "0123456789abcdef".toCharArray();
    StringBuilder builder = new StringBuilder(length * 2);
    for (int i = 0; i < length && i < bytes.length; i++) {
      int value = bytes[i] & 0xFF;
      builder.append(digits[value >>> 4]).append(digits[value & 0x0F]);
    }
    return builder.toString();
  }

  private Duration preflightTimeout() {
    Duration budget = coordinator.defaultTimeout();
    if (budget == null || budget.isNegative() || budget.isZero()) {
      budget = RunCoordinator.PREFLIGHT_MAX_TIMEOUT;
    }
    Duration capped =
        budget.compareTo(RunCoordinator.PREFLIGHT_MAX_TIMEOUT) <= 0
            ? budget
            : RunCoordinator.PREFLIGHT_MAX_TIMEOUT;
    // 契约要求「以现有 018 运行预算和 60 秒中的较小值计算 deadline」；018 默认预算本身也是 60 秒，
    // 但协调器可能被部署配置放宽，收窄到 60 秒后不能回落到更宽的默认值。
    return capped.compareTo(RunCoordinator.DEFAULT_TIMEOUT) <= 0
        ? capped
        : RunCoordinator.DEFAULT_TIMEOUT;
  }

  private static String lastAssistantOutput(SessionManager sessions, String sessionId) {
    if (sessions == null || sessionId == null || sessionId.isBlank()) {
      return null;
    }
    try {
      return sessions.get(sessionId).map(PreflightServiceImpl::lastAssistantContent).orElse(null);
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static String lastAssistantContent(Session session) {
    List<SessionMessage> messages = session.messages();
    for (int index = messages.size() - 1; index >= 0; index--) {
      SessionMessage message = messages.get(index);
      if (message.role() == com.sableos.core.session.MessageRole.ASSISTANT
          && message.content() != null
          && !message.content().isBlank()) {
        return message.content();
      }
    }
    return null;
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /**
   * 试跑报告写盘失败的日志出口。
   *
   * <p>刻意放在外层类：findsecbugs 对内嵌类经外层字段调用脱敏器的净化链不追（同文件 {@code :276} 的外层写法可过， 内嵌类同一写法会被判 {@code
   * CRLF_INJECTION_LOGS}）。净化本身仍由 {@link SensitiveDataSanitizer#sanitizeForLog}
   * 完成，这里保持调用形态与同文件其余日志一致；不依赖方法级抑制。
   */
  private void logPersistFailure(String runId, RuntimeException failure) {
    LOG.warn(
        "试跑报告扩展数据写入失败（执行继续）：runId={} error={}",
        safe(runId),
        sanitizer.sanitizeForLog(failure.getMessage()));
  }

  /** 运行期观察口：累积计划渠道与首个正文，状态一出现就落库，运行结束时再写最终快照。 */
  private final class RecordingSink implements PreflightRuntime.Sink {

    private final String runId;
    private PreflightPreview preview;
    private final List<PlannedChannelView> channels = new ArrayList<>();

    private RecordingSink(String runId) {
      this.runId = runId;
    }

    @Override
    public void plannedChannel(String toolCallId, String channel, String type) {
      channels.add(new PlannedChannelView(toolCallId, channel, type));
      persist();
    }

    @Override
    public void preview(PreflightPreview content) {
      if (preview == null
          && content != null
          && content.text() != null
          && !content.text().isBlank()) {
        preview = content;
        persist();
      }
    }

    /**
     * 运行结束时的最终快照（成功、失败、取消与超时都经 finally 调用）。
     *
     * <p>预览与渠道在产生时已各自落库，这里再写一次完整快照兜底。写入失败不回滚 018 终态，只记安全日志。
     */
    private void flush() {
      persist();
    }

    private void persist() {
      try {
        // 工具闸口已按契约完成脱敏与 32 KiB 截断：这里原样落库，保证报告正文与测试接收器正文一致。
        PreflightPreview stored = preview == null ? PreflightPreview.EMPTY : preview;
        PreflightDetails details =
            new PreflightDetails(List.of(), List.copyOf(dedupe(channels)), false);
        store.updateReport(runId, stored, details, clock.instant());
      } catch (RuntimeException failure) {
        logPersistFailure(runId, failure);
      }
    }

    private List<PlannedChannelView> dedupe(List<PlannedChannelView> source) {
      List<PlannedChannelView> unique = new ArrayList<>();
      List<String> seen = new ArrayList<>();
      for (PlannedChannelView view : source) {
        String key = String.valueOf(view.toolCallId()) + "\u0000" + view.channel();
        if (!seen.contains(key)) {
          seen.add(key);
          unique.add(view);
        }
      }
      return unique;
    }
  }
}
