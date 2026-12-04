package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.session.InvalidSessionCursorException;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionPage;
import com.sableos.core.session.SessionQuery;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 026：会话搜索的 Keyset 分页、可见性过滤与游标失效语义（真 Flyway + 临时 SQLite）。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaSessionSearchTest {

  private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");
  private static final Principal USER_A =
      new Principal("user-a", PrincipalType.USER, Set.of(), Set.of());
  private static final Principal USER_B =
      new Principal("user-b", PrincipalType.USER, Set.of(), Set.of());
  private static final Principal ADMIN =
      new Principal("admin", PrincipalType.ADMIN, Set.of(), Set.of());
  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-session-search-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private SessionManager sessionManager;
  @Autowired private SessionRepository repository;

  @BeforeEach
  void cleanTable() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("120 条会话按 (lastActiveAt, id) 降序分页无重无漏，旧会话可被关键词命中")
  void paginatesWithoutGapsOrDuplicates() {
    for (int index = 0; index < 120; index++) {
      save(
          "session-" + String.format("%03d", index),
          index % 2 == 0 ? "agent-alpha" : "agent-beta",
          BASE.plusSeconds(index / 2),
          "unprotected",
          null,
          index % 5 == 0 ? "archived" : "active");
    }
    save("target-old-108", "agent-alpha", BASE.minusSeconds(1), "unprotected", null, "active");

    List<SessionListItem> collected = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      SessionPage page =
          sessionManager.search(new SessionQuery(null, null, null, null, null, cursor, 20), USER_A);
      collected.addAll(page.items());
      cursor = page.nextCursor();
      pages++;
      if (!page.hasMore()) {
        assertThat(page.nextCursor()).isNull();
      }
    } while (cursor != null);

    assertThat(pages).isEqualTo(7);
    assertThat(collected).hasSize(121);
    assertThat(new HashSet<>(collected.stream().map(SessionListItem::id).toList())).hasSize(121);
    assertThat(collected)
        .isSortedAccordingTo(
            (left, right) -> {
              int byTime = right.lastActiveAt().compareTo(left.lastActiveAt());
              return byTime != 0 ? byTime : right.id().compareTo(left.id());
            });
    assertThat(
            sessionManager
                .search(new SessionQuery("target-old", null, null, null, null, null, 20), USER_A)
                .items())
        .extracting(SessionListItem::id)
        .containsExactly("target-old-108");
  }

  @Test
  @DisplayName("受保护会话只对归属主体与管理员可见，匿名只看 unprotected")
  void visibilityFilterApplied() {
    save("shared-1", "agent-alpha", BASE, "unprotected", null, "active");
    save("secret-b", "agent-alpha", BASE.plusSeconds(1), "protected", "user-b", "active");

    assertThat(ids(sessionManager.search(query(null, null, 20), USER_A)))
        .containsExactly("shared-1");
    assertThat(ids(sessionManager.search(query(null, null, 20), USER_B)))
        .containsExactlyInAnyOrder("shared-1", "secret-b");
    assertThat(ids(sessionManager.search(query(null, null, 20), ADMIN))).hasSize(2);
    assertThat(ids(sessionManager.search(query(null, null, 20), Principal.ANONYMOUS)))
        .containsExactly("shared-1");
  }

  @Test
  @DisplayName("同一毫秒内的多行按 sessionId 稳定翻页，无重复无遗漏")
  void paginatesRowsSharingSameMillisecond() {
    Instant sharedMillisecond = BASE.plusMillis(123);
    save(
        "same-ms-c",
        "agent-alpha",
        sharedMillisecond.plusNanos(300_000),
        "unprotected",
        null,
        "active");
    save(
        "same-ms-b",
        "agent-alpha",
        sharedMillisecond.plusNanos(200_000),
        "unprotected",
        null,
        "active");
    save(
        "same-ms-a",
        "agent-alpha",
        sharedMillisecond.plusNanos(100_000),
        "unprotected",
        null,
        "active");
    save("older", "agent-alpha", sharedMillisecond.minusMillis(1), "unprotected", null, "active");

    List<String> collected = new ArrayList<>();
    String cursor = null;
    do {
      SessionPage page =
          sessionManager.search(new SessionQuery(null, null, null, null, null, cursor, 2), USER_A);
      collected.addAll(ids(page));
      cursor = page.nextCursor();
      if (!page.hasMore()) {
        assertThat(page.nextCursor()).isNull();
      }
    } while (cursor != null);

    assertThat(collected).containsExactly("same-ms-c", "same-ms-b", "same-ms-a", "older");
    assertThat(new HashSet<>(collected)).hasSize(collected.size());
  }

  @Test
  @DisplayName("换筛选、换主体、锚点漂移或锚点被删都使游标失效")
  void invalidCursorRejected() {
    for (int index = 0; index < 5; index++) {
      save(
          "cursor-" + index, "agent-alpha", BASE.plusSeconds(index), "unprotected", null, "active");
    }
    SessionQuery query = query("cursor", null, 2);
    SessionPage first = sessionManager.search(query, USER_A);
    String cursor = first.nextCursor();
    assertThat(cursor).isNotBlank();

    assertThatThrownBy(
            () -> sessionManager.search(query("different", null, 2).withCursor(cursor), USER_A))
        .isInstanceOf(InvalidSessionCursorException.class);
    assertThatThrownBy(() -> sessionManager.search(query.withCursor(cursor), USER_B))
        .isInstanceOf(InvalidSessionCursorException.class);

    SessionListItem anchor = first.items().get(first.items().size() - 1);
    SessionEntity anchorEntity = repository.findById(anchor.id()).orElseThrow();
    anchorEntity.setLastActiveAt(anchorEntity.getLastActiveAt().plusSeconds(3600));
    repository.save(anchorEntity);
    assertThatThrownBy(() -> sessionManager.search(query.withCursor(cursor), USER_A))
        .isInstanceOf(InvalidSessionCursorException.class);
    assertThatThrownBy(
            () ->
                sessionManager.search(query("cursor", null, 2).withCursor("not-a-cursor"), USER_A))
        .isInstanceOf(InvalidSessionCursorException.class);
  }

  @Test
  @DisplayName("零命中返回空页且不新建任何会话")
  void emptyResultDoesNotCreateSessions() {
    save("existing", "agent-alpha", BASE, "unprotected", null, "active");
    long before = repository.count();

    SessionPage page =
        sessionManager.search(new SessionQuery("不存在", null, null, null, null, null, 20), USER_A);

    assertThat(page.items()).isEmpty();
    assertThat(page.hasMore()).isFalse();
    assertThat(page.nextCursor()).isNull();
    assertThat(repository.count()).isEqualTo(before);
  }

  @Test
  @DisplayName("排在第 108 位的旧会话超出默认 100 条窗口，只能靠搜索分页命中")
  void targetBeyondDefaultWindowIsOnlyReachableBySearch() {
    for (int index = 0; index < 120; index++) {
      save(
          "session-" + String.format("%03d", index),
          "agent-alpha",
          BASE.plusSeconds(index),
          "unprotected",
          null,
          "active");
    }
    // 比 session-012 新、比 session-013 旧：降序整体排第 108 位（其前有 107 条更新的会话）。
    save(
        "target-old-108",
        "agent-alpha",
        BASE.plusSeconds(12).plusMillis(500),
        "unprotected",
        null,
        "active");

    List<Session> defaultWindow = sessionManager.listRecentVisible(100, null, USER_A);
    assertThat(defaultWindow).hasSize(100);
    assertThat(defaultWindow).extracting(Session::id).doesNotContain("target-old-108");

    List<String> paged = new ArrayList<>();
    String cursor = null;
    do {
      SessionPage page =
          sessionManager.search(new SessionQuery(null, null, null, null, null, cursor, 20), USER_A);
      paged.addAll(ids(page));
      cursor = page.nextCursor();
    } while (cursor != null);

    assertThat(paged).hasSize(121);
    assertThat(paged.indexOf("target-old-108")).isEqualTo(107);
    assertThat(
            ids(
                sessionManager.search(
                    new SessionQuery("target-old", null, null, null, null, null, 20), USER_A)))
        .containsExactly("target-old-108");
  }

  @Test
  @DisplayName("默认列表在存储侧截断与过滤：120 条样本只回 100 条，他人受保护会话不占名额")
  void defaultListVisibleIsCappedAndFilteredInSql() {
    for (int index = 0; index < 5; index++) {
      save(
          "secret-" + index,
          "agent-alpha",
          BASE.plusSeconds(1000 + index),
          "protected",
          "user-b",
          "active");
    }
    for (int index = 0; index < 120; index++) {
      save(
          "open-" + String.format("%03d", index),
          "agent-alpha",
          BASE.plusSeconds(index),
          "unprotected",
          null,
          "active");
    }

    List<Session> visibleToA = sessionManager.listRecentVisible(100, null, USER_A);
    assertThat(visibleToA).hasSize(100);
    assertThat(visibleToA)
        .extracting(Session::id)
        .doesNotContain("secret-0", "secret-1", "secret-2", "secret-3", "secret-4")
        .contains("open-119");

    List<Session> visibleToB = sessionManager.listRecentVisible(100, null, USER_B);
    assertThat(visibleToB).hasSize(100);
    assertThat(visibleToB).extracting(Session::id).contains("secret-4");
  }

  private List<String> ids(SessionPage page) {
    return page.items().stream().map(SessionListItem::id).toList();
  }

  private static SessionQuery query(String keyword, String status, int limit) {
    return new SessionQuery(keyword, null, status, null, null, null, limit);
  }

  private void save(
      String id,
      String profile,
      Instant lastActive,
      String visibility,
      String owner,
      String status) {
    SessionEntity entity = new SessionEntity();
    entity.setSessionId(id);
    entity.setProfileName(profile);
    entity.setChannel("cli");
    entity.setUserId("user-a");
    entity.setMessagesJson("[]");
    entity.setStatus(status);
    entity.setCreatedAt(lastActive);
    entity.setLastActiveAt(lastActive);
    entity.setVisibility(visibility);
    entity.setOwnerPrincipalId(owner);
    entity.insertAsNew();
    repository.saveAndFlush(entity);
  }
}
