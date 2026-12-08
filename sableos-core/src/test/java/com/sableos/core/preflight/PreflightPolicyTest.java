package com.sableos.core.preflight;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.MutableClock;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-030-01/02/03：试跑策略、零副作用闸口与按 runId 组装报告（FR-003、FR-005、FR-006、SC-002）。 */
class PreflightPolicyTest {

  private static final String PROFILE = "weather-daily";
  private static final String SESSION = "preflight:operator:weather-daily:1";
  private static final String RUN_ID = "run_preflight_1";
  private static final String WEATHER_URL = "https://api.example.com/weather?city=bj";
  private static final Instant START = Instant.parse("2026-12-06T00:00:00Z");

  @AfterEach
  void clearContexts() {
    ProfileContext.clear();
    RunContext.open(null).close();
  }

  @Test
  @DisplayName("只读工具命中 allowlist 时真实执行，且审计为 REAL")
  void readOnlyToolInAllowlistRunsForReal() {
    Fixture fixture = fixture(false);
    CountingTool readTool = fixture.tool("read_tool", ToolExecutionAttributes.READ_ONLY_SERIAL);

    ToolResult result = fixture.execute("read_tool", "{}");

    assertThat(result.success()).isTrue();
    assertThat(readTool.executions()).isEqualTo(1);
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("受控 http_get 命中固定 GET 来源时真实执行")
  void controlledHttpGetRunsForReal() {
    Fixture fixture = fixture(false);
    CountingTool httpGet = fixture.tool("http_get", ToolExecutionAttributes.READ_ONLY_SERIAL);

    ToolResult result = fixture.execute("http_get", "{\"url\":\"" + WEATHER_URL + "\"}");

    assertThat(result.success()).isTrue();
    assertThat(httpGet.executions()).isEqualTo(1);
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("http_get 未命中受控来源时拒绝，零执行")
  void uncontrolledHttpGetIsDenied() {
    Fixture fixture = fixture(false);
    CountingTool httpGet = fixture.tool("http_get", ToolExecutionAttributes.READ_ONLY_SERIAL);

    ToolResult result =
        fixture.execute("http_get", "{\"url\":\"https://evil.example.com/weather?city=bj\"}");

    // 030：试跑中「不获准」按跳过收敛，不向模型暴露拒绝语义（拒绝只用于 021 已判定的越权）。
    assertThat(result.success()).isTrue();
    assertThat(result.content()).contains("[PREFLIGHT:SKIPPED]");
    assertThat(httpGet.executions()).isZero();
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SKIPPED);
  }

  @Test
  @DisplayName("只读但未命中试跑 allowlist 时拒绝，零执行")
  void readOnlyToolWithoutAllowlistIsDenied() {
    Fixture fixture = fixture(false);
    CountingTool readFile = fixture.tool("read_file", ToolExecutionAttributes.READ_ONLY_SERIAL);

    ToolResult result = fixture.execute("read_file", "{\"path\":\"/etc/passwd\"}");

    assertThat(result.success()).isTrue();
    assertThat(result.content()).contains("[PREFLIGHT:SKIPPED]");
    assertThat(readFile.executions()).isZero();
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SKIPPED);
  }

  @Test
  @DisplayName("写入工具在试跑中跳过，零真实副作用且审计为 SKIPPED")
  void writeToolIsSkippedWithZeroSideEffect() {
    Fixture fixture = fixture(false);
    CountingTool writeTool = fixture.tool("write_tool", ToolExecutionAttributes.WRITE_SERIAL);

    ToolResult result = fixture.execute("write_tool", "{\"path\":\"a.txt\"}");

    assertThat(result.success()).isTrue();
    assertThat(result.content()).contains("[PREFLIGHT:SKIPPED]");
    assertThat(writeTool.executions()).isZero();
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SKIPPED);
  }

  @Test
  @DisplayName("未知副作用工具在试跑中跳过，零真实副作用")
  void unknownSideEffectToolIsSkipped() {
    Fixture fixture = fixture(false);
    CountingTool unknown = fixture.tool("mcp_unknown", ToolExecutionAttributes.DEFAULT_UNKNOWN);

    ToolResult result = fixture.execute("mcp_unknown", "{}");

    assertThat(result.success()).isTrue();
    assertThat(unknown.executions()).isZero();
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SKIPPED);
  }

  @Test
  @DisplayName("外发通知在测试投递关闭时模拟，正式渠道零投递")
  void notifyIsSimulatedWhenTestDeliveryIsDisabled() {
    Fixture fixture = fixture(false);
    CountingTool notifyTool =
        fixture.tool("notify", ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL);

    ToolResult result =
        fixture.execute("notify", "{\"content\":\"北京 4°C\",\"channel\":\"lesson31-weather\"}");

    assertThat(result.success()).isTrue();
    assertThat(result.content()).contains("[PREFLIGHT:SIMULATED]");
    assertThat(notifyTool.executions()).isZero();
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SIMULATED);
    assertThat(fixture.store.delivery(RUN_ID).status()).isEqualTo(TestDeliveryStatus.SIMULATED);
  }

  @Test
  @DisplayName("外发通知在隔离映射下只向测试接收器投递一次，重复调用不重发")
  void notifyDeliversOnceToIsolatedTarget() {
    Fixture fixture = fixture(true);
    fixture.tool("notify", ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL);

    ToolResult first =
        fixture.execute("notify", "{\"content\":\"北京 4°C\",\"channel\":\"lesson31-weather\"}");
    ToolResult second =
        fixture.execute("notify", "{\"content\":\"北京 4°C\",\"channel\":\"lesson31-weather\"}");

    assertThat(first.success()).isTrue();
    // 第二次是重复调用：闸口在同一次运行内去重，落 SKIPPED。这才是在后的一行审计。
    assertThat(second.content()).contains("[PREFLIGHT:SKIPPED]");
    assertThat(fixture.deliveryPort.calls()).isEqualTo(1);
    assertThat(fixture.store.delivery(RUN_ID).status()).isEqualTo(TestDeliveryStatus.DELIVERED);
    assertThat(fixture.store.delivery(RUN_ID).targetAlias()).isEqualTo("weather-test");
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.SKIPPED);
    // 035：首次的真实投递由试跑闸口完成、未经过 notify 工具 execute()，同样不计入实际执行次数。
    assertThat(fixture.auditor.entries())
        .extracting(ToolInvocationAuditEntry::executionMode)
        .containsExactly(ToolExecutionMode.NOT_EXECUTED, ToolExecutionMode.SKIPPED);
  }

  @Test
  @DisplayName("非 PREFLIGHT 运行完全不受试跑策略影响")
  void normalRunKeepsLegacyBehaviour() {
    Fixture fixture = fixture(false);
    CountingTool writeTool = fixture.tool("write_tool", ToolExecutionAttributes.WRITE_SERIAL);

    ToolResult result = fixture.executeNormal("write_tool", "{}");

    assertThat(result.success()).isTrue();
    assertThat(writeTool.executions()).isEqualTo(1);
    assertThat(fixture.lastAudit().executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("报告只按 runId 组装，不混入共享 traceId 的正式运行")
  void reportFiltersByRunIdOnly() {
    InMemoryRunStore runs = new InMemoryRunStore();
    MutableClock clock = new MutableClock(START);
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    RunCoordinator coordinator =
        new RunCoordinator(
            runs, new RunEventBus(8), clock, Duration.ofSeconds(60), sanitizer, false);
    runs.insert(run(RUN_ID, RunMode.PREFLIGHT, "trace-shared"));
    runs.insert(run("run_normal", RunMode.NORMAL, "trace-shared"));

    InMemoryPreflightStore store = new InMemoryPreflightStore();
    store.insert(
        new PreflightRun(
            RUN_ID,
            "cfg_1",
            START,
            PreflightConfigSource.REGISTERED,
            "preflight-v1",
            new PreflightPreview("北京 4°C", false),
            new PreflightDetails(List.of(), List.of(), false),
            TestDeliveryResult.notRequested(),
            START));
    RunAuditReader reader =
        runId -> {
          List<RunAuditReader.ToolInvocationAuditRecord> records = new ArrayList<>();
          records.add(toolRecord(1, RUN_ID, "read_1", "read_tool", "REAL", true, "ok"));
          records.add(toolRecord(2, "run_normal", "read_2", "read_tool", "REAL", true, "正式运行"));
          return new RunAuditReader.RunAuditSnapshot(RUN_ID, List.of(), records);
        };
    HookExecutionAuditor hooks = new EmptyHookAuditor();

    PreflightReport report =
        new PreflightReportAssembler(coordinator, store, reader, hooks, sanitizer, clock)
            .assemble(RUN_ID);

    assertThat(report.toolSteps()).hasSize(1);
    assertThat(report.toolSteps().get(0).toolCallId()).isEqualTo("read_1");
    assertThat(report.sources()).extracting(SourceView::toolCallId).containsExactly("read_1");
    assertThat(report.runId()).isEqualTo(RUN_ID);
    assertThat(report.mode()).isEqualTo(RunMode.PREFLIGHT);
  }

  @Test
  @DisplayName("通知正文只脱敏截断一次：测试接收器正文与报告正文一致且不超过 32 KiB")
  void notifyDeliveryMatchesReportPreview() throws Exception {
    Fixture fixture = fixture(true);
    fixture.tool("notify", ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL);

    String secret = "sk-abcdefghijklmnopqrstuvwxyz";
    StringBuilder longText = new StringBuilder(secret);
    while (longText.length() < 40_000) {
      longText.append("天气晴朗，适合出门。");
    }
    String arguments =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .writeValueAsString(
                Map.of("content", longText.toString(), "channel", "lesson31-weather"));

    try (PreflightRuntime.Scope ignored = PreflightRuntime.open(fixture.sink)) {
      fixture.execute("notify", arguments);
    }

    String receiverBody = fixture.deliveryPort.lastContent();
    assertThat(receiverBody).isNotNull();
    assertThat(receiverBody).doesNotContain(secret);
    assertThat(receiverBody.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(PreflightTexts.PREVIEW_MAX_BYTES);

    fixture.store.updateReport(RUN_ID, fixture.sink.preview(), PreflightDetails.EMPTY, START);
    InMemoryRunStore runs = new InMemoryRunStore();
    runs.insert(run(RUN_ID, RunMode.PREFLIGHT, "trace-1"));
    RunCoordinator coordinator =
        new RunCoordinator(
            runs,
            new RunEventBus(8),
            new MutableClock(START),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    PreflightReport report =
        new PreflightReportAssembler(
                coordinator,
                fixture.store,
                null,
                null,
                new SensitiveDataSanitizer(List.of()),
                new MutableClock(START))
            .assemble(RUN_ID);

    assertThat(report.previewText()).isEqualTo(receiverBody);
    assertThat(report.previewText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(PreflightTexts.PREVIEW_MAX_BYTES);
    assertThat(report.previewTruncated()).isTrue();
  }

  @Test
  @DisplayName("通知正文按 UTF-8 32 KiB 截断并按字符边界净化")
  void reportPreviewIsSanitizedAndTruncated() {
    InMemoryRunStore runs = new InMemoryRunStore();
    MutableClock clock = new MutableClock(START);
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    RunCoordinator coordinator =
        new RunCoordinator(
            runs, new RunEventBus(8), clock, Duration.ofSeconds(60), sanitizer, false);
    runs.insert(run(RUN_ID, RunMode.PREFLIGHT, "trace-1"));

    String secret = "sk-abcdefghijklmnopqrstuvwxyz";
    StringBuilder longText = new StringBuilder(secret).append('。');
    while (longText.length() < 40_000) {
      longText.append("天气晴朗，适合出门。");
    }
    InMemoryPreflightStore store = new InMemoryPreflightStore();
    store.insert(
        new PreflightRun(
            RUN_ID,
            "cfg_1",
            START,
            PreflightConfigSource.REGISTERED,
            "preflight-v1",
            PreflightPreview.EMPTY,
            PreflightDetails.EMPTY,
            TestDeliveryResult.notRequested(),
            START));

    PreflightReport report =
        new PreflightReportAssembler(
                coordinator,
                store,
                null,
                null,
                sanitizer,
                clock,
                (runId, sessionId) -> longText.toString())
            .assemble(RUN_ID);

    assertThat(report.previewTruncated()).isTrue();
    assertThat(report.previewText()).doesNotContain(secret);
    assertThat(report.previewText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(PreflightTexts.PREVIEW_MAX_BYTES);
  }

  // ---------------------------------------------------------------- 夹具

  private Fixture fixture(boolean testDeliveryEnabled) {
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    MutableClock clock = new MutableClock(START);
    PreflightConfig config =
        new PreflightConfig(
            Set.of("read_tool"),
            Set.of(WEATHER_URL),
            testDeliveryEnabled,
            testDeliveryEnabled
                ? Map.of(
                    PROFILE,
                    List.of(
                        new PreflightConfig.TestTarget(
                            PROFILE,
                            "lesson31-weather",
                            "weather-test",
                            "https://test.local/hook")))
                : Map.of(),
            "preflight-v1");
    PreflightPolicy policy = new DefaultPreflightPolicy(config);
    InMemoryPreflightStore store = new InMemoryPreflightStore();
    store.insert(
        new PreflightRun(
            RUN_ID,
            "cfg_1",
            START,
            PreflightConfigSource.REGISTERED,
            policy.revision(),
            PreflightPreview.EMPTY,
            PreflightDetails.EMPTY,
            TestDeliveryResult.notRequested(),
            START));
    RecordingDelivery delivery = new RecordingDelivery();
    PreflightToolGate gate =
        new PreflightToolGate(
            policy, store, testDeliveryEnabled ? delivery : null, sanitizer, clock);
    Catalog catalog = new Catalog();
    RecordingAuditor auditor = new RecordingAuditor();
    ToolExecutor executor =
        new ToolExecutor(
            catalog, auditor, sanitizer, null, null, null, null, null, clock, null, null, null,
            gate);
    Profile profile = profile();
    return new Fixture(executor, catalog, auditor, store, delivery, profile);
  }

  private static Profile profile() {
    return new Profile(
        PROFILE,
        "天气日报",
        new Profile.Identity(PROFILE, "你是天气助手。"),
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of("read_tool", "http_get", "write_tool", "mcp_unknown", "notify", "read_file"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static RunRecord run(String runId, RunMode mode, String traceId) {
    return new RunRecord(
        runId,
        SESSION,
        null,
        PROFILE,
        RunCoordinator.PREFLIGHT_ENTRY_POINT,
        mode,
        "operator",
        traceId,
        RunStatus.COMPLETED,
        "COMPLETED",
        null,
        false,
        1L,
        START,
        START,
        START.plusSeconds(60),
        START.plusSeconds(1),
        START.plusSeconds(1));
  }

  private static RunAuditReader.ToolInvocationAuditRecord toolRecord(
      long id,
      String runId,
      String toolCallId,
      String toolName,
      String mode,
      boolean success,
      String error) {
    return new RunAuditReader.ToolInvocationAuditRecord(
        id,
        SESSION,
        runId,
        true,
        toolCallId,
        mode,
        toolName,
        success,
        error,
        10L,
        "trace-1",
        START.plusMillis(id));
  }

  private static final class Fixture {

    private final ToolExecutor executor;
    private final Catalog catalog;
    private final RecordingAuditor auditor;
    private final InMemoryPreflightStore store;
    private final RecordingDelivery deliveryPort;
    private final CapturingSink sink = new CapturingSink();
    private final Profile profile;

    private Fixture(
        ToolExecutor executor,
        Catalog catalog,
        RecordingAuditor auditor,
        InMemoryPreflightStore store,
        RecordingDelivery deliveryPort,
        Profile profile) {
      this.executor = executor;
      this.catalog = catalog;
      this.auditor = auditor;
      this.store = store;
      this.deliveryPort = deliveryPort;
      this.profile = profile;
    }

    private CountingTool tool(String name, ToolExecutionAttributes attributes) {
      CountingTool tool = new CountingTool(name, attributes, ToolResult.success("已执行"));
      catalog.add(tool);
      return tool;
    }

    private ToolResult execute(String toolName, String arguments) {
      return executeIn(RunMode.PREFLIGHT, toolName, arguments);
    }

    private ToolResult executeNormal(String toolName, String arguments) {
      return executeIn(RunMode.NORMAL, toolName, arguments);
    }

    private ToolResult executeIn(RunMode mode, String toolName, String arguments) {
      RunContext context =
          new RunContext(
              RUN_ID,
              null,
              SESSION,
              "test",
              mode,
              START.plusSeconds(60),
              new CancellationToken(),
              null);
      ProfileContext.set(profile);
      try (RunContext.Scope ignored = RunContext.open(context)) {
        return executor.execute(SESSION, new ToolCallRequest("call-1", toolName, arguments));
      } finally {
        ProfileContext.clear();
      }
    }

    private ToolInvocationAuditEntry lastAudit() {
      List<ToolInvocationAuditEntry> entries = auditor.entries();
      assertThat(entries).isNotEmpty();
      return entries.get(entries.size() - 1);
    }
  }

  private static final class CountingTool implements SableTool {

    private final String name;
    private final ToolExecutionAttributes attributes;
    private final ToolResult result;
    private final AtomicInteger executions = new AtomicInteger();

    private CountingTool(String name, ToolExecutionAttributes attributes, ToolResult result) {
      this.name = name;
      this.attributes = attributes;
      this.result = result;
    }

    int executions() {
      return executions.get();
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "计数测试工具";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return result;
    }
  }

  private static final class Catalog implements ToolCatalog {

    private final Map<String, SableTool> tools = new ConcurrentHashMap<>();

    private void add(SableTool tool) {
      tools.put(tool.getName(), tool);
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.copyOf(tools.values());
    }

    @Override
    public SableTool find(String name) {
      return tools.get(name);
    }

    @Override
    public boolean isAvailable(String name) {
      return tools.containsKey(name);
    }
  }

  private static final class RecordingAuditor implements ToolInvocationAuditor {

    private final CopyOnWriteArrayList<ToolInvocationAuditEntry> entries =
        new CopyOnWriteArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      entries.add(
          new ToolInvocationAuditEntry(
              sessionId,
              null,
              null,
              ToolExecutionMode.REAL,
              toolName,
              inputJson,
              resultJson,
              success,
              errorMessage,
              durationMs));
    }

    @Override
    public void record(ToolInvocationAuditEntry entry) {
      entries.add(entry);
    }

    private List<ToolInvocationAuditEntry> entries() {
      return List.copyOf(entries);
    }
  }

  private static final class RecordingDelivery implements PreflightTestDelivery {

    private final AtomicInteger calls = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicReference<DeliveryRequest> last =
        new java.util.concurrent.atomic.AtomicReference<>();

    private int calls() {
      return calls.get();
    }

    private String lastContent() {
      DeliveryRequest request = last.get();
      return request == null ? null : request.content();
    }

    @Override
    public TestDeliveryOutcome deliver(DeliveryRequest request) {
      calls.incrementAndGet();
      last.set(request);
      return new TestDeliveryOutcome(TestDeliveryStatus.DELIVERED, "weather-test", null);
    }
  }

  private static final class CapturingSink implements PreflightRuntime.Sink {

    private final List<PlannedChannelView> channels = new CopyOnWriteArrayList<>();
    private volatile PreflightPreview preview;

    @Override
    public void plannedChannel(String toolCallId, String channel, String type) {
      channels.add(new PlannedChannelView(toolCallId, channel, type));
    }

    @Override
    public void preview(PreflightPreview content) {
      if (preview == null) {
        preview = content;
      }
    }

    private PreflightPreview preview() {
      return preview;
    }
  }

  private static final class EmptyHookAuditor implements HookExecutionAuditor {

    @Override
    public Optional<Long> tryClaim(HookExecutionRecord initialRunningRecord) {
      return Optional.empty();
    }

    @Override
    public void complete(
        long executionId,
        com.sableos.core.hook.HookDecision decision,
        com.sableos.core.hook.HookExecutionStatus status,
        com.sableos.core.hook.HookExecutionMode executionMode,
        String sanitizedReason,
        long durationMs,
        Instant finishedAt) {
      // 本用例不产生 Hook 审计。
    }

    @Override
    public Optional<HookExecutionRecord> findByHookIdAndEventId(String hookId, String eventId) {
      return Optional.empty();
    }

    @Override
    public List<HookExecutionRecord> findByRunId(String runId) {
      return List.of();
    }
  }

  private static final class InMemoryPreflightStore implements PreflightStore {

    private final ConcurrentMap<String, PreflightRun> rows = new ConcurrentHashMap<>();

    @Override
    public void insert(PreflightRun run) {
      rows.put(run.runId(), run);
    }

    @Override
    public Optional<PreflightRun> findByRunId(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public void updatePreview(String runId, PreflightPreview preview, Instant observedAt) {
      updateReport(runId, preview, null, observedAt);
    }

    @Override
    public void updateReport(
        String runId, PreflightPreview preview, PreflightDetails details, Instant observedAt) {
      rows.computeIfPresent(
          runId,
          (id, current) ->
              new PreflightRun(
                  current.runId(),
                  current.configVersion(),
                  current.configObservedAt(),
                  current.configSource(),
                  current.policyRevision(),
                  preview == null ? current.preview() : preview,
                  details == null ? current.details() : details,
                  current.testDelivery(),
                  observedAt));
    }

    @Override
    public boolean claimTestDelivery(
        String runId, String toolCallId, String targetAlias, Instant now) {
      boolean[] claimed = {false};
      rows.computeIfPresent(
          runId,
          (id, current) -> {
            if (current.testDelivery().status().isRequested()) {
              return current;
            }
            claimed[0] = true;
            return new PreflightRun(
                current.runId(),
                current.configVersion(),
                current.configObservedAt(),
                current.configSource(),
                current.policyRevision(),
                current.preview(),
                current.details(),
                new TestDeliveryResult(
                    TestDeliveryStatus.IN_PROGRESS, toolCallId, targetAlias, null),
                now);
          });
      return claimed[0];
    }

    @Override
    public boolean recordTestDeliveryWithoutSend(
        String runId, String toolCallId, TestDeliveryResult result) {
      boolean[] recorded = {false};
      rows.computeIfPresent(
          runId,
          (id, current) -> {
            if (current.testDelivery().status().isRequested()) {
              return current;
            }
            recorded[0] = true;
            return new PreflightRun(
                current.runId(),
                current.configVersion(),
                current.configObservedAt(),
                current.configSource(),
                current.policyRevision(),
                current.preview(),
                current.details(),
                result,
                current.updatedAt());
          });
      return recorded[0];
    }

    @Override
    public void settleTestDelivery(String runId, String toolCallId, TestDeliveryResult result) {
      rows.computeIfPresent(
          runId,
          (id, current) ->
              current.testDelivery().status() != TestDeliveryStatus.IN_PROGRESS
                  ? current
                  : new PreflightRun(
                      current.runId(),
                      current.configVersion(),
                      current.configObservedAt(),
                      current.configSource(),
                      current.policyRevision(),
                      current.preview(),
                      current.details(),
                      result,
                      current.updatedAt()));
    }

    private TestDeliveryResult delivery(String runId) {
      return rows.get(runId).testDelivery();
    }
  }

  private static final class InMemoryRunStore implements RunStore {

    private final Map<String, RunRecord> rows = new LinkedHashMap<>();

    @Override
    public void insert(RunRecord record) {
      rows.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      return false;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      return false;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      // 测试无需水位。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }
  }
}
