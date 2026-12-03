package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ToolCallRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 021 TC-021-03 / TC-021-04：只读批次真实重叠、写入 / 未知类别串行屏障、原序回填，以及取消后排队调用零启动。
 *
 * <p>全部用 {@link CountDownLatch} 做确定性重叠验证，零 {@code Thread.sleep}。
 */
class ParallelToolDispatcherTest {

  private static final String SESSION = "s-1";

  private final SnapshotAuditor auditor = new SnapshotAuditor();
  private final Catalog catalog = new Catalog();

  @AfterEach
  void clearContext() {
    com.sableos.core.profile.ProfileContext.clear();
  }

  @Test
  @DisplayName("只读真实重叠且不超并发限额；未知 / 写串行；结果按原请求顺序回填")
  void parallelReadsOverlapAndSerialBarriersHold() throws Exception {
    CountDownLatch bothReadsStarted = new CountDownLatch(2);
    CountDownLatch releaseReads = new CountDownLatch(1);
    AtomicInteger inFlight = new AtomicInteger();
    AtomicInteger maxInFlight = new AtomicInteger();
    List<String> observedOrder = new CopyOnWriteArrayList<>();

    catalog.register(
        readOnlyTool(
            "read_1", bothReadsStarted, releaseReads, inFlight, maxInFlight, observedOrder));
    catalog.register(
        readOnlyTool(
            "read_2", bothReadsStarted, releaseReads, inFlight, maxInFlight, observedOrder));
    catalog.register(
        serialTool("unknown_3", ToolExecutionAttributes.DEFAULT_UNKNOWN, observedOrder));
    catalog.register(serialTool("write_4", ToolExecutionAttributes.WRITE_SERIAL, observedOrder));
    catalog.register(serialTool("write_5", ToolExecutionAttributes.WRITE_SERIAL, observedOrder));

    ToolExecutor executor = new ToolExecutor(catalog, auditor);
    ParallelToolDispatcher dispatcher = new ParallelToolDispatcher(executor, catalog, 2, null);
    com.sableos.core.profile.ProfileContext.set(profile());

    List<ToolCallRequest> calls =
        List.of(
            new ToolCallRequest("c-1", "read_1", "{}"),
            new ToolCallRequest("c-2", "read_2", "{}"),
            new ToolCallRequest("c-3", "unknown_3", "{}"),
            new ToolCallRequest("c-4", "write_4", "{}"),
            new ToolCallRequest("c-5", "write_5", "{}"));

    // 释放门闩的线程：等两个读取都进入后放开（若串行执行，等待会超时）。
    Thread releaser =
        new Thread(
            () -> {
              try {
                bothReadsStarted.await(5, TimeUnit.SECONDS);
                releaseReads.countDown();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              }
            });
    releaser.start();

    ParallelToolDispatcher.DispatchOutcome outcome =
        dispatcher.dispatch(SESSION, profile(), ToolGrant.fromProfile(profile()), calls, null);
    releaser.join(5_000);

    assertThat(bothReadsStarted.getCount()).isZero();
    assertThat(maxInFlight.get()).isEqualTo(2);
    assertThat(outcome.haltedEarly()).isFalse();
    assertThat(outcome.results())
        .extracting(r -> r.request().name())
        .containsExactly("read_1", "read_2", "unknown_3", "write_4", "write_5");
    assertThat(outcome.results()).extracting(r -> r.originalIndex()).containsExactly(0, 1, 2, 3, 4);
    // 屏障：未知与写严格串行；两个读取都先于未知项（并发下 read_1/read_2 自身先后不定）
    assertThat(observedOrder).containsSubsequence("unknown_3", "write_4", "write_5");
    assertThat(observedOrder.indexOf("unknown_3")).isGreaterThan(observedOrder.indexOf("read_1"));
    assertThat(observedOrder.indexOf("unknown_3")).isGreaterThan(observedOrder.indexOf("read_2"));
    assertThat(auditor.executionModes).hasSize(5).containsOnly(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("取消后排队调用零启动，在途项按真实结果落 REAL 审计")
  void cancellationStopsQueuedCalls() throws Exception {
    CountDownLatch firstTwoStarted = new CountDownLatch(2);
    CountDownLatch releaseFirstTwo = new CountDownLatch(1);
    AtomicInteger read3Starts = new AtomicInteger();
    AtomicInteger inFlight = new AtomicInteger();
    List<String> observedOrder = new CopyOnWriteArrayList<>();

    catalog.register(blockingTool("read_1", firstTwoStarted, releaseFirstTwo));
    catalog.register(blockingTool("read_2", firstTwoStarted, releaseFirstTwo));
    catalog.register(
        new StubTool(
            "read_3",
            ToolExecutionAttributes.READ_ONLY_PARALLEL,
            input -> {
              read3Starts.incrementAndGet();
              return ToolResult.success("read_3");
            }));

    com.sableos.core.run.CancellationToken token = new com.sableos.core.run.CancellationToken();
    ToolExecutor executor = new ToolExecutor(catalog, auditor);
    ParallelToolDispatcher dispatcher = new ParallelToolDispatcher(executor, catalog, 2, null);
    com.sableos.core.profile.ProfileContext.set(profile());

    List<ToolCallRequest> calls =
        List.of(
            new ToolCallRequest("c-1", "read_1", "{}"),
            new ToolCallRequest("c-2", "read_2", "{}"),
            new ToolCallRequest("c-3", "read_3", "{}"));

    ParallelToolDispatcher.ExecutionGate gate =
        new ParallelToolDispatcher.ExecutionGate() {
          @Override
          public boolean isHalted() {
            return token.isCancelled();
          }

          @Override
          public String haltReason() {
            return "运行已取消";
          }
        };

    Thread canceller =
        new Thread(
            () -> {
              try {
                firstTwoStarted.await(5, TimeUnit.SECONDS);
                token.cancel(com.sableos.core.run.CancellationToken.Cause.USER_CANCELLED);
                releaseFirstTwo.countDown();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              }
            });
    canceller.start();

    ParallelToolDispatcher.DispatchOutcome outcome =
        dispatcher.dispatch(SESSION, profile(), ToolGrant.fromProfile(profile()), calls, gate);
    canceller.join(5_000);

    assertThat(firstTwoStarted.getCount()).isZero();
    assertThat(read3Starts.get()).isZero();
    assertThat(outcome.haltedEarly()).isTrue();
    assertThat(outcome.skippedCount()).isEqualTo(1);
    assertThat(outcome.results())
        .extracting(r -> r.request().name())
        .containsExactly("read_1", "read_2");
    assertThat(auditor.executionModes).hasSize(2).containsOnly(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("批次计划：连续只读合并，写 / 未知 / 不可用各自成串行步，孤立只读退化为串行")
  void planSplitsContiguousReads() {
    catalog.register(
        new StubTool(
            "r1", ToolExecutionAttributes.READ_ONLY_PARALLEL, input -> ToolResult.success("")));
    catalog.register(
        new StubTool(
            "r2", ToolExecutionAttributes.READ_ONLY_PARALLEL, input -> ToolResult.success("")));
    catalog.register(
        new StubTool("w1", ToolExecutionAttributes.WRITE_SERIAL, input -> ToolResult.success("")));
    catalog.register(
        new StubTool(
            "r3", ToolExecutionAttributes.READ_ONLY_PARALLEL, input -> ToolResult.success("")));

    ToolBatchPlan plan =
        ToolBatchPlan.plan(
            List.of(
                new ToolCallRequest("1", "r1", "{}"),
                new ToolCallRequest("2", "r2", "{}"),
                new ToolCallRequest("3", "w1", "{}"),
                new ToolCallRequest("4", "r3", "{}")),
            catalog);

    assertThat(plan.steps()).hasSize(3);
    assertThat(plan.steps().get(0)).isInstanceOf(ToolBatchPlan.ParallelBatch.class);
    assertThat(plan.steps().get(1)).isInstanceOf(ToolBatchPlan.SerialStep.class);
    assertThat(plan.steps().get(2)).isInstanceOf(ToolBatchPlan.SerialStep.class);
  }

  private static Profile profile() {
    return new Profile(
        "ops-agent",
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of("read_1", "read_2", "read_3", "unknown_3", "write_4", "write_5"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static StubTool readOnlyTool(
      String name,
      CountDownLatch bothReadsStarted,
      CountDownLatch releaseReads,
      AtomicInteger inFlight,
      AtomicInteger maxInFlight,
      List<String> observedOrder) {
    return new StubTool(
        name,
        ToolExecutionAttributes.READ_ONLY_PARALLEL,
        input -> {
          int current = inFlight.incrementAndGet();
          maxInFlight.accumulateAndGet(current, Math::max);
          observedOrder.add(name);
          try {
            bothReadsStarted.countDown();
            releaseReads.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } finally {
            inFlight.decrementAndGet();
          }
          return ToolResult.success(name);
        });
  }

  private static StubTool serialTool(
      String name, ToolExecutionAttributes attributes, List<String> observedOrder) {
    return new StubTool(
        name,
        attributes,
        input -> {
          observedOrder.add(name);
          return ToolResult.success(name);
        });
  }

  private static StubTool blockingTool(
      String name, CountDownLatch started, CountDownLatch release) {
    return new StubTool(
        name,
        ToolExecutionAttributes.READ_ONLY_PARALLEL,
        input -> {
          started.countDown();
          try {
            release.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return ToolResult.success(name);
        });
  }

  /** 按调用记录执行方式的最小审计器。 */
  private static final class SnapshotAuditor implements ToolInvocationAuditor {

    private final List<ToolExecutionMode> executionModes = new CopyOnWriteArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      executionModes.add(ToolExecutionMode.REAL);
    }

    @Override
    public void record(
        String sessionId,
        String runId,
        String toolCallId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        ToolExecutionMode executionMode,
        long durationMs) {
      executionModes.add(executionMode);
    }
  }

  private static final class Catalog extends StubCatalogBase {}

  private abstract static class StubCatalogBase implements ToolCatalog {

    private final List<SableTool> tools = new ArrayList<>();

    void register(SableTool tool) {
      tools.add(tool);
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.copyOf(tools);
    }

    @Override
    public SableTool find(String name) {
      return tools.stream().filter(tool -> tool.getName().equals(name)).findFirst().orElse(null);
    }
  }

  @FunctionalInterface
  private interface Action {
    ToolResult apply(JsonNode input);
  }

  private static final class StubTool implements SableTool {

    private final String name;
    private final ToolExecutionAttributes attributes;
    private final Action action;

    private StubTool(String name, ToolExecutionAttributes attributes, Action action) {
      this.name = name;
      this.attributes = attributes;
      this.action = action;
    }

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
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      return action.apply(input);
    }
  }
}
