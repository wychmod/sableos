package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 054：只读子会话续派（同一子会话多张工单）的端到端验收。
 *
 * <p>刻意不走 mock：真实 {@link AgentService} + 真实 {@link ReActLoop} + 真实 {@link PromptBuilder} + 真实
 * {@link ToolExecutor}，只有模型是假的（{@link RecordingProvider} 记录每次收到的 messages）。
 * 这样「第二次子运行能看到第一次的历史」才是在证明生产链路，而不是在断言 mock 的桩。
 */
class DelegationContinuationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String PROFILE = "agent";
  private static final String OTHER_PROFILE = "other";
  private static final String PARENT_SESSION_ID = "web:u1:agent";
  private static final String PARENT_RUN = "run-parent-054";
  private static final String OTHER_PARENT_SESSION_ID = "web:u1:other-parent";
  private static final String OTHER_PARENT_RUN = "run-parent-054-other";
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  @TempDir Path workspace;

  private final ProfileRegistry registry = new ProfileRegistry();
  private final InMemorySessionManager sessions = new InMemorySessionManager();
  private final MemoryWorkOrderStore workOrders = new MemoryWorkOrderStore();
  private final RecordingProvider provider = new RecordingProvider();
  private final RunEventBus bus = new RunEventBus(64);
  private final java.util.concurrent.atomic.AtomicInteger runSeq =
      new java.util.concurrent.atomic.AtomicInteger();
  private final RunCoordinator coordinator =
      new RunCoordinator(
          new MemoryRunStore(),
          bus,
          Clock.fixed(NOW, ZoneOffset.UTC),
          Duration.ofSeconds(60),
          new SensitiveDataSanitizer(List.of()),
          false);

  private DefaultDelegationServiceImpl service;

  @BeforeEach
  void setUp() throws IOException {
    Files.createDirectories(workspace.resolve("agents").resolve(PROFILE));
    Files.writeString(
        workspace.resolve("agents").resolve(PROFILE).resolve("AGENT.md"),
        "你是只读调查助手。",
        StandardCharsets.UTF_8);
    // 父方委派池 = 只读（含 grep）；跨 Agent 门禁保持关闭，续派合法路径都走同一 Agent。
    registry.register(agentProfile(PROFILE, Set.of("read_file", "grep")));
    registry.register(agentProfile(OTHER_PROFILE, Set.of("read_file")));
    Session parent = new Session(PARENT_SESSION_ID, PROFILE, "web", "u1");
    parent.bindOwnership("u1", SessionVisibility.PROTECTED);
    sessions.put(PARENT_SESSION_ID, parent);
    service = newService(DelegationSettings.defaults(), mockAccessAuthorizer());
  }

  // ---------------------------------------------------------------- US1 / US2 主线

  @Test
  @DisplayName("054 首次调查 + 追问：同一 childSessionId，两张工单 / 两个子运行，第二次沿第一次材料继续查")
  void continuationReusesChildSessionAndCarriesHistory() throws Exception {
    WorkOrderOutcome first;
    WorkOrderOutcome second;
    try (AutoCloseable runScope = openParentRun(PARENT_RUN, "u1");
        PrincipalScope principalScope = openPrincipal("u1")) {
      first = service.dispatch(request("调查入口", "启动入口在哪个类？", "k-1"));
      second =
          service.dispatch(
              continuationRequest(
                  "追问环境变量", "这个环境变量在哪里读取？", "k-2", first.workOrder().workOrderId()));
    }

    // 同一 S、不同工单与不同子运行。
    assertThat(first.workOrder().status()).isEqualTo(WorkOrderStatus.COMPLETED);
    assertThat(second.workOrder().status()).isEqualTo(WorkOrderStatus.COMPLETED);
    assertThat(second.workOrder().childSessionId()).isEqualTo(first.workOrder().childSessionId());
    assertThat(second.workOrder().workOrderId()).isNotEqualTo(first.workOrder().workOrderId());
    assertThat(second.workOrder().childRunId()).isNotEqualTo(first.workOrder().childRunId());
    assertThat(second.workOrder().sourceWorkOrderId()).isEqualTo(first.workOrder().workOrderId());
    assertThat(first.workOrder().sourceWorkOrderId()).isNull();
    // 主会话 + 一个原子子会话：续派没有新开第二个子会话。
    assertThat(sessions.all()).hasSize(2);

    // 第二次子运行看到的 messages 含第一次的问答。
    List<List<ChatMessage>> sameSession =
        provider.callsForSession(second.workOrder().childSessionId());
    assertThat(sameSession).hasSize(2);
    String firstTurn = flatten(sameSession.get(0));
    assertThat(firstTurn).contains("启动入口在哪个类？");
    assertThat(firstTurn).doesNotContain("这个环境变量在哪里读取？");

    String secondTurn = flatten(sameSession.get(1));
    assertThat(secondTurn).contains("启动入口在哪个类？");
    assertThat(secondTurn).contains("answer-1：启动入口在哪个类？");
    assertThat(secondTurn).contains("这个环境变量在哪里读取？");
  }

  @Test
  @DisplayName("054 自动幂等键区分首派与续派，同内容不会串用同一结果")
  void autoIdempotencySeparatesContinuationFromInitialDispatch() throws Exception {
    WorkOrderOutcome first;
    WorkOrderOutcome continued;
    try (AutoCloseable runScope = openParentRun(PARENT_RUN, "u1");
        PrincipalScope principalScope = openPrincipal("u1")) {
      WorkOrderRequest initial =
          new WorkOrderRequest(
              "", null, DelegationMode.SYNC, "同题", "同一段任务内容", Map.of(), Set.of(), null);
      first = service.dispatch(initial);
      WorkOrderRequest continuation =
          new WorkOrderRequest(
              "",
              null,
              DelegationMode.SYNC,
              "同题",
              "同一段任务内容",
              Map.of(),
              Set.of(),
              null,
              first.workOrder().workOrderId());
      continued = service.dispatch(continuation);
    }

    assertThat(first.workOrder().idempotencyKey()).startsWith("auto-");
    assertThat(continued.workOrder().idempotencyKey()).startsWith("auto-");
    assertThat(continued.workOrder().idempotencyKey())
        .isNotEqualTo(first.workOrder().idempotencyKey());
    assertThat(continued.workOrder().workOrderId()).isNotEqualTo(first.workOrder().workOrderId());
  }

  @Test
  @DisplayName("054 目标 Agent 与来源工单不一致：拒绝，零子运行零新工单")
  void continuationTargetMustMatchSource() throws Exception {
    WorkOrder source =
        storeOrderWithTarget(
            "wo-target-other",
            "run-child-target-other",
            "web:u1:agent:wo-wo-target-other",
            WorkOrderStatus.COMPLETED,
            List.of("read_file"),
            OTHER_PROFILE);
    String before = parentSnapshot();

    try (AutoCloseable runScope = openParentRun(PARENT_RUN, "u1");
        PrincipalScope principalScope = openPrincipal("u1")) {
      assertThatThrownBy(
              () ->
                  service.dispatch(
                      continuationRequest("追问", "再查", "k-target", source.workOrderId())))
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).detail())
          .isEqualTo(ContinuationRejectionReason.TARGET_PROFILE_MISMATCH);
    }

    assertThat(parentSnapshot()).isEqualTo(before);
    assertThat(provider.calls()).isEmpty();
  }

  @Test
  @DisplayName("054 拒绝矩阵：其他主会话 / 其他主体 / 非 COMPLETED / 含写工具 / 子会话归档 / 来源不存在")
  void continuationRejectionMatrix() throws Exception {
    WorkOrder completed = runCompletedWorkOrder();

    // 其他主会话：来源工单的 parentSessionId 与当前父会话不同。
    assertContinuationRejected(
        OTHER_PARENT_SESSION_ID,
        completed.workOrderId(),
        ContinuationRejectionReason.SOURCE_SESSION_MISMATCH,
        "其他主会话不能通过工单编号续派");
    // 其他主体：来源工单属主是 u2，当前父会话属主是 u1，同一条父会话 id 也不能续派。
    WorkOrder foreignOwner =
        storeOrderWithOwner(
            "wo-foreign-owner",
            "run-child-foreign",
            "web:u2:agent:wo-wo-foreign-owner",
            WorkOrderStatus.COMPLETED,
            List.of("read_file"),
            "u2");
    assertContinuationRejected(
        PARENT_SESSION_ID,
        foreignOwner.workOrderId(),
        ContinuationRejectionReason.SOURCE_OWNER_MISMATCH,
        "其他主体的父会话不能续派他人的工单");
    // 非 COMPLETED。
    WorkOrder failed =
        storeOrder(
            "wo-failed",
            "run-child-failed",
            "web:u1:agent:wo-wo-failed",
            WorkOrderStatus.FAILED,
            List.of("read_file"));
    assertContinuationRejected(
        PARENT_SESSION_ID,
        failed.workOrderId(),
        ContinuationRejectionReason.SOURCE_NOT_COMPLETED,
        "失败工单不能续派");
    // 含写工具。
    WorkOrder writable =
        storeOrder(
            "wo-write",
            "run-child-write",
            "web:u1:agent:wo-wo-write",
            WorkOrderStatus.COMPLETED,
            List.of("read_file", "write_file"));
    assertContinuationRejected(
        PARENT_SESSION_ID,
        writable.workOrderId(),
        ContinuationRejectionReason.SOURCE_NOT_READ_ONLY,
        "含写工具的工单不能续派");
    // 子会话已归档。
    Session archivedChild = sessions.get(completed.childSessionId()).orElseThrow();
    archivedChild.replayHistory(archivedChild.messages());
    sessions.archive(completed.childSessionId());
    assertContinuationRejected(
        PARENT_SESSION_ID,
        completed.workOrderId(),
        ContinuationRejectionReason.CHILD_SESSION_UNUSABLE,
        "归档子会话不能续派");
    assertThat(provider.calls()).hasSize(1);

    // 来源工单不存在。
    assertContinuationRejected(
        PARENT_SESSION_ID, "wo-missing", ContinuationRejectionReason.SOURCE_NOT_FOUND, "来源工单不存在");
  }

  @Test
  @DisplayName("054 撤权后：来源工单的授权工具不再可用 → 来源工单不再可续派")
  void revocationMakesSourceIneligible() throws Exception {
    WorkOrder completed = runCompletedWorkOrder();
    // 撤权：把目标 Agent 的可委派池收窄到只剩 read_file，来源工单快照里的 grep 已失去授权。
    registry.register(agentProfile(PROFILE, Set.of("read_file")));

    assertContinuationRejected(
        PARENT_SESSION_ID,
        completed.workOrderId(),
        ContinuationRejectionReason.SOURCE_GRANT_REVOKED,
        "来源工单快照里 grep 的快照工具已不再可委派，续派必须 fail-closed");
  }

  @Test
  @DisplayName("054 并发两条追问：同一子会话上串行落历史，不丢、不重、顺序与提问一致")
  void concurrentContinuationsSerializeHistory() throws Exception {
    WorkOrder source = runCompletedWorkOrder();
    String childSessionId = source.childSessionId();
    int baseline = sessions.get(childSessionId).orElseThrow().messages().size();
    // 让模型调用慢一点：若两条追问没有串行，后一条会基于旧快照覆盖前一条，断言随即失败。
    provider.slowDown();
    CountDownLatch startGate = new CountDownLatch(1);

    List<Throwable> failures = new CopyOnWriteArrayList<>();
    List<Thread> workers = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      String key = "k-race-" + i;
      String prompt = "并发追问-" + i;
      String workerRun = PARENT_RUN + "-race-" + i;
      workers.add(
          Thread.ofVirtual()
              .start(
                  () -> {
                    try {
                      startGate.await(10, TimeUnit.SECONDS);
                      try (AutoCloseable runScope = openParentRun(workerRun, "u1");
                          PrincipalScope principalScope = openPrincipal("u1")) {
                        service.dispatch(
                            continuationRequest("并发追问", prompt, key, source.workOrderId()));
                      }
                    } catch (Throwable error) {
                      failures.add(error);
                    }
                  }));
    }
    startGate.countDown();
    for (Thread worker : workers) {
      worker.join(30_000);
    }

    assertThat(failures).isEmpty();
    List<SessionMessage> history = sessions.get(childSessionId).orElseThrow().messages();
    // 并发前的历史 + 两轮各「用户 + 助手」。
    assertThat(history).hasSize(baseline + 4);
    List<String> questions =
        history.stream()
            .filter(message -> message.role() == MessageRole.USER)
            .map(SessionMessage::content)
            .toList();
    // 子运行 prompt = 调用方原文 + 052 回传模板，因此按前缀匹配。
    assertThat(questions).anyMatch(text -> text.startsWith("并发追问-0"));
    assertThat(questions).anyMatch(text -> text.startsWith("并发追问-1"));
    // 每条追问后面紧跟的助手答复必须对应同一个问题：串行化的直接证据。
    for (int i = 0; i < history.size(); i++) {
      SessionMessage message = history.get(i);
      if (message.role() == MessageRole.USER && message.content().startsWith("并发追问-")) {
        SessionMessage reply = history.get(i + 1);
        assertThat(reply.role()).isEqualTo(MessageRole.ASSISTANT);
        // 假模型把问题首行回显进答复：答复紧跟对应问题，是「按取锁顺序串行」的直接证据。
        assertThat(reply.content()).contains(message.content().substring(0, "并发追问-0".length()));
      }
    }
    // 两张续派工单都落库，且都指向同一子会话。
    List<WorkOrder> chain = workOrders.findByChildSessionId(childSessionId);
    assertThat(chain).hasSize(3);
    assertThat(chain).allMatch(order -> childSessionId.equals(order.childSessionId()));
    assertThat(chain.stream().filter(order -> order.status() == WorkOrderStatus.COMPLETED).count())
        .isEqualTo(3);
  }

  // ---------------------------------------------------------------- US3 子会话查询

  @Test
  @DisplayName("054 续派候选：按父会话列出已完成的只读工单；索引缺失时从库补查")
  void continuationCandidatesComeFromDatabaseWhenIndexMissing() throws Exception {
    runCompletedWorkOrder();
    Principal user = new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of());

    List<DelegationContinuationIndex.ContinuationView> direct =
        service.listContinuationCandidates(user, PARENT_SESSION_ID);
    assertThat(direct).hasSize(1);
    assertThat(direct.get(0).status()).isEqualTo("COMPLETED");
    assertThat(direct.get(0).continuationCount()).isEqualTo(1);
    assertThat(direct.get(0).summary()).isNotBlank();

    // 新装配的实例（模拟进程重启 / 索引为空）：仍能查到同一份候选。
    DefaultDelegationServiceImpl restarted =
        newService(DelegationSettings.defaults(), mockAccessAuthorizer());
    assertThat(restarted.continuationIndexSnapshot()).isEmpty();
    List<DelegationContinuationIndex.ContinuationView> rebuilt =
        restarted.listContinuationCandidates(user, PARENT_SESSION_ID);
    assertThat(rebuilt).hasSize(1);
    assertThat(rebuilt.get(0).workOrderId()).isEqualTo(direct.get(0).workOrderId());
    // 只读查询不写索引（索引只由终态路径维护），重启后的补查也不预热。
    assertThat(restarted.continuationIndexSnapshot()).isEmpty();
  }

  @Test
  @DisplayName("054 续派候选：其他主体的父会话 403；不存在的父会话按空列表返回（不泄露存在性）")
  void continuationCandidatesEnforceSessionAccess() throws Exception {
    runCompletedWorkOrder();
    DefaultAccessAuthorizer strict = new DefaultAccessAuthorizer(true);
    service = newService(DelegationSettings.defaults(), strict);
    Principal stranger = new Principal("u2", PrincipalType.USER, Set.of("user"), Set.of());

    assertThatThrownBy(() -> service.listContinuationCandidates(stranger, PARENT_SESSION_ID))
        .isInstanceOf(com.sableos.core.security.ForbiddenException.class);
    assertThat(service.listContinuationCandidates(stranger, "web:u2:missing")).isEmpty();
  }

  @Test
  @DisplayName("054 续派候选：失败工单与含写工具工单都不进候选")
  void candidatesExcludeFailedAndWritable() throws Exception {
    WorkOrder completed = runCompletedWorkOrder();
    storeOrder(
        "wo-bad",
        "run-child-bad",
        "web:u1:agent:wo-wo-bad",
        WorkOrderStatus.FAILED,
        List.of("read_file"));
    storeOrder(
        "wo-w",
        "run-child-w",
        "web:u1:agent:wo-wo-w",
        WorkOrderStatus.COMPLETED,
        List.of("write_file"));
    Principal user = new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of());

    List<DelegationContinuationIndex.ContinuationView> candidates =
        service.listContinuationCandidates(user, PARENT_SESSION_ID);
    assertThat(candidates)
        .extracting(DelegationContinuationIndex.ContinuationView::workOrderId)
        .containsExactly(completed.workOrderId());
  }

  @Test
  @DisplayName("054 续派候选：同子会话最新工单失败时，仍回退到上一次 COMPLETED 只读工单")
  void candidateFallsBackToLatestEligibleWhenNewestFailed() throws Exception {
    WorkOrder completed = runCompletedWorkOrder();
    storeOrderWithTargetAt(
        "wo-later-failed",
        "run-child-later-failed",
        completed.childSessionId(),
        WorkOrderStatus.FAILED,
        List.of("read_file"),
        PROFILE,
        NOW.plusSeconds(5));
    Principal user = new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of());

    List<DelegationContinuationIndex.ContinuationView> candidates =
        service.listContinuationCandidates(user, PARENT_SESSION_ID);

    assertThat(candidates).hasSize(1);
    assertThat(candidates.get(0).workOrderId()).isEqualTo(completed.workOrderId());
    assertThat(candidates.get(0).continuationCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("054 连续两次续派：同一子会话累计 3 张工单，历史按顺序追加")
  void chainedContinuationsAppendInOrder() throws Exception {
    WorkOrderOutcome first;
    WorkOrderOutcome second;
    WorkOrderOutcome third;
    try (AutoCloseable runScope = openParentRun(PARENT_RUN, "u1");
        PrincipalScope principalScope = openPrincipal("u1")) {
      first = service.dispatch(request("第一问", "问题一", "k-1"));
      second =
          service.dispatch(
              continuationRequest("第二问", "问题二", "k-2", first.workOrder().workOrderId()));
      third =
          service.dispatch(
              continuationRequest("第三问", "问题三", "k-3", second.workOrder().workOrderId()));
    }

    assertThat(sessions.all()).hasSize(2);
    assertThat(third.workOrder().childSessionId()).isEqualTo(first.workOrder().childSessionId());
    List<SessionMessage> history =
        sessions.get(first.workOrder().childSessionId()).orElseThrow().messages();
    // 每轮一问一答，共 6 条，顺序与派发一致。
    assertThat(history).hasSize(6);
    assertThat(history.get(0).content()).contains("问题一");
    assertThat(history.get(2).content()).contains("问题二");
    assertThat(history.get(4).content()).contains("问题三");

    List<DelegationContinuationIndex.ContinuationView> candidates =
        service.listContinuationCandidates(
            new Principal("u1", PrincipalType.USER, Set.of("user"), Set.of()), PARENT_SESSION_ID);
    // 同一子会话累计 3 张工单，候选里只出现一次，且指向最近一张。
    assertThat(candidates).hasSize(1);
    assertThat(candidates.get(0).continuationCount()).isEqualTo(3);
    assertThat(candidates.get(0).childSessionId()).isEqualTo(first.workOrder().childSessionId());
  }

  // ---------------------------------------------------------------- 辅助

  /** 派一张已完成的只读工单，返回其最终快照（测试里最常用的前置条件）。 */
  private WorkOrder runCompletedWorkOrder() throws Exception {
    try (AutoCloseable runScope = openParentRun(PARENT_RUN, "u1");
        PrincipalScope principalScope = openPrincipal("u1")) {
      return service.dispatch(request("调查", "查一下", "k-1")).workOrder();
    }
  }

  /** 断言续派被拒且不产生任何副作用。 */
  private void assertContinuationRejected(
      String parentSessionId,
      String sourceWorkOrderId,
      ContinuationRejectionReason expected,
      String why)
      throws Exception {
    String before = parentSnapshot();
    int callsBefore = provider.calls().size();
    // 以另一条主会话 / 另一主体打开父运行，才能真实覆盖「归属不符」两条。
    String owner = parentSessionId.equals(PARENT_SESSION_ID) ? "u1" : "u2";
    Session session = new Session(parentSessionId, PROFILE, "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    sessions.put(parentSessionId, session);
    String runId =
        "run-" + Integer.toHexString(parentSessionId.hashCode()) + "-" + runSeq.incrementAndGet();
    try (AutoCloseable runScope = openParentRun(runId, owner, parentSessionId);
        PrincipalScope principalScope = openPrincipal(owner)) {
      assertThatThrownBy(
              () ->
                  service.dispatch(
                      continuationRequest("追问", "再查", "k-" + sourceWorkOrderId, sourceWorkOrderId)))
          .as(why)
          .isInstanceOf(DelegationConflictException.class)
          .extracting(error -> ((DelegationConflictException) error).detail())
          .isEqualTo(expected);
    }
    assertThat(parentSnapshot()).isEqualTo(before);
    assertThat(provider.calls()).hasSize(callsBefore);
  }

  private String parentSnapshot() {
    // 只统计本用例真正关心的两张父运行：默认父运行与「其他主会话」父运行。
    List<String> ids = new ArrayList<>();
    List<String> childSessions = new ArrayList<>();
    for (String parentRun : List.of(PARENT_RUN, OTHER_PARENT_RUN)) {
      workOrders.findByParentRunId(parentRun).forEach(order -> ids.add(order.workOrderId()));
    }
    for (String sessionId : List.of(PARENT_SESSION_ID, OTHER_PARENT_SESSION_ID)) {
      workOrders
          .findByParentSessionId(sessionId)
          .forEach(order -> childSessions.add(order.childSessionId()));
    }
    return String.join(",", ids)
        + "|sessions="
        + String.join(",", childSessions)
        + "|calls="
        + provider.calls().size();
  }

  private WorkOrder storeOrder(
      String workOrderId,
      String childRunId,
      String childSessionId,
      WorkOrderStatus status,
      List<String> grantedTools) {
    return storeOrderWithTarget(
        workOrderId, childRunId, childSessionId, status, grantedTools, PROFILE);
  }

  private WorkOrder storeOrderWithOwner(
      String workOrderId,
      String childRunId,
      String childSessionId,
      WorkOrderStatus status,
      List<String> grantedTools,
      String owner) {
    WorkOrder order =
        new WorkOrder(
            workOrderId,
            "source-run",
            PARENT_SESSION_ID,
            childRunId,
            childSessionId,
            "k-" + workOrderId,
            "fp-" + workOrderId,
            PROFILE,
            PROFILE,
            DelegationMode.SYNC,
            1,
            owner,
            "trace",
            "预置工单",
            "{\"prompt\":\"p\",\"data\":{}}",
            grantedTools,
            null,
            60_000L,
            status,
            status == WorkOrderStatus.COMPLETED ? "已完成摘要" : null,
            null,
            0L,
            null,
            null,
            null,
            NOW,
            NOW,
            status.isTerminal() ? NOW : null,
            NOW,
            null);
    workOrders.createOrGetExisting(order);
    sessions
        .get(childSessionId)
        .orElseGet(
            () -> {
              Session child = new Session(childSessionId, PROFILE, "web", "u1");
              child.bindOwnership(owner, SessionVisibility.PROTECTED);
              sessions.put(childSessionId, child);
              return child;
            });
    return order;
  }

  private WorkOrder storeOrderWithTarget(
      String workOrderId,
      String childRunId,
      String childSessionId,
      WorkOrderStatus status,
      List<String> grantedTools,
      String targetProfileName) {
    return storeOrderWithTargetAt(
        workOrderId, childRunId, childSessionId, status, grantedTools, targetProfileName, NOW);
  }

  private WorkOrder storeOrderWithTargetAt(
      String workOrderId,
      String childRunId,
      String childSessionId,
      WorkOrderStatus status,
      List<String> grantedTools,
      String targetProfileName,
      Instant createdAt) {
    WorkOrder order =
        new WorkOrder(
            workOrderId,
            "source-run",
            PARENT_SESSION_ID,
            childRunId,
            childSessionId,
            "k-" + workOrderId,
            "fp-" + workOrderId,
            PROFILE,
            targetProfileName,
            DelegationMode.SYNC,
            1,
            "u1",
            "trace",
            "预置工单",
            "{\"prompt\":\"p\",\"data\":{}}",
            grantedTools,
            null,
            60_000L,
            status,
            status == WorkOrderStatus.COMPLETED ? "已完成摘要" : null,
            null,
            0L,
            null,
            null,
            null,
            createdAt,
            createdAt,
            status.isTerminal() ? createdAt : null,
            createdAt,
            null);
    workOrders.createOrGetExisting(order);
    if (status == WorkOrderStatus.COMPLETED) {
      sessions
          .get(childSessionId)
          .orElseGet(
              () -> {
                Session child = new Session(childSessionId, PROFILE, "web", "u1");
                child.bindOwnership("u1", SessionVisibility.PROTECTED);
                sessions.put(childSessionId, child);
                return child;
              });
    }
    return order;
  }

  private static WorkOrderRequest request(String title, String prompt, String key) {
    return new WorkOrderRequest(
        key, null, DelegationMode.SYNC, title, prompt, Map.of(), Set.of(), null);
  }

  private static WorkOrderRequest continuationRequest(
      String title, String prompt, String key, String sourceWorkOrderId) {
    return new WorkOrderRequest(
        key, null, DelegationMode.SYNC, title, prompt, Map.of(), Set.of(), null, sourceWorkOrderId);
  }

  private AutoCloseable openParentRun(String runId, String owner) {
    return openParentRun(runId, owner, PARENT_SESSION_ID);
  }

  private AutoCloseable openParentRun(String runId, String owner, String sessionId) {
    String actual =
        coordinator.accept(
            new RunCoordinator.Request(
                sessionId,
                PROFILE,
                "web_stream",
                RunMode.NORMAL,
                owner,
                "trace-054",
                Duration.ofSeconds(60),
                null,
                false,
                Duration.ofSeconds(30),
                null),
            runId);
    coordinator.markRunning(actual);
    // 委派入口按 ProfileContext 取父 Agent（023 惯例），测试必须与生产入口一样先安装它。
    ProfileContext.replace(registry.get(PROFILE));
    return new CompositeScope(
        RunContext.open(coordinator.context(actual)), () -> ProfileContext.restore(null));
  }

  /** 组合作用域：按逆序关闭。 */
  private record CompositeScope(AutoCloseable first, AutoCloseable second)
      implements AutoCloseable {
    @Override
    public void close() {
      closeQuietly(second);
      closeQuietly(first);
    }

    private static void closeQuietly(AutoCloseable closeable) {
      try {
        closeable.close();
      } catch (Exception ignored) {
        // 测试收尾：作用域恢复失败不掩盖断言结果。
      }
    }
  }

  private static PrincipalScope openPrincipal(String id) {
    return new PrincipalScope(new Principal(id, PrincipalType.USER, Set.of("user"), Set.of()));
  }

  private static String flatten(List<ChatMessage> messages) {
    StringBuilder builder = new StringBuilder();
    for (ChatMessage message : messages) {
      if (message.content() != null) {
        builder.append(message.content()).append('\n');
      }
    }
    return builder.toString();
  }

  private DefaultDelegationServiceImpl newService(
      DelegationSettings settings, AccessAuthorizer authorizer) {
    ToolCatalog catalog = toolCatalog();
    PromptBuilder promptBuilder =
        new PromptBuilder(
            new ContextLoader(workspace.resolve("agents"), workspace, workspace.resolve("skills")),
            catalog,
            null);
    ToolExecutor toolExecutor =
        new ToolExecutor(
            catalog, mock(ToolInvocationAuditor.class), new SensitiveDataSanitizer(List.of()));
    ReActLoop loop = new ReActLoop(provider, promptBuilder, toolExecutor);
    AgentService agentService = new AgentService(registry, loop, sessions, coordinator);
    return new DefaultDelegationServiceImpl(
        registry,
        sessions,
        agentService,
        coordinator,
        workOrders,
        catalog,
        settings,
        new DelegationQuotaManager(
            settings.maxConcurrentPerParent(), settings.maxConcurrentGlobal()),
        runId -> new RunAuditReader.RunAuditSnapshot(runId, List.of(), List.of()),
        authorizer,
        mock(InteractionService.class),
        new SensitiveDataSanitizer(List.of()),
        Clock.fixed(NOW, ZoneOffset.UTC),
        (TaskWorkspaceService) null);
  }

  private static AccessAuthorizer mockAccessAuthorizer() {
    AccessAuthorizer authorizer = mock(AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any())).thenAnswer(call -> call.getArgument(0));
    return authorizer;
  }

  /** 只读工具目录：read_file / grep 只读，write_file 写；无工具实际执行（模型从不请求）。 */
  private static ToolCatalog toolCatalog() {
    Map<String, SableTool> tools = new ConcurrentHashMap<>();
    registerTool(tools, "read_file", ToolExecutionAttributes.READ_ONLY_PARALLEL);
    registerTool(tools, "grep", ToolExecutionAttributes.READ_ONLY_PARALLEL);
    registerTool(tools, "write_file", ToolExecutionAttributes.WRITE_SERIAL);
    registerTool(tools, Profile.TOOL_DELEGATE_TASK, ToolExecutionAttributes.WRITE_SERIAL);
    registerTool(tools, Profile.TOOL_QUERY_WORK_ORDER, ToolExecutionAttributes.READ_ONLY_PARALLEL);
    return new ToolCatalog() {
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
    };
  }

  private static void registerTool(
      Map<String, SableTool> tools, String name, ToolExecutionAttributes attributes) {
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

  private static Profile agentProfile(String name, Set<String> delegatable) {
    return new Profile(
        name,
        "测试 Agent",
        new Profile.Identity(name, "你是只读调查助手。"),
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of(
            "read_file",
            "grep",
            "write_file",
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

  /** 有界内存会话管理：模拟 JpaSessionManager 的「取既有行 / 新建子会话 / 软归档」语义。 */
  private static final class InMemorySessionManager implements SessionManager {

    private final ConcurrentMap<String, Session> rows = new ConcurrentHashMap<>();

    void put(String id, Session session) {
      rows.put(id, session);
    }

    List<Session> all() {
      return List.copyOf(rows.values());
    }

    @Override
    public Session getOrCreate(String channel, String userId, String profileName) {
      String id = SessionManager.sessionId(channel, userId, profileName);
      return rows.computeIfAbsent(
          id,
          key -> {
            Session session = new Session(key, profileName, channel, userId);
            session.bindOwnership(userId, SessionVisibility.PROTECTED);
            return session;
          });
    }

    @Override
    public Session createChildSession(
        String channel,
        String userId,
        String targetProfileName,
        String workOrderId,
        String ownerPrincipalId,
        SessionVisibility visibility) {
      String id = SessionManager.childSessionId(channel, userId, targetProfileName, workOrderId);
      Session existing = rows.get(id);
      if (existing != null) {
        return existing;
      }
      Session child = new Session(id, targetProfileName, channel, userId);
      child.bindOwnership(ownerPrincipalId, visibility);
      rows.put(id, child);
      return child;
    }

    @Override
    public Optional<Session> get(String sessionId) {
      return Optional.ofNullable(rows.get(sessionId));
    }

    @Override
    public boolean archive(String sessionId) {
      Session session = rows.get(sessionId);
      if (session == null) {
        return false;
      }
      rows.put(
          sessionId,
          Session.rehydrate(
              session.id(),
              session.profileName(),
              session.channel(),
              session.userId(),
              "archived",
              session.createdAt(),
              session.lastActiveAt(),
              session.messages(),
              session.ownerPrincipalId(),
              session.visibility(),
              session.historyVersion()));
      return true;
    }

    @Override
    public List<Session> listRecent(int limit, String status) {
      if (limit <= 0) {
        return List.of();
      }
      return rows.values().stream()
          .filter(session -> status == null || status.isBlank() || status.equals(session.status()))
          .sorted(Comparator.comparing(Session::lastActiveAt).reversed())
          .limit(limit)
          .toList();
    }

    /**
     * 持久化语义：capture 模式把内存快照按值复制进表，绝不与运行实例共享可变历史。
     *
     * <p>真实的 {@code JpaSessionManager.save} 不会回读；这里必须显式复制，否则「并发续派」用例会读到同一个对象而失去意义。
     */
    @Override
    public void save(Session session) {
      rows.computeIfPresent(
          session.id(),
          (key, ignored) -> {
            // 保持已有行的归属与状态（归档标记不被 save 冲掉），只替换历史与活跃时间。
            return Session.rehydrate(
                session.id(),
                session.profileName(),
                session.channel(),
                session.userId(),
                ignored.status(),
                ignored.createdAt(),
                session.lastActiveAt(),
                session.messages(),
                ignored.ownerPrincipalId(),
                ignored.visibility(),
                session.historyVersion());
          });
    }
  }

  /** 依次记录每次模型调用；答复按调用顺序编号，便于断言「第二次能看到第一次的答复」。 */
  private static final class RecordingProvider implements ProviderService {

    private final List<Recorded> calls = new CopyOnWriteArrayList<>();
    private volatile boolean slow = false;

    /** 每次模型调用慢 120ms：把「未串行」时的旧快照覆盖窗口放大到必然触发。 */
    void slowDown() {
      this.slow = true;
    }

    private void maybeSlow() {
      if (!slow) {
        return;
      }
      try {
        Thread.sleep(120L);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      maybeSlow();
      ChatMessage lastUser =
          request.messages().stream()
              .filter(message -> message.role() == ChatMessage.Role.USER)
              .reduce((first, second) -> second)
              .orElse(null);
      String question = lastUser == null || lastUser.content() == null ? "" : lastUser.content();
      String reply = "answer-" + (calls.size() + 1) + "：" + firstNonBlankLine(question);
      calls.add(new Recorded(sessionId, request.messages()));
      return new ProviderResponse(reply, List.of(), null);
    }

    /** 取最后一条用户正文里的首个非空行，让答复可回显问题要点。 */
    private static String firstNonBlankLine(String content) {
      for (String line : content.split("\n")) {
        String trimmed = line.strip();
        if (!trimmed.isEmpty()) {
          return trimmed;
        }
      }
      return "";
    }

    @Override
    public ProviderResponse chatStream(
        String sessionId,
        Profile profile,
        ProviderRequest request,
        com.sableos.core.provider.StreamDeltaConsumer consumer,
        com.sableos.core.run.CancellationToken token) {
      return chat(sessionId, profile, request);
    }

    List<Recorded> calls() {
      return List.copyOf(calls);
    }

    /** 某会话上的全部模型调用（按发生顺序）各自收到的 messages 快照。 */
    List<List<ChatMessage>> callsForSession(String sessionId) {
      return calls.stream()
          .filter(call -> call.sessionId().equals(sessionId))
          .map(Recorded::messages)
          .toList();
    }

    record Recorded(String sessionId, List<ChatMessage> messages) {}
  }

  private static final class PrincipalScope implements AutoCloseable {
    private final PrincipalContext.Scope delegate;

    private PrincipalScope(Principal principal) {
      this.delegate = PrincipalContext.open(principal);
    }

    @Override
    public void close() {
      delegate.close();
    }
  }
}
