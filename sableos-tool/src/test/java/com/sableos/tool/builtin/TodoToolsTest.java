package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import com.sableos.core.trace.TraceContext;
import com.sableos.tool.ToolRegistry;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code todo_write}：全量替换、状态约束、会话隔离与渲染。存储是测试自己的内存桶。 */
class TodoToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final Profile profile =
      new Profile(
          "ops", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), null);

  private CountingTodoStore store;
  private TodoTools tools;

  @BeforeEach
  void setUp() {
    store = new CountingTodoStore();
    tools = new TodoTools(store);
    ProfileContext.set(profile);
  }

  @AfterEach
  void tearDown() {
    ProfileContext.clear();
    TraceContext.clear();
  }

  @Test
  @DisplayName("全量替换：第二次调用后只剩新列表")
  void replaceAll_secondCallDropsPreviousItems() {
    write("sess-a", List.of(item("旧一", TodoItem.PENDING), item("旧二", TodoItem.COMPLETED)));

    String rendered = write("sess-a", List.of(item("新任务", TodoItem.IN_PROGRESS, "正在做新任务")));

    assertThat(rendered).contains("新任务").doesNotContain("旧一").doesNotContain("旧二");
    assertThat(store.get("sess-a")).extracting(TodoItem::content).containsExactly("新任务");
    assertThat(store.get("sess-a"))
        .extracting(TodoItem::status)
        .containsExactly(TodoItem.IN_PROGRESS);
  }

  @Test
  @DisplayName("两个 in_progress 拒绝并点名，原清单不变")
  void twoInProgress_rejectedByName_keepsPreviousList() {
    write("sess-a", List.of(item("保留", TodoItem.PENDING)));

    assertThatThrownBy(
            () ->
                write(
                    "sess-a",
                    List.of(item("写测试", TodoItem.IN_PROGRESS), item("改文档", TodoItem.IN_PROGRESS))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("in_progress")
        .hasMessageContaining("写测试")
        .hasMessageContaining("改文档");

    assertThat(store.get("sess-a")).extracting(TodoItem::content).containsExactly("保留");
  }

  @Test
  @DisplayName("零个 in_progress 允许")
  void zeroInProgress_allowed() {
    String rendered =
        write("sess-a", List.of(item("待办甲", TodoItem.PENDING), item("已完成乙", TodoItem.COMPLETED)));

    assertThat(rendered).doesNotContain("[~]");
    assertThat(store.get("sess-a")).hasSize(2);
  }

  @Test
  @DisplayName("空列表清空")
  void emptyList_clearsBucket() {
    write("sess-a", List.of(item("待清", TodoItem.PENDING)));

    String rendered = write("sess-a", List.of());

    assertThat(rendered).isEqualTo("已完成 0/0");
    assertThat(store.get("sess-a")).isEmpty();
  }

  @Test
  @DisplayName("非法 status 拒绝并点名，原清单不变")
  void illegalStatus_rejectedByName_keepsPreviousList() {
    write("sess-a", List.of(item("保留", TodoItem.COMPLETED)));

    assertThatThrownBy(() -> write("sess-a", List.of(item("坏任务", "done"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("done")
        .hasMessageContaining("pending");

    assertThat(store.get("sess-a")).extracting(TodoItem::content).containsExactly("保留");
    assertThat(store.get("sess-a"))
        .extracting(TodoItem::status)
        .containsExactly(TodoItem.COMPLETED);
  }

  @Test
  @DisplayName("会话隔离：A 的清单不影响 B")
  void sessionsAreIsolated() {
    String renderedA =
        write(
            "sess-a", List.of(item("A 的任务", TodoItem.PENDING), item("A 已完成", TodoItem.COMPLETED)));
    String renderedB = write("sess-b", List.of(item("B 的任务", TodoItem.IN_PROGRESS, "正在做 B")));

    assertThat(renderedA).contains("A 的任务").doesNotContain("B 的任务");
    assertThat(renderedB).contains("B 的任务").doesNotContain("A 的任务");
    assertThat(store.get("sess-a")).extracting(TodoItem::content).containsExactly("A 的任务", "A 已完成");
    assertThat(store.get("sess-b")).extracting(TodoItem::content).containsExactly("B 的任务");
  }

  @Test
  @DisplayName("渲染含三种状态符号与完成计数")
  void render_containsThreeMarksAndCompletionCount() {
    String rendered =
        write(
            "sess-a",
            List.of(
                item("读规格", TodoItem.PENDING),
                item("写实现", TodoItem.IN_PROGRESS, "正在写实现"),
                item("开分支", TodoItem.COMPLETED),
                item("等 CI", TodoItem.PENDING),
                item("收尾", TodoItem.COMPLETED)));

    assertThat(rendered)
        .isEqualTo(
            """
            [ ] 待办 读规格
            [~] 进行中 写实现（正在写实现）
            [x] 已完成 开分支
            [ ] 待办 等 CI
            [x] 已完成 收尾
            已完成 2/5""");
    assertThat(rendered).contains("[ ]").contains("[~]").contains("[x]").contains("已完成 2/5");
  }

  @Test
  @DisplayName("拿不到会话或 Profile 时拒绝，且不写任何桶")
  void missingContext_failsByName_writesNothing() {
    ProfileContext.clear();
    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness("sess-a", "ops", TraceContext.CHANNEL_CLI)) {
      assertThatThrownBy(() -> tools.todoWrite(List.of(item("不该写入", TodoItem.PENDING))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Profile");
    }
    assertThat(store.replaces()).isZero();
    assertThat(store.get("sess-a")).isEmpty();

    ProfileContext.set(profile);
    assertThatThrownBy(() -> tools.todoWrite(List.of(item("也不该写入", TodoItem.PENDING))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("会话");
    assertThat(store.replaces()).isZero();
    assertThat(store.get("sess-a")).isEmpty();

    ProfileContext.clear();
    assertThatThrownBy(() -> tools.todoWrite(List.of(item("更不该写入", TodoItem.PENDING))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("会话")
        .hasMessageContaining("Profile");
    assertThat(store.replaces()).isZero();
  }

  @Test
  @DisplayName("经注解管道注册后可按 JSON 调用，activeForm 可省略")
  void registersAndRoundTripsThroughToolCallback() throws Exception {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(tools);
    SableTool tool = registry.find("todo_write");

    assertThat(tool.getDescription()).isEqualTo("创建或更新当前会话的任务清单（每次传全量列表）");
    JsonNode schema = MAPPER.readTree(tool.getInputSchema());
    assertThat(schema.get("properties").has("todos")).isTrue();
    assertThat(schema.get("required").toString()).contains("todos");

    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness("sess-a", profile.name(), TraceContext.CHANNEL_CLI)) {
      ToolResult result =
          tool.execute(
              MAPPER.readTree(
                  "{\"todos\":["
                      + "{\"content\":\"读规格\",\"status\":\"pending\"},"
                      + "{\"content\":\"写实现\",\"status\":\"in_progress\",\"activeForm\":\"正在写实现\"},"
                      + "{\"content\":\"开分支\",\"status\":\"completed\"}"
                      + "]}"));
      assertThat(result.success()).isTrue();
      assertThat(result.content()).contains("[ ]").contains("[~]").contains("[x]");
      assertThat(result.content()).contains("已完成 1/3").contains("正在写实现");
    }
    assertThat(store.get("sess-a"))
        .extracting(TodoItem::content)
        .containsExactly("读规格", "写实现", "开分支");
  }

  @Test
  @DisplayName("内存存储有上限：写入超过上限后淘汰最早写入的会话")
  void inMemoryStore_evictsOldestBeyondCap() {
    InMemoryTodoStore bounded = new InMemoryTodoStore();
    for (int i = 0; i <= InMemoryTodoStore.MAX_BUCKETS; i++) {
      bounded.replace("s-" + i, List.of(item("任务" + i, TodoItem.PENDING)));
    }

    assertThat(bounded.get("s-0")).isEmpty();
    assertThat(bounded.get("s-" + InMemoryTodoStore.MAX_BUCKETS)).hasSize(1);
  }

  @Test
  @DisplayName("036 US2：写入后读回，content / status / activeForm 与顺序一致")
  void readTodos_returnsWrittenItemsInOrder() throws Exception {
    write(
        "sess-a",
        List.of(
            item("读规格", TodoItem.COMPLETED, null),
            item("写实现", TodoItem.IN_PROGRESS, "正在写实现"),
            item("补测试", TodoItem.PENDING, null)));

    JsonNode snapshot = MAPPER.readTree(read("sess-a"));

    assertThat(snapshot.path("sessionId").asText()).isEqualTo("sess-a");
    assertThat(snapshot.path("total").asInt()).isEqualTo(3);
    assertThat(snapshot.path("completed").asInt()).isEqualTo(1);
    JsonNode items = snapshot.path("items");
    assertThat(items.isArray()).isTrue();
    assertThat(items).hasSize(3);
    assertThat(items.get(0).path("content").asText()).isEqualTo("读规格");
    assertThat(items.get(0).path("status").asText()).isEqualTo(TodoItem.COMPLETED);
    assertThat(items.get(1).path("status").asText()).isEqualTo(TodoItem.IN_PROGRESS);
    assertThat(items.get(1).path("activeForm").asText()).isEqualTo("正在写实现");
    assertThat(items.get(2).path("content").asText()).isEqualTo("补测试");
    assertThat(snapshot.has("note")).isFalse();
  }

  @Test
  @DisplayName("036 FR-007：空清单返回明确空结果，不是错误")
  void readTodos_emptyListIsNotAnError() throws Exception {
    JsonNode snapshot = MAPPER.readTree(read("sess-never-written"));

    assertThat(snapshot.path("total").asInt()).isZero();
    assertThat(snapshot.path("completed").asInt()).isZero();
    assertThat(snapshot.path("items").isArray()).isTrue();
    assertThat(snapshot.path("items")).isEmpty();
    assertThat(snapshot.path("note").asText()).isEqualTo(TodoTools.EMPTY_NOTE);

    write("sess-a", List.of(item("清空前的项", TodoItem.PENDING)));
    write("sess-a", List.of());
    assertThat(MAPPER.readTree(read("sess-a")).path("note").asText())
        .isEqualTo(TodoTools.EMPTY_NOTE);
  }

  @Test
  @DisplayName("036 FR-008：会话 A 读不到会话 B 的清单")
  void readTodos_isSessionScoped() {
    write("sess-a", List.of(item("A 的任务", TodoItem.PENDING)));
    write("sess-b", List.of(item("B 的任务", TodoItem.COMPLETED)));

    String snapshotA = read("sess-a");
    String snapshotB = read("sess-b");

    assertThat(snapshotA).contains("A 的任务").doesNotContain("B 的任务");
    assertThat(snapshotB).contains("B 的任务").doesNotContain("A 的任务");
  }

  @Test
  @DisplayName("036 FR-009：只读——调用前后存储内容与写入次数都不变")
  void readTodos_doesNotMutateStore() throws Exception {
    write("sess-a", List.of(item("既有任务", TodoItem.IN_PROGRESS, "正在做既有任务")));
    int replacesBefore = store.replaces();
    List<TodoItem> before = store.get("sess-a");

    read("sess-a");
    read("sess-a");

    assertThat(store.replaces()).isEqualTo(replacesBefore);
    assertThat(store.get("sess-a")).isEqualTo(before);
  }

  @Test
  @DisplayName("036：经注解管道注册后 read_todos 无入参、声明只读，且会话不可由参数指定")
  void readTodos_registeredAsParameterlessReadOnlyTool() throws Exception {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(tools);
    SableTool tool = registry.find("read_todos");

    assertThat(tool).isNotNull();
    assertThat(tool.getDescription()).isNotBlank();
    assertThat(tool.executionAttributes().readOnly()).isTrue();
    assertThat(tool.executionAttributes().sideEffectClass())
        .isEqualTo(com.sableos.core.tool.SideEffectClass.READ_ONLY);

    JsonNode schema = MAPPER.readTree(tool.getInputSchema());
    JsonNode properties = schema.path("properties");
    assertThat(properties.isObject()).isTrue();
    assertThat(properties.size()).isZero();
    assertThat(schema.path("required").isEmpty() || schema.path("required").size() == 0).isTrue();

    write("sess-a", List.of(item("管线任务", TodoItem.PENDING)));
    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness("sess-a", profile.name(), TraceContext.CHANNEL_CLI)) {
      ToolResult result = tool.execute(MAPPER.readTree("{}"));
      assertThat(result.success()).isTrue();
      assertThat(result.content()).contains("管线任务");
    }
  }

  @Test
  @DisplayName("036：读清单同样要求当前会话与 Profile，缺失时点名且不调用存储")
  void readTodos_missingContext_failsByName() {
    ProfileContext.clear();
    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness("sess-a", "ops", TraceContext.CHANNEL_CLI)) {
      assertThatThrownBy(tools::readTodos)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Profile");
    }

    ProfileContext.set(profile);
    assertThatThrownBy(tools::readTodos)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("会话");
    assertThat(store.replaces()).isZero();
  }

  private String read(String sessionId) {
    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness(sessionId, profile.name(), TraceContext.CHANNEL_CLI)) {
      return tools.readTodos();
    }
  }

  private String write(String sessionId, List<TodoItem> todos) {
    try (TraceContext.Scope ignored =
        TraceContext.attachBusiness(sessionId, profile.name(), TraceContext.CHANNEL_CLI)) {
      return tools.todoWrite(todos);
    }
  }

  private static TodoItem item(String content, String status) {
    return new TodoItem(content, status, null);
  }

  private static TodoItem item(String content, String status, String activeForm) {
    return new TodoItem(content, status, activeForm);
  }

  /** 记录 replace 次数，用来证明失败路径没有落桶。 */
  private static final class CountingTodoStore implements TodoStore {

    private final InMemoryTodoStore delegate = new InMemoryTodoStore();
    private final AtomicInteger replaces = new AtomicInteger();

    @Override
    public void replace(String sessionId, List<TodoItem> todos) {
      replaces.incrementAndGet();
      delegate.replace(sessionId, todos);
    }

    @Override
    public List<TodoItem> get(String sessionId) {
      return delegate.get(sessionId);
    }

    int replaces() {
      return replaces.get();
    }
  }
}
