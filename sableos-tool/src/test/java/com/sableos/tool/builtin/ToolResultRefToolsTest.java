package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.trace.TraceContext;
import com.sableos.tool.ToolFailureException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 019 T013：TC-019-03 同会话分页读取、跨会话拒绝、不可用状态显式提示、maxChars 硬上限。 */
class ToolResultRefToolsTest {

  private static final String SESSION = "web:alice:daily";

  @AfterEach
  void clearTrace() {
    TraceContext.clear();
  }

  private static ToolResultRef ref(String sessionId, String refId, int totalChars) {
    return new ToolResultRef(
        refId,
        sessionId,
        null,
        null,
        null,
        2,
        "web_fetch",
        totalChars,
        10,
        "[tref_compact]",
        "sha",
        "INLINE_CACHE",
        null,
        ToolResultRefStatus.AVAILABLE,
        Instant.now(),
        null);
  }

  @Test
  @DisplayName("同会话按当前会话读取原文，返回页眉含 offset/returned/total/hasMore")
  void readsWithinCurrentSession() {
    InMemoryStore store = new InMemoryStore();
    String original = "ABCDEFGHIJ".repeat(100);
    store.put(SESSION, "tref_1", original);
    ToolResultRefTools tools = new ToolResultRefTools(store);

    try (TraceContext.Scope ignored = TraceContext.openRoot(TraceContext.CHANNEL_WEB)) {
      try (TraceContext.Scope business = TraceContext.attachBusiness(SESSION, "daily", "web")) {
        String result = tools.readToolResult("tref_1", 0, 50);
        assertThat(result)
            .contains("[refId=tref_1 offset=0 returned=50/1000 hasMore=true status=AVAILABLE]");
        assertThat(result).contains(original.substring(0, 50));

        String second = tools.readToolResult("tref_1", 950, 100);
        assertThat(second).contains("offset=950", "returned=50", "hasMore=false");
      }
    }
  }

  @Test
  @DisplayName("跨会话引用被拒绝，不泄露存在性")
  void rejectsCrossSessionReference() {
    InMemoryStore store = new InMemoryStore();
    store.put("web:bob:daily", "tref_other", "BOB_SECRET");
    ToolResultRefTools tools = new ToolResultRefTools(store);

    try (TraceContext.Scope ignored = TraceContext.openRoot(TraceContext.CHANNEL_WEB);
        TraceContext.Scope business = TraceContext.attachBusiness(SESSION, "daily", "web")) {
      assertThatThrownBy(() -> tools.readToolResult("tref_other", 0, 100))
          .isInstanceOf(ToolFailureException.class)
          .hasMessageContaining("当前会话无权访问或不存在工具结果引用");
    }
  }

  @Test
  @DisplayName("缺少当前会话上下文时直接失败，不读任何引用")
  void missingSessionContextFails() {
    InMemoryStore store = new InMemoryStore();
    store.put(SESSION, "tref_1", "x");
    ToolResultRefTools tools = new ToolResultRefTools(store);

    assertThatThrownBy(() -> tools.readToolResult("tref_1", 0, 100))
        .isInstanceOf(ToolFailureException.class)
        .hasMessageContaining("当前上下文缺少会话标识");
    assertThat(store.readCount).isZero();
  }

  @Test
  @DisplayName("不可用状态返回清晰标识，不凭空编造内容")
  void unavailableStatusIsExplicit() {
    InMemoryStore store = new InMemoryStore();
    store.putUnavailable(SESSION, "tref_gone", ToolResultRefStatus.EXPIRED, "缓存已过期且原文已清理");
    ToolResultRefTools tools = new ToolResultRefTools(store);

    try (TraceContext.Scope ignored = TraceContext.openRoot(TraceContext.CHANNEL_WEB);
        TraceContext.Scope business = TraceContext.attachBusiness(SESSION, "daily", "web")) {
      String result = tools.readToolResult("tref_gone", 0, 100);
      assertThat(result).contains("状态=EXPIRED", "缓存已过期且原文已清理");
    }
  }

  @Test
  @DisplayName("maxChars 超过硬上限时钳到16000，负偏移按0处理")
  void clampsMaxCharsAndOffset() {
    InMemoryStore store = new InMemoryStore();
    store.put(SESSION, "tref_1", "x".repeat(30_000));
    ToolResultRefTools tools = new ToolResultRefTools(store);

    try (TraceContext.Scope ignored = TraceContext.openRoot(TraceContext.CHANNEL_WEB);
        TraceContext.Scope business = TraceContext.attachBusiness(SESSION, "daily", "web")) {
      tools.readToolResult("tref_1", -5, 99_999);
      assertThat(store.lastMaxChars).isEqualTo(ToolResultRefTools.MAX_CHARS_LIMIT);
      assertThat(store.lastOffset).isZero();
    }
  }

  private static final class InMemoryStore implements ToolResultRefStore {
    private final Map<String, String> content = new HashMap<>();
    private final Map<String, ToolResultRefStatus> status = new HashMap<>();
    private final Map<String, String> reason = new HashMap<>();
    private int readCount;
    private int lastOffset;
    private int lastMaxChars;

    void put(String sessionId, String refId, String original) {
      content.put(sessionId + "|" + refId, original);
      status.put(sessionId + "|" + refId, ToolResultRefStatus.AVAILABLE);
    }

    void putUnavailable(String sessionId, String refId, ToolResultRefStatus value, String why) {
      status.put(sessionId + "|" + refId, value);
      reason.put(sessionId + "|" + refId, why);
    }

    @Override
    public ToolResultRef getOrCreate(CreateToolResultRefCommand command) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<ToolResultRef> listBySession(String sessionId) {
      return List.of();
    }

    @Override
    public Optional<ToolResultRef> find(String sessionId, String refId) {
      String key = sessionId + "|" + refId;
      return status.containsKey(key)
          ? Optional.of(ref(sessionId, refId, content.getOrDefault(key, "").length()))
          : Optional.empty();
    }

    @Override
    public Optional<ToolResultRefContent> readContent(
        String sessionId, String refId, int offsetChars, int maxChars) {
      readCount++;
      lastOffset = offsetChars;
      lastMaxChars = maxChars;
      String key = sessionId + "|" + refId;
      if (!status.containsKey(key)) {
        return Optional.empty();
      }
      ToolResultRef metadata = ref(sessionId, refId, content.getOrDefault(key, "").length());
      ToolResultRefStatus effective = status.get(key);
      if (effective == ToolResultRefStatus.EXPIRED
          || effective == ToolResultRefStatus.UNAVAILABLE) {
        return Optional.of(
            new ToolResultRefContent(
                metadata, effective, null, 0, 0, metadata.originalChars(), false, reason.get(key)));
      }
      String original = content.getOrDefault(key, "");
      int offset = Math.max(0, offsetChars);
      int end = Math.min(original.length(), offset + maxChars);
      return Optional.of(
          new ToolResultRefContent(
              metadata,
              effective,
              original.substring(offset, end),
              offset,
              end - offset,
              original.length(),
              end < original.length(),
              null));
    }

    @Override
    public int markCacheExpiredByArtifactId(String artifactId) {
      return 0;
    }
  }
}
