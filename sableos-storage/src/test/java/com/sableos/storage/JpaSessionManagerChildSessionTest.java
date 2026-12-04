package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 023：工单专属子会话——标识经唯一拼接点生成、继承父属主与可见性、绝不改既有会话行。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaSessionManagerChildSessionTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JpaSessionManager manager;

  @Test
  @DisplayName("子会话标识经 SessionManager.childSessionId 单点生成，空历史、继承属主与可见性")
  void createsChildSessionWithInheritedOwnership() {
    Session parent = manager.getOrCreate("web", "u1", "agent");
    Session child =
        manager.createChildSession(
            parent.channel(),
            parent.userId(),
            "agent",
            "wo_abc",
            "principal-1",
            SessionVisibility.PROTECTED);

    assertThat(child.id()).isEqualTo(SessionManager.childSessionId("web", "u1", "agent", "wo_abc"));
    assertThat(child.id()).endsWith(":wo-wo_abc");
    assertThat(child.messages()).isEmpty();
    assertThat(child.ownerPrincipalId()).isEqualTo("principal-1");
    assertThat(child.visibility()).isEqualTo(SessionVisibility.PROTECTED);

    // 父会话行不受影响。
    assertThat(manager.get(parent.id()).orElseThrow().ownerPrincipalId()).isNull();
  }

  @Test
  @DisplayName("同工单重复创建收敛到同一子会话（幂等）")
  void repeatedCreateReturnsSameChildSession() {
    Session first =
        manager.createChildSession(
            "web", "u2", "agent", "wo_same", "p", SessionVisibility.PROTECTED);
    Session second =
        manager.createChildSession(
            "web", "u2", "agent", "wo_same", "p", SessionVisibility.PROTECTED);
    assertThat(second.id()).isEqualTo(first.id());
  }

  @Test
  @DisplayName("受保护会话必须带属主")
  void protectedChildRequiresOwner() {
    assertThatThrownBy(
            () ->
                manager.createChildSession(
                    "web", "u3", "agent", "wo_no_owner", null, SessionVisibility.PROTECTED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-child-session-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
