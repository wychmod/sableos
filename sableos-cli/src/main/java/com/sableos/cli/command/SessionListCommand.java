package com.sableos.cli.command;

import com.sableos.core.security.Principal;
import com.sableos.core.session.InvalidSessionCursorException;
import com.sableos.core.session.SessionCursorCodec;
import com.sableos.core.session.SessionQuery;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * 轻命令：会话概览。裸 JDBC 只读查 {@code sessions} 表（与重命令读同一个库），零 Spring（对齐 oryxos {@code SessionListCommand}）。
 *
 * <p>轻/重判据是"要不要调模型/跑引擎"——列个表不要，故不起 4 秒上下文；SQLite 驱动运行期由 fat JAR 提供。
 *
 * <p>026：无参数调用保持原查询与原格式化输出；任一筛选 / 分页参数传入时切换到同等 Keyset 参数化 SQL。
 */
@Command(
    name = "session",
    description = "Session 相关操作",
    mixinStandardHelpOptions = true,
    subcommands = SessionListCommand.ListCommand.class)
public class SessionListCommand implements Runnable {

  @Override
  public void run() {
    new picocli.CommandLine(this).usage(System.out);
  }

  @Command(name = "list", description = "列出会话", mixinStandardHelpOptions = true)
  static class ListCommand implements Runnable {

    private static final String QUERY =
        "SELECT session_id, profile_name, status, last_active_at FROM sessions"
            + " ORDER BY last_active_at DESC LIMIT 100";
    private static final String LIKE_ESCAPE = "escape '!'";
    private static final int KEYWORD_COLUMNS = 4;

    @Option(names = "--agent", description = "按 Agent（Profile 名）筛选")
    String agent;

    @Option(names = "--status", description = "按状态筛选（active / archived）")
    String status;

    @Option(names = "--keyword", description = "按会话标识 / Agent / 状态 / 渠道关键词筛选")
    String keyword;

    @Option(names = "--since", description = "最后活跃时间下界（ISO-8601）")
    String since;

    @Option(names = "--until", description = "最后活跃时间上界（ISO-8601）")
    String until;

    @Option(names = "--limit", description = "单页条数（1..100，默认 20）")
    Integer limit;

    @Option(names = "--cursor", description = "上一页返回的游标")
    String cursor;

    @Override
    public void run() {
      boolean filtered =
          agent != null
              || status != null
              || keyword != null
              || since != null
              || until != null
              || limit != null
              || cursor != null;
      if (!filtered) {
        runOriginal();
        return;
      }
      runFiltered();
    }

    private void runOriginal() {
      if (LightDbConfig.sqliteFileMissing()) {
        System.out.println("暂无会话（" + LightDbConfig.describe() + " 尚未创建，首次 chat 时生成）。");
        return;
      }
      try (Connection conn = LightDbConfig.connect();
          Statement stmt = conn.createStatement();
          ResultSet rs = stmt.executeQuery(QUERY)) {
        boolean any = false;
        while (rs.next()) {
          any = true;
          printRow(
              rs.getString("session_id"),
              rs.getString("profile_name"),
              rs.getString("status"),
              rs.getString("last_active_at"));
        }
        if (!any) {
          System.out.println("暂无会话。");
        }
      } catch (SQLException e) {
        System.err.println("查询会话失败: " + e.getMessage());
      }
    }

    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
        value = "SQL_PREPARED_STATEMENT_GENERATED_FROM_NONCONSTANT_STRING",
        justification = "确认误报：SQL 只由本类的常量片段拼接，所有用户输入均通过 PreparedStatement 的 ? 参数绑定，不存在字符串插值。")
    private void runFiltered() {
      SessionQuery query;
      SessionCursorCodec.DecodedCursor decoded = null;
      SessionCursorCodec codec = new SessionCursorCodec();
      try {
        query =
            new SessionQuery(
                keyword,
                agent,
                status,
                parseInstant(since, "--since"),
                parseInstant(until, "--until"),
                cursor,
                limit == null ? SessionQuery.DEFAULT_LIMIT : limit);
        if (query.cursor() != null) {
          decoded = codec.decode(query.cursor(), query, Principal.ANONYMOUS);
        }
      } catch (InvalidSessionCursorException invalid) {
        System.err.println(InvalidSessionCursorException.SAFE_CLIENT_MESSAGE);
        return;
      } catch (IllegalArgumentException invalid) {
        System.err.println(invalid.getMessage());
        return;
      }
      if (LightDbConfig.sqliteFileMissing()) {
        System.out.println("暂无会话（" + LightDbConfig.describe() + " 尚未创建，首次 chat 时生成）。");
        return;
      }
      try (Connection conn = LightDbConfig.connect()) {
        boolean hasVisibility = hasColumn(conn, "sessions", "visibility");
        String sql = buildSql(hasVisibility, query);
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
          int index = bind(statement, query, decoded, hasVisibility);
          statement.setInt(index, query.limit() + 1);
          List<Row> rows = readRows(statement, query.limit());
          if (rows.isEmpty()) {
            System.out.println("未找到匹配的会话。");
            return;
          }
          int printable = Math.min(rows.size(), query.limit());
          for (int position = 0; position < printable; position++) {
            Row row = rows.get(position);
            printRow(row.id(), row.profileName(), row.status(), row.lastActive());
          }
          if (rows.size() > query.limit()) {
            Row anchor = rows.get(query.limit() - 1);
            String next =
                codec.encode(
                    query,
                    Principal.ANONYMOUS,
                    Instant.ofEpochMilli(anchor.lastActiveMillis()),
                    anchor.id());
            System.out.println("下一页游标: " + next);
          }
        }
      } catch (SQLException e) {
        System.err.println("查询会话失败: " + e.getMessage());
      }
    }

    private static String buildSql(boolean hasVisibility, SessionQuery query) {
      StringBuilder sql =
          new StringBuilder(
              "SELECT session_id, profile_name, status, last_active_at FROM sessions WHERE 1=1");
      if (hasVisibility) {
        sql.append(" AND visibility = 'unprotected'");
      }
      if (query.cursor() != null) {
        sql.append(" AND (last_active_at < ? OR (last_active_at = ? AND session_id < ?))");
      }
      if (query.profileName() != null) {
        sql.append(" AND profile_name = ?");
      }
      if (query.status() != null) {
        sql.append(" AND status = ?");
      }
      if (query.activeAfter() != null) {
        sql.append(" AND last_active_at >= ?");
      }
      if (query.activeBefore() != null) {
        sql.append(" AND last_active_at <= ?");
      }
      if (query.keyword() != null) {
        sql.append(" AND (lower(session_id) LIKE ? ").append(LIKE_ESCAPE);
        sql.append(" OR lower(profile_name) LIKE ? ").append(LIKE_ESCAPE);
        sql.append(" OR lower(status) LIKE ? ").append(LIKE_ESCAPE);
        sql.append(" OR lower(channel) LIKE ? ").append(LIKE_ESCAPE).append(')');
      }
      sql.append(" ORDER BY last_active_at DESC, session_id DESC LIMIT ?");
      return sql.toString();
    }

    /**
     * 按固定顺序绑定可选筛选参数。
     *
     * <p>顺序必须与 {@link #buildSql} 完全一致：先游标，再 Agent / 状态 / 时间 / 关键词。
     */
    private static int bind(
        PreparedStatement statement,
        SessionQuery query,
        SessionCursorCodec.DecodedCursor decoded,
        boolean hasVisibility)
        throws SQLException {
      int index = 1;
      if (decoded != null) {
        long millis = decoded.lastActiveAt().toEpochMilli();
        statement.setLong(index++, millis);
        statement.setLong(index++, millis);
        statement.setString(index++, decoded.sessionId());
      }
      if (query.profileName() != null) {
        statement.setString(index++, query.profileName());
      }
      if (query.status() != null) {
        statement.setString(index++, query.status());
      }
      if (query.activeAfter() != null) {
        statement.setLong(index++, query.activeAfter().toEpochMilli());
      }
      if (query.activeBefore() != null) {
        statement.setLong(index++, query.activeBefore().toEpochMilli());
      }
      if (query.keyword() != null) {
        String pattern = "%" + escapeLike(query.keyword().toLowerCase(java.util.Locale.ROOT)) + "%";
        for (int i = 0; i < KEYWORD_COLUMNS; i++) {
          statement.setString(index++, pattern);
        }
      }
      return index;
    }

    private static List<Row> readRows(PreparedStatement statement, int limit) throws SQLException {
      List<Row> rows = new ArrayList<>();
      try (ResultSet rs = statement.executeQuery()) {
        while (rs.next() && rows.size() <= limit) {
          rows.add(
              new Row(
                  rs.getString("session_id"),
                  rs.getString("profile_name"),
                  rs.getString("status"),
                  rs.getString("last_active_at"),
                  rs.getLong("last_active_at")));
        }
      }
      return rows;
    }

    private static boolean hasColumn(Connection conn, String table, String column) {
      try (ResultSet rs = conn.getMetaData().getColumns(null, null, table, column)) {
        return rs.next();
      } catch (SQLException ignored) {
        return false;
      }
    }

    private static Instant parseInstant(String value, String option) {
      if (value == null || value.isBlank()) {
        return null;
      }
      try {
        return Instant.parse(value.trim());
      } catch (DateTimeParseException invalid) {
        throw new IllegalArgumentException(option + " 不是合法的 ISO-8601 时间");
      }
    }

    private static String escapeLike(String value) {
      return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static void printRow(String id, String profile, String status, String lastActive) {
      System.out.printf(
          "%-40s %-16s %-9s %s%n", id, profile, status, lastActive == null ? "-" : lastActive);
    }

    private record Row(
        String id, String profileName, String status, String lastActive, long lastActiveMillis) {}
  }
}
