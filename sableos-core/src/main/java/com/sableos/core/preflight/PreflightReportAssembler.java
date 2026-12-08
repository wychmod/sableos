package com.sableos.core.preflight;

import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunAuditReader.RunAuditSnapshot;
import com.sableos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunNotFoundException;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolExecutionMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 从 018 运行记录、V18 扩展行、{@code tool_invocations} 与 {@code hook_executions} 审计组装试跑报告。
 *
 * <p><b>只按 runId 过滤</b>：共享 traceId 的正式运行绝不会混入。工具步骤与 Hook 步骤各最多回传前 {@value #MAX_STEPS} 条，超出明确标记；正文按
 * UTF-8 32 KiB 截断并净化。
 */
public final class PreflightReportAssembler {

  /** 每类步骤回传上限。 */
  public static final int MAX_STEPS = 100;

  private static final String TOOL_NOTIFY = "notify";
  private static final String SUMMARY_FALLBACK_FAILED = "工具调用失败";

  private final RunCoordinator coordinator;
  private final PreflightStore preflightStore;
  private final RunAuditReader auditReader;
  private final HookExecutionAuditor hookAuditor;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;
  private final PreflightOutputSource outputSource;

  public PreflightReportAssembler(
      RunCoordinator coordinator,
      PreflightStore preflightStore,
      RunAuditReader auditReader,
      HookExecutionAuditor hookAuditor,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(coordinator, preflightStore, auditReader, hookAuditor, sanitizer, clock, null);
  }

  public PreflightReportAssembler(
      RunCoordinator coordinator,
      PreflightStore preflightStore,
      RunAuditReader auditReader,
      HookExecutionAuditor hookAuditor,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      PreflightOutputSource outputSource) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.preflightStore = Objects.requireNonNull(preflightStore, "preflightStore 不能为空");
    this.auditReader = auditReader;
    this.hookAuditor = hookAuditor;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.outputSource = outputSource;
  }

  /**
   * 组装报告。
   *
   * @param runId 试跑运行标识
   * @return 当前可见的部分或完成报告
   * @throws RunNotFoundException 运行不存在或不是试跑
   */
  public PreflightReport assemble(String runId) {
    RunRecord run = coordinator.find(runId).orElseThrow(() -> new RunNotFoundException(runId));
    if (run.mode() != RunMode.PREFLIGHT) {
      throw new RunNotFoundException(runId);
    }
    PreflightRun extension =
        preflightStore.findByRunId(runId).orElseThrow(() -> new RunNotFoundException(runId));
    List<ToolInvocationAuditRecord> invocations = readInvocations(runId);
    List<HookExecutionRecord> hooks = readHooks(runId);

    StepCollection<ToolStepView> toolSteps = toolSteps(invocations);
    StepCollection<HookStepView> hookSteps = hookSteps(hooks);
    boolean stepsTruncated =
        toolSteps.truncated() || hookSteps.truncated() || extension.details().stepsTruncated();

    List<SourceView> sources = sources(extension, invocations);
    List<PlannedChannelView> plannedChannels = plannedChannels(extension);
    PreflightTexts.Truncated preview = preview(extension, run);

    return new PreflightReport(
        run.runId(),
        run.sessionId(),
        run.traceId(),
        run.profileName(),
        run.mode(),
        new PreflightConfigView(
            extension.configSource(), extension.configVersion(), extension.configObservedAt()),
        run.status(),
        run.terminalReason(),
        run.partialOutputIncomplete(),
        preview.text(),
        extension.preview().truncated() || preview.truncated(),
        sources,
        plannedChannels,
        extension.testDelivery(),
        toolSteps.steps(),
        hookSteps.steps(),
        stepsTruncated,
        clock.instant());
  }

  private PreflightTexts.Truncated preview(PreflightRun extension, RunRecord run) {
    String stored = extension.preview().text();
    if (stored != null && !stored.isEmpty()) {
      // 写入侧（PreflightToolGate → PreflightRuntime.Sink）已按契约脱敏并截断。
      // 这里不再二次脱敏：二次清洗可能改写已净化的文本，导致报告正文与测试接收器实际收到的正文不一致。
      return PreflightTexts.truncateUtf8(stored, PreflightTexts.PREVIEW_MAX_BYTES);
    }
    if (outputSource == null) {
      return new PreflightTexts.Truncated(null, false);
    }
    String fallback;
    try {
      fallback = outputSource.lastOutput(run.runId(), run.sessionId());
    } catch (RuntimeException readFailure) {
      return new PreflightTexts.Truncated(null, false);
    }
    // 没有通知意图时回退到会话最后一段生成内容：这是原始文本，必须脱敏后再截断。
    String sanitized = sanitizer.sanitize(fallback).text();
    return PreflightTexts.truncateUtf8(sanitized, PreflightTexts.PREVIEW_MAX_BYTES);
  }

  private List<ToolInvocationAuditRecord> readInvocations(String runId) {
    if (auditReader == null) {
      return List.of();
    }
    try {
      RunAuditSnapshot snapshot = auditReader.readByRunId(runId);
      if (snapshot == null || snapshot.toolInvocations() == null) {
        return List.of();
      }
      return ownedBy(snapshot.toolInvocations(), runId);
    } catch (RuntimeException readFailure) {
      return List.of();
    }
  }

  /** 再按 runId 严格过滤一遍：共享 traceId 的正式运行即便出现在审计结果里也不得混入报告。 */
  private static List<ToolInvocationAuditRecord> ownedBy(
      List<ToolInvocationAuditRecord> records, String runId) {
    List<ToolInvocationAuditRecord> owned = new ArrayList<>(records.size());
    for (ToolInvocationAuditRecord record : records) {
      if (runId.equals(record.runId())) {
        owned.add(record);
      }
    }
    return owned;
  }

  private List<HookExecutionRecord> readHooks(String runId) {
    if (hookAuditor == null) {
      return List.of();
    }
    try {
      List<HookExecutionRecord> records = hookAuditor.findByRunId(runId);
      if (records == null) {
        return List.of();
      }
      List<HookExecutionRecord> owned = new ArrayList<>(records.size());
      for (HookExecutionRecord record : records) {
        if (runId.equals(record.runId())) {
          owned.add(record);
        }
      }
      return owned;
    } catch (RuntimeException readFailure) {
      return List.of();
    }
  }

  private StepCollection<ToolStepView> toolSteps(List<ToolInvocationAuditRecord> invocations) {
    List<ToolInvocationAuditRecord> ordered = new ArrayList<>(invocations);
    ordered.sort(
        Comparator.comparing(ToolInvocationAuditRecord::createdAt)
            .thenComparingLong(ToolInvocationAuditRecord::id));
    List<ToolStepView> steps = new ArrayList<>();
    boolean truncated = ordered.size() > MAX_STEPS;
    for (int i = 0; i < Math.min(ordered.size(), MAX_STEPS); i++) {
      ToolInvocationAuditRecord record = ordered.get(i);
      steps.add(
          new ToolStepView(
              record.toolCallId(),
              record.toolName(),
              parseMode(record.executionMode()),
              record.success(),
              summary(record)));
    }
    return new StepCollection<>(List.copyOf(steps), truncated);
  }

  private StepCollection<HookStepView> hookSteps(List<HookExecutionRecord> hooks) {
    List<HookExecutionRecord> ordered = new ArrayList<>(hooks);
    ordered.sort(
        Comparator.comparing(HookExecutionRecord::createdAt)
            .thenComparing(HookExecutionRecord::id));
    List<HookStepView> steps = new ArrayList<>();
    boolean truncated = ordered.size() > MAX_STEPS;
    for (int i = 0; i < Math.min(ordered.size(), MAX_STEPS); i++) {
      HookExecutionRecord record = ordered.get(i);
      steps.add(
          new HookStepView(
              record.hookId(),
              record.hookName(),
              record.hookPoint(),
              record.toolCallId(),
              record.status(),
              record.executionMode(),
              sanitizeSummary(record.reason())));
    }
    return new StepCollection<>(List.copyOf(steps), truncated);
  }

  private List<SourceView> sources(
      PreflightRun extension, List<ToolInvocationAuditRecord> invocations) {
    if (!extension.details().sources().isEmpty()) {
      return extension.details().sources();
    }
    Map<String, SourceView> derived = new LinkedHashMap<>();
    for (ToolInvocationAuditRecord record : invocations) {
      if (parseMode(record.executionMode()) != ToolExecutionMode.REAL) {
        continue;
      }
      if (TOOL_NOTIFY.equals(record.toolName())) {
        continue;
      }
      SourceStatus status = record.success() ? SourceStatus.READ : SourceStatus.FAILED;
      derived.put(
          identity(record),
          new SourceView(record.toolCallId(), safeLabel(record.toolName()), status));
    }
    return List.copyOf(derived.values());
  }

  private List<PlannedChannelView> plannedChannels(PreflightRun extension) {
    return extension.details().plannedChannels();
  }

  private String summary(ToolInvocationAuditRecord record) {
    String raw =
        record.success()
            ? null
            : (record.errorMessage() == null ? SUMMARY_FALLBACK_FAILED : record.errorMessage());
    if (raw == null) {
      return null;
    }
    return sanitizeSummary(raw);
  }

  private String sanitizeSummary(String value) {
    if (value == null) {
      return null;
    }
    String sanitized = sanitizer.sanitize(value).text();
    return PreflightTexts.truncateSummary(sanitized.replaceAll("[\r\n]", "_"));
  }

  private static String safeLabel(String value) {
    if (value == null || value.isBlank()) {
      return "unknown";
    }
    return value;
  }

  private static String identity(ToolInvocationAuditRecord record) {
    return (record.toolCallId() == null ? "" : record.toolCallId()) + "\u0000" + record.id();
  }

  /**
   * 读历史审计里的执行方式。
   *
   * <p>035：缺列 / 无法识别的旧值按 {@link ToolExecutionMode#NOT_EXECUTED} 处理——报告里「真实执行」只认明确的 {@code
   * REAL}，不把未知一律乐观算作执行过。
   */
  private static ToolExecutionMode parseMode(String value) {
    if (value == null || value.isBlank()) {
      return ToolExecutionMode.NOT_EXECUTED;
    }
    try {
      return ToolExecutionMode.valueOf(value.trim());
    } catch (IllegalArgumentException unknown) {
      return ToolExecutionMode.NOT_EXECUTED;
    }
  }

  private record StepCollection<T>(List<T> steps, boolean truncated) {}

  /** 没有通知意图时的正文回退来源（例如该会话最后一段生成内容）。 */
  @FunctionalInterface
  public interface PreflightOutputSource {

    /** 返回最后一次可用生成内容；没有则 null。 */
    String lastOutput(String runId, String sessionId);
  }

  /** 供服务与测试复用的空实现。 */
  public static PreflightOutputSource none() {
    return (runId, sessionId) -> null;
  }

  /** 当前观测时刻。 */
  public Instant now() {
    return clock.instant();
  }
}
