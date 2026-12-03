package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code sableos session list} 的上限与分行验收：同一 Agent 的两条会话各占一行，最多打印最近 100 条。
 *
 * <p>直接跑 {@link SessionListCommand.ListCommand} 的 JDBC 查询，库是临时 SQLite，不经 Spring。
 */
class SessionListCommandTest {

  @Test
  @DisplayName("会话列表_同一Agent分行且最多100条")
  void list_showsTwoRowsOfSameAgent_andCapsAt100() throws Exception {
    Path root = Files.createTempDirectory("sableos-session-list-");
    root.toFile().deleteOnExit();
    String previous = System.getProperty(Workspace.ROOT_PROPERTY);
    PrintStream originalOut = System.out;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    try {
      System.setProperty(Workspace.ROOT_PROPERTY, root.toAbsolutePath().toString());
      seed(Workspace.dbFile());
      System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
      new SessionListCommand.ListCommand().run();
    } finally {
      System.setOut(originalOut);
      if (previous == null) {
        System.clearProperty(Workspace.ROOT_PROPERTY);
      } else {
        System.setProperty(Workspace.ROOT_PROPERTY, previous);
      }
    }

    String printed = buffer.toString(StandardCharsets.UTF_8);
    long dataRows = printed.lines().filter(line -> line.startsWith("row-")).count();
    assertThat(dataRows).isEqualTo(100);
    assertThat(printed).contains("row-100");
    assertThat(printed).contains("row-099");
    assertThat(printed).contains("same-agent");
    assertThat(printed).contains("active");
    assertThat(printed).doesNotContain("row-000");
    assertThat(printed.lines().filter(line -> line.contains("row-100")).findFirst())
        .hasValueSatisfying(
            line ->
                assertThat(line)
                    .contains("same-agent")
                    .contains("active")
                    .contains("1700000000100"));
    assertThat(printed.lines().filter(line -> line.contains("row-099")).findFirst())
        .hasValueSatisfying(
            line ->
                assertThat(line)
                    .contains("same-agent")
                    .contains("active")
                    .contains("1700000000099"));
  }

  @Test
  @DisplayName("会话列表筛选_按Agent只返回匹配行")
  void listFiltered_byAgent() throws Exception {
    Path root = Files.createTempDirectory("sableos-session-filter-");
    root.toFile().deleteOnExit();
    seed(root.resolve("sableos.db"));

    String printed =
        captureWithRoot(
            root,
            command -> {
              command.agent = "same-agent";
              command.limit = 20;
            });

    assertThat(printed.lines().filter(line -> line.startsWith("row-")).count()).isEqualTo(2);
    assertThat(printed).contains("same-agent").doesNotContain("other-agent");
  }

  @Test
  @DisplayName("会话列表筛选_游标可翻到下一页且无重复")
  void listFiltered_cursorPagesWithoutOverlap() throws Exception {
    Path root = Files.createTempDirectory("sableos-session-cursor-");
    root.toFile().deleteOnExit();
    seed(root.resolve("sableos.db"));

    String first =
        captureWithRoot(
            root,
            command -> {
              command.agent = "same-agent";
              command.limit = 1;
            });
    String token =
        first
            .lines()
            .filter(line -> line.startsWith("下一页游标: "))
            .findFirst()
            .orElseThrow()
            .substring("下一页游标: ".length());
    String second =
        captureWithRoot(
            root,
            command -> {
              command.agent = "same-agent";
              command.limit = 1;
              command.cursor = token;
            });

    assertThat(first).contains("row-100").doesNotContain("row-099");
    assertThat(second).contains("row-099").doesNotContain("row-100");
  }

  private static String captureWithRoot(
      Path root, java.util.function.Consumer<SessionListCommand.ListCommand> configure) {
    String previous = System.getProperty(Workspace.ROOT_PROPERTY);
    PrintStream originalOut = System.out;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    try {
      System.setProperty(Workspace.ROOT_PROPERTY, root.toAbsolutePath().toString());
      SessionListCommand.ListCommand command = new SessionListCommand.ListCommand();
      configure.accept(command);
      System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
      command.run();
    } finally {
      System.setOut(originalOut);
      if (previous == null) {
        System.clearProperty(Workspace.ROOT_PROPERTY);
      } else {
        System.setProperty(Workspace.ROOT_PROPERTY, previous);
      }
    }
    return buffer.toString(StandardCharsets.UTF_8);
  }

  private static void seed(Path dbFile) throws Exception {
    Files.createDirectories(dbFile.getParent());
    try (Connection conn =
        DriverManager.getConnection(
            "jdbc:sqlite:" + dbFile.toAbsolutePath() + "?busy_timeout=5000")) {
      try (Statement statement = conn.createStatement()) {
        statement.execute(
            "CREATE TABLE sessions ("
                + "session_id TEXT PRIMARY KEY, profile_name TEXT NOT NULL, channel TEXT NOT NULL,"
                + " user_id TEXT NOT NULL, messages_json TEXT NOT NULL, status TEXT NOT NULL,"
                + " created_at INTEGER NOT NULL, last_active_at INTEGER NOT NULL, archived_at INTEGER)");
      }
      try (PreparedStatement insert =
          conn.prepareStatement(
              "INSERT INTO sessions(session_id, profile_name, channel, user_id, messages_json,"
                  + " status, created_at, last_active_at) VALUES (?,?,?,?,?,?,?,?)")) {
        for (int index = 0; index <= 100; index++) {
          String profile = (index == 99 || index == 100) ? "same-agent" : "other-agent";
          insert.setString(1, String.format("row-%03d", index));
          insert.setString(2, profile);
          insert.setString(3, "cli");
          insert.setString(4, "wang");
          insert.setString(5, "[]");
          insert.setString(6, "active");
          insert.setLong(7, 1_700_000_000_000L);
          insert.setLong(8, 1_700_000_000_000L + index);
          insert.addBatch();
        }
        insert.executeBatch();
      }
    }
  }
}
