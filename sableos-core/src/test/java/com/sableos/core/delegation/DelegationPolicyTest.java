package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：委派策略的纯内存求值（开关、深度、防环、门禁、三方交集与只读硬过滤）。 */
class DelegationPolicyTest {

  private final ToolCatalog catalog = new FakeCatalog();
  private final DelegationSettings settings = DelegationSettings.defaults();

  @Test
  @DisplayName("全局开关或单 Agent 未显式开启：无派工权")
  void requireEnabled() {
    Profile disabled = profile(false, Set.of("read_file"));
    assertThatThrownBy(() -> DelegationPolicy.requireEnabled(disabled, settings))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.DELEGATION_DISABLED);

    Profile enabled = profile(true, Set.of("read_file"));
    DelegationPolicy.requireEnabled(enabled, settings);
    assertThatThrownBy(
            () ->
                DelegationPolicy.requireEnabled(
                    enabled,
                    new DelegationSettings(false, 1, 8, 2, 16, 1024, false, false, 60_000L, false)))
        .isInstanceOf(DelegationConflictException.class);
  }

  @Test
  @DisplayName("v1 深度 1：当前运行已是子运行即拒绝再委派")
  void requireDepth() {
    DelegationPolicy.requireDepth(0, settings);
    assertThatThrownBy(() -> DelegationPolicy.requireDepth(1, settings))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED);
  }

  @Test
  @DisplayName("祖先链回溯：正常链路返回父运行；回环立即拒绝")
  void ancestorChainDetectsCycle() {
    MemoryWorkOrderStore store = new MemoryWorkOrderStore();
    store.createOrGetExisting(order("wo-1", "run-a", "run-b"));
    assertThat(DelegationPolicy.ancestorChain(store, "run-b", 4)).containsExactly("run-a");
    assertThat(DelegationPolicy.ancestorChain(store, "run-a", 4)).isEmpty();

    // 构造回环：run-c 的父是 run-d，run-d 的父又是 run-c。
    MemoryWorkOrderStore cyclic = new MemoryWorkOrderStore();
    cyclic.createOrGetExisting(order("wo-3", "run-c", "run-d"));
    cyclic.createOrGetExisting(order("wo-4", "run-d", "run-c"));
    assertThatThrownBy(() -> DelegationPolicy.ancestorChain(cyclic, "run-c", 4))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.CYCLE_DETECTED);
  }

  @Test
  @DisplayName("异步门禁：未开启即拒；开启后仍须显式独立预算")
  void requireMode() {
    WorkOrderRequest sync = request(DelegationMode.SYNC, null);
    DelegationPolicy.requireMode(sync, settings);

    WorkOrderRequest async = request(DelegationMode.ASYNC, 1000L);
    assertThatThrownBy(() -> DelegationPolicy.requireMode(async, settings))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.ASYNC_MODE_DISABLED);

    DelegationSettings asyncOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, true, 60_000L, false);
    DelegationPolicy.requireMode(async, asyncOn);
    assertThatThrownBy(
            () -> DelegationPolicy.requireMode(request(DelegationMode.ASYNC, null), asyncOn))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.ASYNC_BUDGET_REQUIRED);
  }

  @Test
  @DisplayName("三方交集 + 只读硬过滤：写工具、未声明工具、目录缺失工具与再委派能力全部剔除")
  void resolveGrantIntersection() {
    Profile parent = profile(true, Set.of("read_file", "grep", "write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k",
            null,
            DelegationMode.SYNC,
            "t",
            "p",
            Map.of(),
            Set.of(
                "read_file", "write_file", "not_declared", "missing_in_catalog", "delegate_task"),
            null);

    DelegationGrant grant =
        DelegationPolicy.resolveGrant(
            parent, parent, null, request, catalog, false, settings, true);

    assertThat(grant.effectiveTools()).containsExactly("read_file");
    assertThat(grant.readOnlyEnforced()).isTrue();
    assertThat(grant.interactionAllowed()).isFalse();
    assertThat(grant.workspaceId()).isNull();
  }

  @Test
  @DisplayName("有人值守时 ask_user 可透传；无人值守时剔除")
  void askUserOnlyWhenInteractive() {
    Profile parent = profile(true, Set.of("read_file", "ask_user"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k",
            null,
            DelegationMode.SYNC,
            "t",
            "p",
            Map.of(),
            Set.of("read_file", "ask_user"),
            null);

    DelegationGrant interactive =
        DelegationPolicy.resolveGrant(parent, parent, null, request, catalog, true, settings, true);
    assertThat(interactive.effectiveTools()).contains("ask_user", "read_file");

    DelegationGrant unattended =
        DelegationPolicy.resolveGrant(
            parent, parent, null, request, catalog, false, settings, true);
    assertThat(unattended.effectiveTools()).containsExactly("read_file");
  }

  @Test
  @DisplayName("交集为空：拒绝派发，不创建子运行")
  void emptyIntersectionRejected() {
    Profile parent = profile(true, Set.of("write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k", null, DelegationMode.SYNC, "t", "p", Map.of(), Set.of("write_file"), null);
    assertThatThrownBy(
            () ->
                DelegationPolicy.resolveGrant(
                    parent, parent, null, request, catalog, false, settings, true))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.NO_EFFECTIVE_TOOLS);
  }

  @Test
  @DisplayName("写入门禁关闭：即便调用方声称有工作区，写工具仍被只读硬过滤剔除")
  void writeGateOffKeepsReadOnlyFilterEvenWithWorkspace() {
    Profile parent = profile(true, Set.of("read_file", "write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k",
            null,
            DelegationMode.SYNC,
            "t",
            "p",
            Map.of(),
            Set.of("read_file", "write_file"),
            null);

    DelegationGrant grant =
        DelegationPolicy.resolveGrant(
            parent, parent, null, request, catalog, false, settings, true);

    assertThat(grant.effectiveTools()).containsExactly("read_file");
    assertThat(grant.readOnlyEnforced()).isTrue();
  }

  @Test
  @DisplayName("写入门禁开启但没有任务工作区：含写工具的交集以 WRITE_REQUIRES_TASK_WORKSPACE 拒绝")
  void writeGateOnWithoutWorkspaceRejected() {
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    Profile parent = profile(true, Set.of("read_file", "write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k",
            null,
            DelegationMode.SYNC,
            "t",
            "p",
            Map.of(),
            Set.of("read_file", "write_file"),
            null);

    assertThatThrownBy(
            () ->
                DelegationPolicy.resolveGrant(
                    parent, parent, null, request, catalog, false, writeOn, false))
        .isInstanceOf(DelegationConflictException.class)
        .extracting(error -> ((DelegationConflictException) error).reason())
        .isEqualTo(DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE);
  }

  @Test
  @DisplayName("写入门禁开启且有任务工作区：写工具进入交集，readOnlyEnforced=false")
  void writeGateOnWithWorkspaceAllowsWrite() {
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    Profile parent = profile(true, Set.of("read_file", "write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k",
            null,
            DelegationMode.SYNC,
            "t",
            "p",
            Map.of(),
            Set.of("read_file", "write_file"),
            null);

    DelegationGrant grant =
        DelegationPolicy.resolveGrant(parent, parent, null, request, catalog, false, writeOn, true);

    assertThat(grant.effectiveTools()).containsExactlyInAnyOrder("read_file", "write_file");
    assertThat(grant.readOnlyEnforced()).isFalse();
  }

  @Test
  @DisplayName("写入门禁开启但只请求只读工具：没有工作区也能派发，仍保持只读标记")
  void writeGateOnReadOnlyRequestNeedsNoWorkspace() {
    DelegationSettings writeOn =
        new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, true);
    Profile parent = profile(true, Set.of("read_file", "write_file"));
    WorkOrderRequest request =
        new WorkOrderRequest(
            "k", null, DelegationMode.SYNC, "t", "p", Map.of(), Set.of("read_file"), null);

    DelegationGrant grant =
        DelegationPolicy.resolveGrant(
            parent, parent, null, request, catalog, false, writeOn, false);

    assertThat(grant.effectiveTools()).containsExactly("read_file");
    assertThat(grant.readOnlyEnforced()).isTrue();
  }

  @Test
  @DisplayName("跨 Agent 数据最小化：只透传白名单字段")
  void taskDataFilteredByAllowedFields() {
    Map<String, Object> filtered =
        DelegationPolicy.filterTaskData(Map.of("topic", "A", "secret", "B"), Set.of("topic"));
    assertThat(filtered).containsOnlyKeys("topic");
  }

  private static WorkOrderRequest request(DelegationMode mode, Long asyncBudgetMs) {
    return new WorkOrderRequest("k", null, mode, "t", "p", Map.of(), Set.of(), asyncBudgetMs);
  }

  private static WorkOrder order(String workOrderId, String parentRunId, String childRunId) {
    return new WorkOrder(
        workOrderId,
        parentRunId,
        "web:u:agent",
        childRunId,
        "child-session-" + workOrderId,
        "key-" + workOrderId,
        "fp",
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "u",
        "trace",
        "t",
        "{}",
        List.of(),
        null,
        1000L,
        WorkOrderStatus.RUNNING,
        null,
        null,
        0L,
        null,
        null,
        null,
        java.time.Instant.parse("2026-01-01T00:00:00Z"),
        null,
        null,
        java.time.Instant.parse("2026-01-01T00:00:00Z"));
  }

  private static Profile profile(boolean delegationEnabled, Set<String> delegatable) {
    return new Profile(
        "agent",
        "测试",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of("read_file", "grep", "write_file", "ask_user", Profile.TOOL_DELEGATE_TASK),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20),
        Profile.ToolDiscoveryConfig.DISABLED,
        new Profile.DelegationConfig(delegationEnabled, null, true, delegatable, List.of()));
  }

  /** 目录：read_file / grep 只读；write_file / ask_user 为写；not_declared 不在 Profile 声明里。 */
  private static final class FakeCatalog implements ToolCatalog {
    private final Map<String, SableTool> tools = new ConcurrentHashMap<>();

    private FakeCatalog() {
      register("read_file", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("grep", ToolExecutionAttributes.READ_ONLY_PARALLEL);
      register("write_file", ToolExecutionAttributes.WRITE_SERIAL);
      register("ask_user", ToolExecutionAttributes.WRITE_SERIAL);
      register(Profile.TOOL_DELEGATE_TASK, ToolExecutionAttributes.WRITE_SERIAL);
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
