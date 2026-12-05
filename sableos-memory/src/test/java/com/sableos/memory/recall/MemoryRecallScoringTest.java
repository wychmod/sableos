package com.sableos.memory.recall;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryRecallQuery;
import com.sableos.core.profile.Profile;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.MemoryScope;
import com.sableos.memory.MemoryServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-027-03：相关有效事实召回、过期归档排除、过期核心保留原文并标失效、跨 Agent 隔离。
 *
 * <p>用内存替身实现 {@code loadEntries}，直接驱动 {@link MemoryServiceImpl#memorySection(Profile,
 * MemoryRecallQuery)} 的打分与过滤逻辑。
 */
class MemoryRecallScoringTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private static final Profile PROFILE_A =
      new Profile(
          "agent-a", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), null);

  @Test
  @DisplayName("有效相关归档事实被注入，过期归档不注入")
  void validArchiveInjected_expiredArchiveExcluded() {
    StubStore store = new StubStore();
    store.add(
        entry("a-1", "agent-a", MemoryFactScope.ARCHIVAL, "并发锁统一使用 ReentrantLock", null, null));
    store.add(
        entry("a-2", "agent-a", MemoryFactScope.ARCHIVAL, "并发锁旧约定已废止", null, NOW.minusSeconds(60)));

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section =
        service.memorySection(PROFILE_A, new MemoryRecallQuery("并发锁应该用什么", 8, 2000, NOW));

    assertThat(section).contains("ReentrantLock");
    assertThat(section).doesNotContain("已废止");
  }

  @Test
  @DisplayName("跨 Agent 私有事实不进入候选集")
  void crossAgent_factsExcluded() {
    StubStore store = new StubStore();
    store.add(entry("a-1", "agent-a", MemoryFactScope.ARCHIVAL, "agent-a 的归档约定", null, null));
    store.add(entry("b-1", "agent-b", MemoryFactScope.ARCHIVAL, "agent-b 的私密约定", null, null));

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section = service.memorySection(PROFILE_A, new MemoryRecallQuery("归档约定", 8, 2000, NOW));

    assertThat(section).contains("agent-a 的归档约定");
    assertThat(section).doesNotContain("agent-b 的私密约定");
  }

  @Test
  @DisplayName("过期核心事实保留原文并显式标注失效，且前置提示头")
  void expiredCore_keptWithMarker() {
    StubStore store = new StubStore();
    store.add(
        entry("a-core", "agent-a", MemoryFactScope.CORE, "旧核心事实原文", null, NOW.minusSeconds(3600)));
    store.add(entry("a-ok", "agent-a", MemoryFactScope.CORE, "仍然有效核心事实", null, null));

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section = service.memorySection(PROFILE_A, new MemoryRecallQuery("任意任务", 8, 2000, NOW));

    assertThat(section).contains("旧核心事实原文");
    assertThat(section).contains("已过期·待复核");
    assertThat(section).contains("仍然有效核心事实");
  }

  @Test
  @DisplayName("已作废核心事实不再注入")
  void invalidatedCore_excluded() {
    StubStore store = new StubStore();
    store.add(
        entry("a-core", "agent-a", MemoryFactScope.CORE, "已作废核心事实", NOW.minusSeconds(10), null));
    store.add(entry("a-active", "agent-a", MemoryFactScope.CORE, "有效核心事实", null, null));

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section = service.memorySection(PROFILE_A, new MemoryRecallQuery("任务", 8, 2000, NOW));

    assertThat(section).contains("有效核心事实");
    assertThat(section).doesNotContain("已作废核心事实");
  }

  @Test
  @DisplayName("归档按条数上限截断，且无关任务文本不会整段塞满")
  void archiveRespectsLimits() {
    StubStore store = new StubStore();
    for (int i = 0; i < 20; i++) {
      store.add(entry("a-" + i, "agent-a", MemoryFactScope.ARCHIVAL, "部署约定 " + i, null, null));
    }

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section = service.memorySection(PROFILE_A, new MemoryRecallQuery("部署约定", 3, 2000, NOW));

    long injected =
        java.util.Arrays.stream(section.split("\n")).filter(line -> line.startsWith("- ")).count();
    assertThat(injected).isLessThanOrEqualTo(3);
  }

  @Test
  @DisplayName("核心区永不截断：超过归档上限仍全量保留")
  void coreNeverTruncated() {
    StubStore store = new StubStore();
    for (int i = 0; i < 50; i++) {
      store.add(entry("core-" + i, "agent-a", MemoryFactScope.CORE, "核心事实 " + i, null, null));
    }

    MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
    String section = service.memorySection(PROFILE_A, new MemoryRecallQuery("核心", 2, 100, NOW));

    assertThat(section).contains("核心事实 0");
    assertThat(section).contains("核心事实 49");
  }

  private static MemoryEntryRecord entry(
      String id,
      String profile,
      MemoryFactScope scope,
      String content,
      Instant invalidatedAt,
      Instant expiresAt) {
    MemoryFactMetadata metadata =
        new MemoryFactMetadata(
            null,
            null,
            null,
            null,
            MemoryCategory.CONVENTION,
            expiresAt,
            "admin-1",
            NOW,
            invalidatedAt,
            invalidatedAt == null ? null : "admin-1");
    return new MemoryEntryRecord(
        id, profile, scope, content, NOW.minusSeconds(86400), metadata, null);
  }

  /** 只实现结构化读取的内存替身。 */
  private static final class StubStore implements LongTermMemoryStore {

    private final List<MemoryEntryRecord> entries = new ArrayList<>();

    void add(MemoryEntryRecord record) {
      entries.add(record);
    }

    @Override
    public void append(String content, MemoryScope scope, String profileName) {
      // 测试不需要
    }

    @Override
    public String load(String profileName) {
      return "";
    }

    @Override
    public List<String> recallByKeyword(String keyword, String profileName) {
      return List.of();
    }

    @Override
    public List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
      return entries.stream()
          .filter(record -> record.profileName().equals(profileName))
          .filter(record -> includeInvalidated || !record.isInvalidated())
          .toList();
    }
  }
}
