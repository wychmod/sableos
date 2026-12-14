package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.agent.AgentService;
import com.sableos.core.filechange.InMemoryTaskWorkspaceStore;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：受控子 Agent 委派端到端编排（TC-023-01..04 的自动化证据）。 */
class DefaultDelegationServiceTest {

  private static final String PARENT_SESSION_ID = "web:u1:agent";
  private static final String PROFILE = "agent";
  private static final String OTHER_PROFILE = "other";

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final MemoryRunStore runStore = new MemoryRunStore();
  private final RunEventBus bus = new RunEventBus(64);
  private final RunCoordinator coordinator =
      new RunCoordinator(
          runStore,
          bus,
          clock,
          Duration.ofSeconds(60),
          new SensitiveDataSanitizer(List.of()),
          false);
  private final MemoryWorkOrderStore workOrders = new MemoryWorkOrderStore();
  private final FakeToolCatalog catalog = new FakeToolCatalog();
  private final ProfileRegistry registry = new ProfileRegistry();
  private final List<String> createdChildSessions = new CopyOnWriteArrayList<>();
  private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
  private final AtomicInteger childProcessCalls = new AtomicInteger();
  private final AtomicInteger childResumeCalls = new AtomicInteger();

  private SessionManager sessionManager;
  private AgentService agentService;
  private DelegationService service;
  private volatile ChildBehavior behavior = ChildBehavior.completeImmediately("子任务完成");
  private volatile RunContext lastChildContext;
  private final AtomicReference<String> lastChildPrompt = new AtomicReference<>();

  @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir;

  @BeforeEach
  void setUp() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "grep")));
    registry.register(agentProfile(OTHER_PROFILE, Set.of("read_file", "grep")));
    sessions.put(PARENT_SESSION_ID, new Session(PARENT_SESSION_ID, PROFILE, "web", "u1"));

    sessionManager = mock(SessionManager.class);
    when(sessionManager.get(anyString()))
        .thenAnswer(invocation -> Optional.ofNullable(sessions.get(invocation.getArgument(0))));
    when(sessionManager.createChildSession(
            anyString(), anyString(), anyString(), anyString(), any(), any()))
        .thenAnswer(
            invocation -> {
              String channel = invocation.getArgument(0);
              String userId = invocation.getArgument(1);
              String target = invocation.getArgument(2);
              String workOrderId = invocation.getArgument(3);
              String id = SessionManager.childSessionId(channel, userId, target, workOrderId);
              Session child = new Session(id, target, channel, userId);
              sessions.put(id, child);
              createdChildSessions.add(id);
              return child;
            });

    agentService = mock(AgentService.class);
    when(agentService.process(any(), anyString()))
        .thenAnswer(
            invocation -> {
              childProcessCalls.incrementAndGet();
              lastChildPrompt.set(invocation.getArgument(1));
              RunContext context = RunContext.current();
              lastChildContext = context;
              String runId = context.runId();
              coordinator.markRunning(runId);
              return behavior.run(this, runId, context);
            });

    DelegationSettings settings = DelegationSettings.defaults();
    service =
        new DefaultDelegationServiceImpl(
            registry,
            sessionManager,
            agentService,
            coordinator,
            workOrders,
            catalog,
            settings,
            new DelegationQuotaManager(
                settings.maxConcurrentPerParent(), settings.maxConcurrentGlobal()),
            auditReader(),
            authorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            clock);
  }

  @AfterEach
  void tearDown() {
    coordinator.close();
  }

  // ---------------------------------------------------------------- TC-023-01

  @Test
  @DisplayName("TC-023-01 两张只读工单 + 重放：仅两个子会话 / 子运行，审计按各自 runId 零串账")
  void tc023_01_twoWorkOrdersAndReplay() {
    try (RunContext.Scope ignored = openParentRun("run-parent-1");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome first = service.dispatch(request("T1", "检索甲", "key-1"));
      WorkOrderOutcome second = service.dispatch(request("T2", "检索乙", "key-2"));
      WorkOrderOutcome replay = service.dispatch(request("T1", "检索甲", "key-1"));

      assertThat(first.deduplicated()).isFalse();
      assertThat(second.deduplicated()).isFalse();
      assertThat(replay.deduplicated()).isTrue();
      assertThat(replay.workOrder().workOrderId()).isEqualTo(first.workOrder().workOrderId());

      assertThat(createdChildSessions).hasSize(2);
      assertThat(childProcessCalls.get()).isEqualTo(2);
      assertThat(workOrders.findByParentRunId("run-parent-1")).hasSize(2);
      assertThat(first.workOrder().status()).isEqualTo(WorkOrderStatus.COMPLETED);
      assertThat(first.workOrder().childRunId()).isNotEqualTo(second.workOrder().childRunId());
      assertThat(first.workOrder().childSessionId())
          .isNotEqualTo(second.workOrder().childSessionId());
      assertThat(first.workOrder().grantedTools()).containsExactly("grep", "read_file");
      assertThat(first.summaryForParent()).isNotBlank();

      // 父会话历史不被子会话内容污染：父会话仍只有自身消息（此处为空历史）。
      assertThat(sessions.get(PARENT_SESSION_ID).messages()).isEmpty();

      WorkOrderAuditView audit = service.readAudit(principal(), first.workOrder().workOrderId());
      assertThat(audit.childRun().runId()).isEqualTo(first.workOrder().childRunId());
      assertThat(audit.auditSnapshot().llmCalls())
          .allMatch(call -> first.workOrder().childRunId().equals(call.runId()));
    }
  }

  @Test
  @DisplayName("TC-023-01 同幂等键不同参数：拒绝且不产生第二个子运行")
  void idempotencyKeyWithDifferentParametersRejected() {
    try (RunContext.Scope ignored = openParentRun("run-parent-conflict");
        ProfileScope profileScope = openProfile(PROFILE)) {
      service.dispatch(request("T1", "检索甲", "key-1"));
      assertThatThrownBy(() -> service.dispatch(request("T1", "检索完全不同", "key-1")))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.IDEMPOTENCY_KEY_CONFLICT);
      assertThat(createdChildSessions).hasSize(1);
      assertThat(childProcessCalls.get()).isEqualTo(1);
    }
  }

  // ---------------------------------------------------------------- TC-023-02

  @Test
  @DisplayName("TC-023-02 三方交集 + 只读硬过滤：写工具不在授权内；跨 Agent 门禁关闭时目标委派被拒")
  void tc023_02_grantIntersectionAndCrossAgentGate() {
    try (RunContext.Scope ignored = openParentRun("run-parent-2");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome =
          service.dispatch(
              new WorkOrderRequest(
                  "key-read",
                  null,
                  DelegationMode.SYNC,
                  "只读检索",
                  "检索资料",
                  Map.of(),
                  Set.of("read_file", "grep", "write_file"),
                  null));

      assertThat(outcome.workOrder().grantedTools()).containsExactly("grep", "read_file");
      assertThat(outcome.workOrder().grantedTools()).doesNotContain("write_file");

      assertThatThrownBy(
              () ->
                  service.dispatch(
                      new WorkOrderRequest(
                          "key-cross",
                          OTHER_PROFILE,
                          DelegationMode.SYNC,
                          "跨 Agent",
                          "检索资料",
                          Map.of(),
                          Set.of("read_file"),
                          null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.CROSS_AGENT_DISABLED);
      assertThat(createdChildSessions).hasSize(1);
      assertThat(childProcessCalls.get()).isEqualTo(1);
    }
  }

  @Test
  @DisplayName("TC-023-02 跨 Agent 门禁开启但目标未获授权：仍被拒绝")
  void tc023_02_unauthorizedTargetRejectedWhenGateOpen() {
    DelegationSettings crossAgent =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, true, false, 60_000L, false);
    DelegationService openGate =
        new DefaultDelegationServiceImpl(
            registry,
            sessionManager,
            agentService,
            coordinator,
            workOrders,
            catalog,
            crossAgent,
            new DelegationQuotaManager(2, 16),
            auditReader(),
            authorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            clock);
    try (RunContext.Scope ignored = openParentRun("run-parent-cross");
        ProfileScope profileScope = openProfile(PROFILE)) {
      assertThatThrownBy(
              () ->
                  openGate.dispatch(
                      new WorkOrderRequest(
                          "key-cross-2",
                          OTHER_PROFILE,
                          DelegationMode.SYNC,
                          "跨 Agent",
                          "检索资料",
                          Map.of(),
                          Set.of("read_file"),
                          null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.TARGET_AGENT_NOT_ALLOWED);
      assertThat(createdChildSessions).isEmpty();
    }
  }

  @Test
  @DisplayName("TC-023-02 跨 Agent 成功路径：门禁全开 + 目标已授权 + 目标声明只读工具时派发成功")
  void tc023_02_crossAgentSuccessPath() {
    registry.register(
        crossAgentParent(PROFILE, Set.of("read_file", "grep"), OTHER_PROFILE, Set.of("topic")));
    DelegationSettings crossAgent =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, true, false, 60_000L, false);
    DelegationService openGate = service(crossAgent, null);

    AtomicReference<String> seenWorkspace = new AtomicReference<>("none");
    behavior =
        (test, runId, context) -> {
          seenWorkspace.set(String.valueOf(TaskWorkspaceContext.current()));
          test.coordinator.complete(runId);
          return "跨 Agent 完成";
        };

    try (RunContext.Scope ignored = openParentRun("run-parent-cross-ok");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome =
          openGate.dispatch(
              new WorkOrderRequest(
                  "key-cross-ok",
                  OTHER_PROFILE,
                  DelegationMode.SYNC,
                  "跨 Agent 检索",
                  "只读检索",
                  Map.of("topic", "A", "secret", "B"),
                  Set.of("read_file", "write_file"),
                  null));

      assertThat(outcome.deduplicated()).isFalse();
      assertThat(outcome.workOrder().status()).isEqualTo(WorkOrderStatus.COMPLETED);
      assertThat(outcome.workOrder().targetProfileName()).isEqualTo(OTHER_PROFILE);
      // 子会话 / 子运行各 1，且分属目标 Agent。
      assertThat(createdChildSessions).hasSize(1);
      assertThat(createdChildSessions.get(0)).contains(OTHER_PROFILE);
      assertThat(childProcessCalls.get()).isEqualTo(1);
      assertThat(coordinator.find(outcome.workOrder().childRunId())).isPresent();
      // grantedTools 只含交集（write_file 不在目标授权规则里，且门禁关闭时也不该出现）。
      assertThat(outcome.workOrder().grantedTools()).containsExactly("read_file");
      // filterTaskData：只看白名单字段，secret 绝不透传。
      JsonNode input = readJson(outcome.workOrder().taskInputJson());
      assertThat(input.path("data").has("topic")).isTrue();
      assertThat(input.path("data").has("secret")).isFalse();
      // 审计按子 runId 归档。
      WorkOrderAuditView audit = openGate.readAudit(principal(), outcome.workOrder().workOrderId());
      assertThat(audit.childRun().runId()).isEqualTo(outcome.workOrder().childRunId());
      assertThat(audit.auditSnapshot().llmCalls())
          .allMatch(call -> outcome.workOrder().childRunId().equals(call.runId()));
      // 门禁关闭时即便有目标授权，工单也不分配工作区。
      assertThat(outcome.workOrder().workspaceId()).isNull();
      assertThat(seenWorkspace.get()).isEqualTo("null");
    }
  }

  // ---------------------------------------------------------------- 写入门禁 + 025 工作区

  @Test
  @DisplayName("写入门禁关闭：写工具仍被只读硬过滤剔除，工单不分配工作区")
  void writeGateOffKeepsReadOnlyFilterAndNoWorkspace() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "write_file")));
    InMemoryTaskWorkspaceStore store = new InMemoryTaskWorkspaceStore();
    DelegationService readOnlyService =
        service(
            DelegationSettings.defaults(),
            realWorkspaceService(store, tempDir.resolve("ws-readonly")));

    try (RunContext.Scope ignored = openParentRun("run-parent-write-off");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome =
          readOnlyService.dispatch(
              new WorkOrderRequest(
                  "key-write-off",
                  null,
                  DelegationMode.SYNC,
                  "写工单",
                  "写入",
                  Map.of(),
                  Set.of("read_file", "write_file"),
                  null));

      assertThat(outcome.workOrder().grantedTools()).containsExactly("read_file");
      assertThat(outcome.workOrder().workspaceId()).isNull();
      // 只读工单不分配工作区：内存存储里不应出现任何行。
      assertThat(store.findActiveByRunId(outcome.workOrder().childRunId())).isEmpty();
    }
  }

  @Test
  @DisplayName("写入门禁开启但没有 025 服务：写工单以 WRITE_REQUIRES_TASK_WORKSPACE 拒绝，零子会话")
  void writeGateOnWithoutWorkspaceServiceRejected() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "write_file")));
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    DelegationService writeService = service(writeOn, null);

    try (RunContext.Scope ignored = openParentRun("run-parent-write-null");
        ProfileScope profileScope = openProfile(PROFILE)) {
      assertThatThrownBy(
              () ->
                  writeService.dispatch(
                      new WorkOrderRequest(
                          "key-write-null",
                          null,
                          DelegationMode.SYNC,
                          "写工单",
                          "写入",
                          Map.of(),
                          Set.of("read_file", "write_file"),
                          null)))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE);
      assertThat(createdChildSessions).isEmpty();
      assertThat(childProcessCalls.get()).isZero();
      assertThat(workOrders.findByParentRunId("run-parent-write-null")).isEmpty();
    }
  }

  @Test
  @DisplayName("写入门禁开启且已有工作区：写工具进入工单，工作区写进工单并绑定到子运行线程")
  void writeGateOnAllocatesAndBindsWorkspace() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "write_file")));
    InMemoryTaskWorkspaceStore store = new InMemoryTaskWorkspaceStore();
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    DelegationService writeService =
        service(writeOn, realWorkspaceService(store, tempDir.resolve("ws-write")));
    AtomicReference<String> childWorkspace = new AtomicReference<>("none");
    behavior =
        (test, runId, context) -> {
          TaskWorkspace current = TaskWorkspaceContext.current();
          childWorkspace.set(current == null ? "null" : current.workspaceId());
          test.coordinator.complete(runId);
          return "写入完成";
        };

    try (RunContext.Scope ignored = openParentRun("run-parent-write-on");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome =
          writeService.dispatch(
              new WorkOrderRequest(
                  "key-write-on",
                  null,
                  DelegationMode.SYNC,
                  "写工单",
                  "写入",
                  Map.of(),
                  Set.of("read_file", "write_file"),
                  null));

      String workspaceId = outcome.workOrder().workspaceId();
      assertThat(workspaceId).isNotBlank();
      assertThat(outcome.workOrder().grantedTools()).containsExactly("read_file", "write_file");
      TaskWorkspace row = store.findById(workspaceId).orElseThrow();
      assertThat(row.workOrderId()).isEqualTo(outcome.workOrder().workOrderId());
      assertThat(row.runId()).isEqualTo(outcome.workOrder().childRunId());
      // 工作区记录父会话（执行期间它就是这个任务的会话载体）；runId 才是 ToolExecutor 的绑定键。
      assertThat(row.sessionId()).isEqualTo(PARENT_SESSION_ID);
      assertThat(row.status()).isEqualTo(TaskWorkspaceStatus.ACTIVE);
      assertThat(row.type()).isEqualTo(TaskWorkspaceType.DIRECTORY);
      // 子线程必须看到同一工作区：否则子运行期 ToolExecutor 的目录隔离只是纸面约定。
      assertThat(childWorkspace.get()).isEqualTo(workspaceId);
      // 终态后不自动删除：工单终态不等于目录可回收。
      assertThat(store.findById(workspaceId).orElseThrow().status())
          .isEqualTo(TaskWorkspaceStatus.ACTIVE);
    }
  }

  @Test
  @DisplayName("写入门禁开启时只读工单同样获得隔离目录（门禁语义 = 每张工单一个任务工作区）")
  void writeGateOnAllocatesWorkspaceEvenForReadOnlyWorkOrder() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "write_file")));
    InMemoryTaskWorkspaceStore store = new InMemoryTaskWorkspaceStore();
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    DelegationService writeService =
        service(writeOn, realWorkspaceService(store, tempDir.resolve("ws-readonly-gate")));
    AtomicReference<String> childWorkspace = new AtomicReference<>("none");
    behavior =
        (test, runId, context) -> {
          TaskWorkspace current = TaskWorkspaceContext.current();
          childWorkspace.set(current == null ? "null" : current.workspaceId());
          test.coordinator.complete(runId);
          return "检索完成";
        };

    try (RunContext.Scope ignored = openParentRun("run-parent-readonly-gate");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome =
          writeService.dispatch(
              new WorkOrderRequest(
                  "key-readonly-gate",
                  null,
                  DelegationMode.SYNC,
                  "只读工单",
                  "检索",
                  Map.of(),
                  Set.of("read_file"),
                  null));

      assertThat(outcome.workOrder().grantedTools()).containsExactly("read_file");
      assertThat(outcome.workOrder().workspaceId()).isNotBlank();
      assertThat(childWorkspace.get()).isEqualTo(outcome.workOrder().workspaceId());
      // 无写工具 → 仍施加只读硬过滤。
      assertThat(store.findById(outcome.workOrder().workspaceId()).orElseThrow().status())
          .isEqualTo(TaskWorkspaceStatus.ACTIVE);
    }
  }

  @Test
  @DisplayName("并发同键派发落败方：已分配但工单行没落成的任务工作区必须被回收，不留孤儿目录")
  void losingConcurrentDispatchDiscardsItsWorkspace() {
    registry.register(agentProfile(PROFILE, Set.of("read_file", "write_file")));
    RecordingWorkspaceStore store = new RecordingWorkspaceStore();
    Path root = tempDir.resolve("ws-race");
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    WorkOrderRequest request =
        new WorkOrderRequest(
            "key-write-race",
            null,
            DelegationMode.SYNC,
            "写工单",
            "写入",
            Map.of(),
            Set.of("read_file", "write_file"),
            null);

    DelegationService racing = service(writeOn, realWorkspaceService(store, root));
    WorkOrder winner;
    try (RunContext.Scope ignored = openParentRun("run-parent-race-a");
        ProfileScope profileScope = openProfile(PROFILE)) {
      winner = racing.dispatch(request).workOrder();
    }

    // 模拟并发落败：查重看不到对方刚提交的工单，落单时才发现同键行已存在。
    WorkOrderStore racingStore = new LoserStore(workOrders, winner);
    DelegationService loser =
        new DefaultDelegationServiceImpl(
            registry,
            sessionManager,
            agentService,
            coordinator,
            racingStore,
            catalog,
            writeOn,
            new DelegationQuotaManager(2, 16),
            auditReader(),
            authorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            clock,
            realWorkspaceService(store, root));

    try (RunContext.Scope ignored = openParentRun("run-parent-race-b");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = loser.dispatch(request);

      assertThat(outcome.deduplicated()).isTrue();
      assertThat(outcome.workOrder().workOrderId()).isEqualTo(winner.workOrderId());
      // 本方新分配的工作区没有对应工单行：必须走清理，不能留着变成无人认领的 ACTIVE 目录。
      assertThat(store.allocated).hasSize(2);
      TaskWorkspace orphan =
          store.allocated.stream()
              .filter(row -> !row.workspaceId().equals(winner.workspaceId()))
              .findFirst()
              .orElseThrow();
      assertThat(store.findById(orphan.workspaceId()).orElseThrow().status())
          .isEqualTo(TaskWorkspaceStatus.CLEANED);
      assertThat(store.findById(winner.workspaceId()).orElseThrow().status())
          .isEqualTo(TaskWorkspaceStatus.ACTIVE);
      assertThat(createdChildSessions).hasSize(1);
    }
  }

  /** 记录所有 {@code insert} 的工作区存储（用于断言「分配了但没落单」的那一行确实被回收）。 */
  private static final class RecordingWorkspaceStore implements TaskWorkspaceStore {
    private final InMemoryTaskWorkspaceStore delegate = new InMemoryTaskWorkspaceStore();
    private final List<TaskWorkspace> allocated = new CopyOnWriteArrayList<>();

    @Override
    public void insert(TaskWorkspace workspace) {
      allocated.add(workspace);
      delegate.insert(workspace);
    }

    @Override
    public Optional<TaskWorkspace> findById(String workspaceId) {
      return delegate.findById(workspaceId);
    }

    @Override
    public Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath) {
      return delegate.findActiveByRootPath(normalizedRootPath);
    }

    @Override
    public Optional<TaskWorkspace> findActiveByRunId(String runId) {
      return delegate.findActiveByRunId(runId);
    }

    @Override
    public void updateStatus(
        String workspaceId,
        TaskWorkspaceStatus status,
        String cleanupReason,
        String cleanedBy,
        Instant cleanedAt) {
      delegate.updateStatus(workspaceId, status, cleanupReason, cleanedBy, cleanedAt);
    }
  }

  /** 让 {@code findByParentRunId} 暂时看不到同键工单、落单时才返回既有行的存储替身（复现并发同键竞态）。 */
  private record LoserStore(WorkOrderStore delegate, WorkOrder existing) implements WorkOrderStore {

    @Override
    public CreateResult createOrGetExisting(WorkOrder candidate) {
      return new CreateResult(existing, false);
    }

    @Override
    public java.util.Optional<WorkOrder> findById(String workOrderId) {
      return delegate.findById(workOrderId);
    }

    @Override
    public java.util.Optional<WorkOrder> findByChildRunId(String childRunId) {
      return delegate.findByChildRunId(childRunId);
    }

    @Override
    public List<WorkOrder> findByParentRunId(String parentRunId) {
      return List.of();
    }

    @Override
    public int countByParentRunId(String parentRunId) {
      return 0;
    }

    @Override
    public int countActiveByParentRunId(String parentRunId) {
      return 0;
    }

    @Override
    public List<WorkOrder> findByParentSessionId(String parentSessionId) {
      return delegate.findByParentSessionId(parentSessionId);
    }

    @Override
    public List<WorkOrder> findByChildSessionId(String childSessionId) {
      return delegate.findByChildSessionId(childSessionId);
    }

    @Override
    public boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt) {
      return delegate.markRunning(workOrderId, startedAt, updatedAt);
    }

    @Override
    public boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt) {
      return delegate.markWaitingInput(workOrderId, activeDurationMs, updatedAt);
    }

    @Override
    public boolean resumeRunning(String workOrderId, Instant updatedAt) {
      return delegate.resumeRunning(workOrderId, updatedAt);
    }

    @Override
    public boolean transitionToTerminal(
        String workOrderId,
        WorkOrderStatus terminalStatus,
        String resultSummary,
        String errorMessage,
        long activeDurationMs,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        Instant finishedAt) {
      return delegate.transitionToTerminal(
          workOrderId,
          terminalStatus,
          resultSummary,
          errorMessage,
          activeDurationMs,
          promptTokens,
          completionTokens,
          totalTokens,
          finishedAt);
    }
  }

  // ---------------------------------------------------------------- TC-023-03

  @Test
  @DisplayName("TC-023-03 配额超限即拒绝且零额外执行；终态工单不再占用名额")
  void tc023_03_quotaExceededRejectsWithoutExtraExecution() {
    DelegationSettings tight =
        new DelegationSettings(true, 1, 1, 1, 1, 1024, false, false, 60_000L, false);
    DelegationService limited =
        new DefaultDelegationServiceImpl(
            registry,
            sessionManager,
            agentService,
            coordinator,
            workOrders,
            catalog,
            tight,
            new DelegationQuotaManager(1, 1),
            auditReader(),
            authorizer(),
            null,
            new SensitiveDataSanitizer(List.of()),
            clock);
    try (RunContext.Scope ignored = openParentRun("run-parent-3");
        ProfileScope profileScope = openProfile(PROFILE)) {
      // 已终结的工单不占名额：T1 完成后 T2 仍可派发。
      limited.dispatch(request("T1", "检索甲", "key-1"));
      assertThat(workOrders.findByParentRunId("run-parent-3").get(0).status().isTerminal())
          .isTrue();
      limited.dispatch(request("T2", "检索乙", "key-2"));
      assertThat(createdChildSessions).hasSize(2);

      // 预置一张仍在飞的工单占用唯一名额：再派发必须被拒且零额外执行。
      workOrders.createOrGetExisting(
          inFlightOrder("wo-inflight", "run-parent-3", "key-3", "child-inflight"));
      assertThatThrownBy(() -> limited.dispatch(request("T3", "检索丙", "key-4")))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).reason())
          .isEqualTo(DelegationRejectionReason.QUOTA_EXCEEDED);
      assertThat(createdChildSessions).hasSize(2);
      assertThat(childProcessCalls.get()).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("TC-023-03 父取消级联：子运行被取消、工单单终态为 CANCELLED、取消后新派发被拒")
  void tc023_03_parentCancelCascadesToChild() throws Exception {
    CountDownLatch childStarted = new CountDownLatch(1);
    behavior = ChildBehavior.blockUntilCancelled(childStarted);
    AtomicReference<Throwable> afterCancel = new AtomicReference<>();
    AtomicReference<WorkOrderOutcome> outcome = new AtomicReference<>();

    Thread dispatcher =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope runScope = openParentRun("run-parent-cancel");
                      ProfileScope profileScope = openProfile(PROFILE)) {
                    outcome.set(service.dispatch(request("T1", "检索甲", "key-cancel")));
                    service.dispatch(request("T2", "检索乙", "key-after-cancel"));
                  } catch (Throwable error) {
                    afterCancel.set(error);
                  }
                });
    assertThat(childStarted.await(10, TimeUnit.SECONDS)).isTrue();
    coordinator.cancel("run-parent-cancel");
    dispatcher.join(15_000);

    List<WorkOrder> orders = workOrders.findByParentRunId("run-parent-cancel");
    assertThat(orders).hasSize(1);
    assertThat(orders.get(0).status()).isEqualTo(WorkOrderStatus.CANCELLED);
    assertThat(coordinator.find(orders.get(0).childRunId()).orElseThrow().status())
        .isEqualTo(RunStatus.CANCELLED);
    assertThat(afterCancel.get())
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.PARENT_RUN_CANCELLED);
  }

  @Test
  @DisplayName("TC-023-03 父取消时子运行正处于等待：工单立即收敛为 CANCELLED，不挂到交互到期变 TIMED_OUT")
  void tc023_03_parentCancelWhileChildWaiting() throws Exception {
    CountDownLatch waiting = new CountDownLatch(1);
    CountDownLatch decision = new CountDownLatch(1);
    behavior = ChildBehavior.askThenWaitForDecision(waiting, decision, childResumeCalls);

    Thread dispatcher =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope runScope = openParentRun("run-parent-cancel-waiting");
                      ProfileScope profileScope = openProfile(PROFILE)) {
                    service.dispatch(request("T1", "需要补充信息", "key-cancel-waiting"));
                  }
                });
    assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
    awaitUntil(
        () ->
            coordinator.find("run-parent-cancel-waiting").orElseThrow().status()
                == RunStatus.WAITING_INPUT);

    coordinator.cancel("run-parent-cancel-waiting");
    dispatcher.join(15_000);
    decision.countDown();

    List<WorkOrder> orders = workOrders.findByParentRunId("run-parent-cancel-waiting");
    assertThat(orders).hasSize(1);
    assertThat(orders.get(0).status()).isEqualTo(WorkOrderStatus.CANCELLED);
    assertThat(coordinator.find(orders.get(0).childRunId()).orElseThrow().status())
        .isEqualTo(RunStatus.CANCELLED);
  }

  @Test
  @DisplayName("TC-023-03 首版深度 1：子运行内再委派被拒")
  void tc023_03_depthLimitBlocksNestedDelegation() {
    try (RunContext.Scope ignored = openParentRun("run-parent-depth");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = service.dispatch(request("T1", "检索甲", "key-depth"));
      assertThat(outcome.workOrder().depth()).isEqualTo(1);

      RunContext childContext = lastChildContext;
      assertThat(childContext).isNotNull();
      assertThat(childContext.parentRunId()).isEqualTo("run-parent-depth");
      try (RunContext.Scope childScope = RunContext.open(childContext);
          ProfileScope childProfile = openProfile(PROFILE)) {
        assertThatThrownBy(() -> service.dispatch(request("T2", "再委派", "key-nested")))
            .isInstanceOf(DelegationConflictException.class)
            .extracting(error -> ((DelegationConflictException) error).reason())
            .isEqualTo(DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED);
      }
    }
  }

  // ---------------------------------------------------------------- TC-023-04

  @Test
  @DisplayName("TC-023-04 有人值守：子运行提问时父运行同步等待，决定只落子 runId 一次，等人期不计预算")
  void tc023_04_interactiveChildQuestionRoutedToParent() throws Exception {
    CountDownLatch waiting = new CountDownLatch(1);
    CountDownLatch decision = new CountDownLatch(1);
    behavior = ChildBehavior.askThenWaitForDecision(waiting, decision, childResumeCalls);
    AtomicReference<WorkOrderOutcome> outcome = new AtomicReference<>();

    Thread dispatcher =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope runScope = openParentRun("run-parent-4");
                      ProfileScope profileScope = openProfile(PROFILE)) {
                    outcome.set(service.dispatch(request("T1", "需要补充信息", "key-ask")));
                  }
                });
    assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();

    // 父线程按 20ms 轮询子运行状态，父进入等待有一拍延迟：轮询等待后再读工单快照。
    awaitUntil(
        () -> coordinator.find("run-parent-4").orElseThrow().status() == RunStatus.WAITING_INPUT);
    WorkOrder order = workOrders.findByParentRunId("run-parent-4").get(0);
    assertThat(order.status()).isEqualTo(WorkOrderStatus.WAITING_INPUT);
    assertThat(coordinator.find("run-parent-4").orElseThrow().status())
        .isEqualTo(RunStatus.WAITING_INPUT);
    assertThat(coordinator.find(order.childRunId()).orElseThrow().status())
        .isEqualTo(RunStatus.WAITING_INPUT);

    // 等人期不计入活跃预算：推进时钟不会把父运行或子运行超时收口。
    clock.advance(Duration.ofSeconds(90));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find("run-parent-4").orElseThrow().status())
        .isEqualTo(RunStatus.WAITING_INPUT);
    assertThat(coordinator.find(order.childRunId()).orElseThrow().status())
        .isEqualTo(RunStatus.WAITING_INPUT);

    decision.countDown();
    dispatcher.join(15_000);

    WorkOrder finished = workOrders.findById(order.workOrderId()).orElseThrow();
    assertThat(finished.status()).isEqualTo(WorkOrderStatus.COMPLETED);
    assertThat(childResumeCalls.get()).isEqualTo(1);
    assertThat(outcome.get().workOrder().workOrderId()).isEqualTo(order.workOrderId());
  }

  @Test
  @DisplayName("TC-023-04 无人值守：子运行提问立即失败，零等待行")
  void tc023_04_unattendedChildFailsFastWithoutWaiting() {
    behavior = ChildBehavior.failImmediately(new IllegalStateException("无人值守：ask_user 不支持"));
    try (RunContext.Scope ignored = openParentRun("run-parent-5", false);
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = service.dispatch(request("T1", "无人值守", "key-unattended"));
      assertThat(outcome.workOrder().status()).isEqualTo(WorkOrderStatus.FAILED);
      assertThat(coordinator.find(outcome.workOrder().childRunId()).orElseThrow().status())
          .isEqualTo(RunStatus.FAILED);
      assertThat(runStore.findAllWaiting()).isEmpty();
    }
  }

  // ---------------------------------------------------------------- 052 回传结论 / 依据 / 未验证项

  @Test
  @DisplayName("052 模板追加不改原文，且不参与请求指纹：同参第二次派发仍命中 dedup")
  void evidenceTemplateDoesNotChangePromptOrFingerprint() {
    String original = "调查启动入口：ServeCommand 在哪个模块？";
    try (RunContext.Scope ignored = openParentRun("run-parent-052-template");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome first = service.dispatch(request("调查", original, "key-052-template"));
      WorkOrderOutcome replay = service.dispatch(request("调查", original, "key-052-template"));

      // 子运行拿到的是「原文 + 追加模板」，原文逐字在前。
      assertThat(lastChildPrompt.get()).startsWith(original);
      assertThat(lastChildPrompt.get())
          .contains(DelegationTaskTemplate.HEADING_CONCLUSION)
          .contains(DelegationTaskTemplate.HEADING_EVIDENCE)
          .contains(DelegationTaskTemplate.HEADING_UNVERIFIED);
      // 落库的 taskInputJson 仍是调用方原文（模板不入库、不进指纹）。
      assertThat(readJson(first.workOrder().taskInputJson()).path("prompt").asText())
          .isEqualTo(original);
      // 幂等键与指纹只看原文：同参重放命中 dedup，零第二个子运行。
      assertThat(replay.deduplicated()).isTrue();
      assertThat(replay.workOrder().workOrderId()).isEqualTo(first.workOrder().workOrderId());
      assertThat(childProcessCalls.get()).isEqualTo(1);
    }
  }

  @Test
  @DisplayName("052 子运行按模板回传：摘要三段齐全，依据可直接回查")
  void structuredChildReplyBecomesThreeSectionSummary() {
    behavior =
        ChildBehavior.completeImmediately(
            "## 结论\n启动入口是 ServeCommand。\n\n"
                + "## 依据\n- ServeCommand.java:88\n- SableOsApplication.java:12（未实跑）\n\n"
                + "## 未验证项\n未实际启动进程。");
    try (RunContext.Scope ignored = openParentRun("run-parent-052-structured");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = service.dispatch(request("调查入口", "查入口", "key-052-ok"));
      String summary = outcome.summaryForParent();

      assertThat(summary).contains("## 结论").contains("启动入口是 ServeCommand");
      assertThat(summary).contains("## 依据").contains("ServeCommand.java:88");
      assertThat(summary).contains("## 未验证项").contains("未实际启动进程");
      // 依据缺失标注不应出现。
      assertThat(summary).doesNotContain(DelegationResultSummary.MISSING_EVIDENCE);
      assertThat(outcome.workOrder().resultSummary()).isEqualTo(summary);
    }
  }

  @Test
  @DisplayName("052 子运行乱答：摘要标出缺失段，且仍经过脱敏")
  void unstructuredReplyWithSecretIsAnnotatedAndRedacted() {
    behavior = ChildBehavior.completeImmediately("大概能跑，配置里 token=sk-live-abcdefghijklmnop 应该没问题。");
    try (RunContext.Scope ignored = openParentRun("run-parent-052-messy");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = service.dispatch(request("调查", "随便查查", "key-052-messy"));
      String summary = outcome.summaryForParent();

      assertThat(summary).contains(DelegationResultSummary.MISSING_EVIDENCE);
      assertThat(summary).contains(DelegationResultSummary.MISSING_UNVERIFIED);
      assertThat(summary).doesNotContain("sk-live-abcdefghijklmnop");
      assertThat(summary).contains(SensitiveDataSanitizer.REDACTED);
    }
  }

  @Test
  @DisplayName("052 摘要上限极小：结论与未验证项保留，依据折叠为子会话引用")
  void tinySummaryBudgetFoldsEvidenceToChildSession() {
    DelegationSettings tight =
        new DelegationSettings(true, 1, 8, 2, 16, 120, false, false, 60_000L, false, true);
    DelegationService tightService = service(tight, null);
    behavior =
        ChildBehavior.completeImmediately(
            "## 结论\n可以启动。\n\n"
                + "## 依据\n"
                + "- a/VeryLongPath/SomeFile.java:123\n".repeat(20)
                + "\n\n"
                + "## 未验证项\n环境变量未验证。");
    try (RunContext.Scope ignored = openParentRun("run-parent-052-tight");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = tightService.dispatch(request("调查", "查启动", "key-052-tight"));
      String summary = outcome.summaryForParent();

      assertThat(summary.length()).isLessThanOrEqualTo(120);
      assertThat(summary).contains("## 结论").contains("可以启动");
      assertThat(summary).contains("## 未验证项").contains("环境变量未验证");
      assertThat(summary)
          .contains(
              DelegationResultSummary.EVIDENCE_FOLD_PREFIX + outcome.workOrder().childSessionId());
    }
  }

  @Test
  @DisplayName("052 开关关闭：子运行收到的 prompt 与 023 完全一致，摘要退回纯截断")
  void disablingEvidenceContractRestoresLegacyPromptAndSummary() {
    DelegationSettings legacy =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, false, false);
    DelegationService legacyService = service(legacy, null);
    behavior = ChildBehavior.completeImmediately("## 结论\n结论甲\n\n## 依据\nx.java:1");
    try (RunContext.Scope ignored = openParentRun("run-parent-052-legacy");
        ProfileScope profileScope = openProfile(PROFILE)) {
      WorkOrderOutcome outcome = legacyService.dispatch(request("调查", "原文指令", "key-052-legacy"));

      assertThat(lastChildPrompt.get()).isEqualTo("原文指令");
      assertThat(outcome.summaryForParent()).isEqualTo("## 结论\n结论甲\n\n## 依据\nx.java:1");
    }
  }

  // ---------------------------------------------------------------- 辅助

  private RunContext.Scope openParentRun(String runId) {
    return openParentRun(runId, true);
  }

  /** 轮询等待条件成立（父线程按 20ms 轮询子运行状态，状态传播有一拍延迟）。 */
  private static void awaitUntil(java.util.function.BooleanSupplier condition) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return;
      }
      try {
        Thread.sleep(20L);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private RunContext.Scope openParentRun(String runId, boolean interactive) {
    String actual =
        coordinator.accept(
            new RunCoordinator.Request(
                PARENT_SESSION_ID,
                PROFILE,
                "web_stream",
                RunMode.NORMAL,
                "u1",
                "trace-1",
                Duration.ofSeconds(60),
                null,
                interactive,
                Duration.ofSeconds(30),
                null),
            runId);
    coordinator.markRunning(actual);
    return RunContext.open(coordinator.context(actual));
  }

  private ProfileScope openProfile(String name) {
    return new ProfileScope(registry.get(name));
  }

  private static WorkOrderRequest request(String title, String prompt, String key) {
    return new WorkOrderRequest(
        key, null, DelegationMode.SYNC, title, prompt, Map.of(), Set.of(), null);
  }

  /** 预置一张仍在飞（非终态）的工单，用于配额占用样本。 */
  private static WorkOrder inFlightOrder(
      String workOrderId, String parentRunId, String idempotencyKey, String childRunId) {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    return new WorkOrder(
        workOrderId,
        parentRunId,
        PARENT_SESSION_ID,
        childRunId,
        "web:u1:agent:wo-" + workOrderId,
        idempotencyKey,
        "fp-" + idempotencyKey,
        PROFILE,
        PROFILE,
        DelegationMode.SYNC,
        1,
        "u1",
        "trace-1",
        "在飞工单",
        "{\"prompt\":\"p\",\"data\":{}}",
        List.of("grep"),
        null,
        60_000L,
        WorkOrderStatus.RUNNING,
        null,
        null,
        0L,
        null,
        null,
        null,
        now,
        now,
        null,
        now);
  }

  private static Principal principal() {
    return new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of());
  }

  private static RunAuditReader auditReader() {
    return runId ->
        new RunAuditReader.RunAuditSnapshot(
            runId,
            List.of(
                new RunAuditReader.LlmCallAuditRecord(
                    1L,
                    "child-session",
                    runId,
                    true,
                    1,
                    "mock",
                    "mock-model",
                    new Usage(10, 5, 15, null, null),
                    "trace-1",
                    true,
                    null,
                    12L,
                    Instant.parse("2026-01-01T00:00:00Z"))),
            List.of());
  }

  private static AccessAuthorizer authorizer() {
    AccessAuthorizer authorizer = mock(AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any())).thenAnswer(call -> call.getArgument(0));
    return authorizer;
  }

  /** 用给定设置（与可选工作区服务）重建一份委派服务，其余协作者沿用测试夹具。 */
  private DelegationService service(DelegationSettings custom, TaskWorkspaceService workspaces) {
    return new DefaultDelegationServiceImpl(
        registry,
        sessionManager,
        agentService,
        coordinator,
        workOrders,
        catalog,
        custom,
        new DelegationQuotaManager(custom.maxConcurrentPerParent(), custom.maxConcurrentGlobal()),
        auditReader(),
        authorizer(),
        null,
        new SensitiveDataSanitizer(List.of()),
        clock,
        workspaces);
  }

  /** 真实 025 服务（内存存储 + 临时目录），用于验证工作区接线而不伪造实现。 */
  private TaskWorkspaceService realWorkspaceService(TaskWorkspaceStore store, Path root) {
    return new com.sableos.core.filechange.DefaultTaskWorkspaceServiceImpl(
        store,
        (workspaceId, excludeRunId) -> List.of(),
        new DefaultAccessAuthorizer(false),
        root,
        com.sableos.core.filechange.GitWorktreeOptions.disabled(),
        Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
  }

  private static JsonNode readJson(String json) {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("测试输入不是合法 JSON", e);
    }
  }

  private static Profile crossAgentParent(
      String name, Set<String> delegatable, String targetName, Set<String> allowedDataFields) {
    return new Profile(
        name,
        "测试 Agent",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of(
            "read_file",
            "write_file",
            "grep",
            "ask_user",
            Profile.TOOL_DELEGATE_TASK,
            Profile.TOOL_QUERY_WORK_ORDER),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        new Profile.DelegationConfig(
            true,
            null,
            true,
            delegatable,
            List.of(
                new Profile.DelegationTargetRule(
                    targetName, Set.of("read_file"), allowedDataFields))));
  }

  private static Profile agentProfile(String name, Set<String> delegatable) {
    return new Profile(
        name,
        "测试 Agent",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of(
            "read_file",
            "write_file",
            "grep",
            "ask_user",
            Profile.TOOL_DELEGATE_TASK,
            Profile.TOOL_QUERY_WORK_ORDER),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        new Profile.DelegationConfig(true, null, true, delegatable, List.of()));
  }

  /**
   * ProfileContext 作用域：ProfileContext 只有 set / clear / replace / restore，没有 try-with-resources 形态。
   */
  private static final class ProfileScope implements AutoCloseable {
    private final Profile previous;

    private ProfileScope(Profile profile) {
      this.previous = ProfileContext.replace(profile);
    }

    @Override
    public void close() {
      ProfileContext.restore(previous);
    }
  }

  /** 子运行行为脚本：控制 mock AgentService 在子线程里如何收敛子运行。 */
  @FunctionalInterface
  private interface ChildBehavior {
    String run(DefaultDelegationServiceTest test, String runId, RunContext context)
        throws Exception;

    static ChildBehavior completeImmediately(String reply) {
      return (test, runId, context) -> {
        test.coordinator.complete(runId);
        return reply;
      };
    }

    static ChildBehavior failImmediately(RuntimeException error) {
      return (test, runId, context) -> {
        test.coordinator.fail(runId, error);
        throw error;
      };
    }

    static ChildBehavior blockUntilCancelled(CountDownLatch started) {
      return (test, runId, context) -> {
        started.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
          if (context.cancellationToken() != null && context.cancellationToken().isCancelled()) {
            test.coordinator.cancel(runId);
            return "";
          }
          Thread.sleep(20L);
        }
        test.coordinator.complete(runId);
        return "";
      };
    }

    static ChildBehavior askThenWaitForDecision(
        CountDownLatch waiting, CountDownLatch decision, AtomicInteger resumeCalls) {
      return (test, runId, context) -> {
        test.coordinator.markWaiting(runId, "req-1", "{\"schemaVersion\":1}", Map.of());
        waiting.countDown();
        if (!decision.await(15, TimeUnit.SECONDS)) {
          test.coordinator.fail(runId, new IllegalStateException("等待答复超时"));
          return "";
        }
        if (test.coordinator.resumeFromWaiting(runId, "req-1", Map.of())) {
          resumeCalls.incrementAndGet();
        }
        test.coordinator.complete(runId);
        return "子任务完成";
      };
    }
  }

  private static final class MutableClock extends Clock {
    private volatile Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  /** 测试工具目录：read_file / grep 只读，write_file 与 ask_user 为写（仅交互场景可透传 ask_user）。 */
  private static final class FakeToolCatalog implements ToolCatalog {
    private final Map<String, SableTool> tools = new ConcurrentHashMap<>();

    private FakeToolCatalog() {
      register("read_file", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("grep", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("write_file", ToolExecutionAttributes.WRITE_SERIAL);
      register("ask_user", ToolExecutionAttributes.WRITE_SERIAL);
      register(Profile.TOOL_DELEGATE_TASK, ToolExecutionAttributes.WRITE_SERIAL);
      register(Profile.TOOL_QUERY_WORK_ORDER, ToolExecutionAttributes.READ_ONLY_PARALLEL);
    }

    private void register(String name, ToolExecutionAttributes attributes) {
      tools.put(
          name,
          new SableTool() {
            @Override
            public String getName() {
              return name;
            }

            @Override
            public String getDescription() {
              return name;
            }

            @Override
            public String getInputSchema() {
              return "{}";
            }

            @Override
            public ToolExecutionAttributes executionAttributes() {
              return attributes;
            }

            @Override
            public ToolResult execute(JsonNode input) {
              return ToolResult.success("ok");
            }
          });
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      List<SableTool> result = new ArrayList<>();
      for (String name : profile.allDeclaredTools()) {
        SableTool tool = tools.get(name);
        if (tool != null) {
          result.add(tool);
        }
      }
      return List.copyOf(result);
    }

    @Override
    public SableTool find(String name) {
      return tools.get(name);
    }
  }
}
