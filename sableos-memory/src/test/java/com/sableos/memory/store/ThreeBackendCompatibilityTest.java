package com.sableos.memory.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.core.profile.Profile;
import com.sableos.memory.MemoryScope;
import com.sableos.memory.MemoryServiceImpl;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** TC-027-04 / TC-027-05：三档后端旧格式记录兼容、save_memory / recall_memory 回归、来源与时间可查、授权作废、重启保留。 */
class ThreeBackendCompatibilityTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PROFILE = "agent-a";
  private static final Profile PROFILE_OBJ =
      new Profile(
          PROFILE, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), null);

  @Nested
  @DisplayName("Markdown")
  class Markdown {

    @TempDir Path tempDir;

    @Test
    @DisplayName("旧格式无注释行按无过期未作废解析，save_memory / recall_memory 回归")
    void legacyFormatCompatible() throws Exception {
      Path dir = tempDir.resolve("memory").resolve(PROFILE);
      Files.createDirectories(dir);
      Files.writeString(
          dir.resolve("MEMORY.md"),
          "## 核心记忆\n- [2026-10-10] 用户偏好 Java 21\n## 归档记忆\n- [2026-10-12] 发布窗口每周二\n",
          StandardCharsets.UTF_8);
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);

      MemoryServiceImpl service = new MemoryServiceImpl(store, CLOCK);
      service.remember("新的归档事实", MemoryScope.ARCHIVAL, PROFILE_OBJ);
      List<String> hits = service.recall("新的归档", PROFILE_OBJ);

      assertThat(hits).isNotEmpty();
      assertThat(store.load(PROFILE)).contains("用户偏好 Java 21").contains("发布窗口每周二");
    }

    @Test
    @DisplayName("带元信息写入后可读出来源、分类、关联键与时间")
    void metadataRoundTrip() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String entryId =
          store.appendWithMetadata(
              "统一使用 ReentrantLock",
              MemoryScope.CORE,
              PROFILE,
              new MemoryFactMetadata(
                  "mc_1",
                  "cid-1",
                  "run-1",
                  "web:u1:agent-a",
                  MemoryCategory.CONVENTION,
                  NOW.plusSeconds(86400),
                  "admin-1",
                  NOW,
                  null,
                  null));

      MemoryEntryRecord record =
          store.loadEntries(PROFILE, false).stream()
              .filter(r -> entryId.equals(r.entryId()))
              .findFirst()
              .orElseThrow();
      assertThat(record.scope()).isEqualTo(MemoryFactScope.CORE);
      assertThat(record.metadata().sourceRunId()).isEqualTo("run-1");
      assertThat(record.metadata().correlationId()).isEqualTo("cid-1");
      assertThat(record.metadata().category()).isEqualTo(MemoryCategory.CONVENTION);
      // 渲染进提示词时剥离内部注释
      assertThat(store.load(PROFILE)).doesNotContain("sableos:mem");
    }

    @Test
    @DisplayName("探针按关系键命中；授权作废后不再注入")
    void probeAndInvalidate() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String entryId =
          store.appendWithMetadata(
              "待作废事实",
              MemoryScope.ARCHIVAL,
              PROFILE,
              new MemoryFactMetadata(
                  "mc_2",
                  "cid-2",
                  null,
                  null,
                  MemoryCategory.FACT,
                  null,
                  "admin-1",
                  NOW,
                  null,
                  null));

      MemoryReconciliationProbe.ProbeResult probe =
          store.probeByCorrelationId(PROFILE, MemoryScope.ARCHIVAL, "cid-2");
      assertThat(probe.outcome()).isEqualTo(MemoryReconciliationProbe.ProbeOutcome.FOUND);
      assertThat(probe.entryId()).isEqualTo(entryId);

      assertThat(store.invalidateEntry(PROFILE, entryId, "admin-2", NOW)).isTrue();
      assertThat(store.load(PROFILE)).doesNotContain("待作废事实");
      assertThat(store.loadEntries(PROFILE, true)).anyMatch(r -> r.isInvalidated());

      // 跨 Agent 作废被拒
      assertThat(store.invalidateEntry("other", entryId, "admin-2", NOW)).isFalse();
    }

    @Test
    @DisplayName("正文含注释分隔符不会破坏元信息结构，也不会吞掉正文")
    void contentWithCommentDelimiters() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      String tricky = "注意 <!-- 注释 --> 与 --> 都要保留";
      store.appendWithMetadata(
          tricky,
          MemoryScope.CORE,
          PROFILE,
          new MemoryFactMetadata(
              "mc_x", "cid-x", null, null, MemoryCategory.FACT, null, "admin-1", NOW, null, null));

      String loaded = store.load(PROFILE);
      // 正文保留（注释边界被转义为实体），且内部元信息注释不泄露进提示词。
      assertThat(loaded).contains("注意").contains("都要保留");
      assertThat(loaded).doesNotContain("sableos:mem");
      // 再读一次确保解析不会把正文截断成空
      assertThat(store.loadEntries(PROFILE, false)).anyMatch(r -> r.content().contains("都要保留"));
    }

    @Test
    @DisplayName("非法元信息 JSON 时保留整行正文，不静默截断")
    void malformedMetaKeepsFullLine() throws Exception {
      Path dir = tempDir.resolve("memory").resolve(PROFILE);
      Files.createDirectories(dir);
      Files.writeString(
          dir.resolve("MEMORY.md"),
          "## 核心记忆\n- [2026-10-10] 重要事实 <!-- sableos:mem {not-json} -->\n## 归档记忆\n",
          StandardCharsets.UTF_8);
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);

      assertThat(store.load(PROFILE)).contains("重要事实");
    }

    @Test
    @DisplayName("过期核心事实保留原文并标注；过期归档不注入")
    void expiredFacts() {
      MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
      store.appendWithMetadata(
          "旧核心事实",
          MemoryScope.CORE,
          PROFILE,
          new MemoryFactMetadata(
              null, null, null, null, null, NOW.minusSeconds(60), null, null, null, null));
      store.appendWithMetadata(
          "旧归档事实",
          MemoryScope.ARCHIVAL,
          PROFILE,
          new MemoryFactMetadata(
              null, null, null, null, null, NOW.minusSeconds(60), null, null, null, null));

      String loaded = store.load(PROFILE);

      assertThat(loaded).contains("旧核心事实").contains("已过期·待复核");
      assertThat(loaded).doesNotContain("旧归档事实");
    }
  }

  @Nested
  @DisplayName("Mem0")
  class Mem0 {

    private MockRestServiceServer server;
    private Mem0MemoryStore store;

    private void bind(boolean probeEnabled) {
      RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8888");
      server = MockRestServiceServer.bindTo(builder).build();
      store =
          new Mem0MemoryStore(
              builder.build(), "sableos", com.sableos.memory.Mem0Mode.OSS, CLOCK, probeEnabled);
    }

    @Test
    @DisplayName("旧记录无元信息字段仍按 scope 正常读取")
    void legacyRecordsCompatible() {
      bind(true);
      server
          .expect(
              requestTo(org.hamcrest.Matchers.containsString("/memories?user_id=sableos:agent-a")))
          .andRespond(
              withSuccess(
                  "[{\"id\":\"m1\",\"memory\":\"旧归档\",\"metadata\":{\"scope\":\"ARCHIVAL\"}}]",
                  org.springframework.http.MediaType.APPLICATION_JSON));

      assertThat(store.load(PROFILE)).contains("旧归档");
    }

    @Test
    @DisplayName("带元信息写入携带 correlation_id，探针命中返回 FOUND")
    void metadataWrittenAndProbeFound() {
      bind(true);
      server
          .expect(requestTo("http://localhost:8888/memories"))
          .andExpect(method(org.springframework.http.HttpMethod.POST))
          .andExpect(
              content()
                  .string(org.hamcrest.Matchers.containsString("\"correlation_id\":\"cid-9\"")))
          .andRespond(withSuccess("[]", org.springframework.http.MediaType.APPLICATION_JSON));
      server
          .expect(
              requestTo(org.hamcrest.Matchers.containsString("/memories?user_id=sableos:agent-a")))
          .andRespond(
              withSuccess(
                  "[{\"id\":\"m9\",\"memory\":\"事实\",\"metadata\":{\"scope\":\"CORE\",\"correlation_id\":\"cid-9\"}}]",
                  org.springframework.http.MediaType.APPLICATION_JSON));

      store.appendWithMetadata(
          "事实",
          MemoryScope.CORE,
          PROFILE,
          new MemoryFactMetadata(
              "mc_9",
              "cid-9",
              "run-9",
              null,
              MemoryCategory.FACT,
              null,
              "admin-1",
              NOW,
              null,
              null));
      MemoryReconciliationProbe.ProbeResult probe =
          store.probeByCorrelationId(PROFILE, MemoryScope.CORE, "cid-9");

      assertThat(probe.outcome()).isEqualTo(MemoryReconciliationProbe.ProbeOutcome.FOUND);
      assertThat(probe.entryId()).isEqualTo("m9");
      server.verify();
    }

    @Test
    @DisplayName("探针被禁用时恒返回 INDETERMINATE，绝不误判不存在")
    void probeDisabledIndeterminate() {
      bind(false);
      MemoryReconciliationProbe.ProbeResult probe =
          store.probeByCorrelationId(PROFILE, MemoryScope.CORE, "cid-x");
      assertThat(probe.outcome()).isEqualTo(MemoryReconciliationProbe.ProbeOutcome.INDETERMINATE);
    }
  }
}
