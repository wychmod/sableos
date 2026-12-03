package com.sableos.channel.cli;

import com.sableos.core.security.Principal;
import com.sableos.core.session.InvalidSessionCursorException;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionPage;
import com.sableos.core.session.SessionQuery;
import com.sableos.core.terminal.InputRole;
import com.sableos.core.terminal.TerminalInputArbiter;
import java.io.PrintStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * 会话搜索与交互式选择（026）。
 *
 * <p>选中后只返回会话摘要，由调用方复用 {@code --session} 的显式继续路径进入原会话；取消、空结果或游标失效都不会新建会话。
 */
public final class InteractiveSessionSelector {

  private static final String NEXT = "n";
  private static final String PREVIOUS = "b";
  private static final String CANCEL = "q";
  private static final String EMPTY_CURSOR = "";

  private final SessionManager sessionManager;

  public InteractiveSessionSelector(SessionManager sessionManager) {
    this.sessionManager = sessionManager;
  }

  /**
   * 翻页选择会话。
   *
   * @return 选中的摘要；取消或没有结果时为空
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只比较固定 ASCII 选择指令 n / b / q；非自然语言大小写映射。")
  public Optional<SessionListItem> select(
      SessionQuery baseQuery, Principal principal, TerminalInputArbiter arbiter, PrintStream out) {
    SessionQuery base =
        baseQuery == null ? SessionQuery.firstPage(CliChatOptions.DEFAULT_PAGE_SIZE) : baseQuery;
    Principal current = principal == null ? Principal.ANONYMOUS : principal;
    Deque<String> previousCursors = new ArrayDeque<>();
    String cursor = null;
    int pageNumber = 1;
    while (true) {
      SessionPage page;
      try {
        page = sessionManager.search(base.withCursor(cursor), current);
      } catch (InvalidSessionCursorException invalid) {
        out.println(InvalidSessionCursorException.SAFE_CLIENT_MESSAGE);
        return Optional.empty();
      } catch (IllegalArgumentException invalid) {
        out.println(invalid.getMessage());
        return Optional.empty();
      } catch (UnsupportedOperationException unsupported) {
        out.println("当前实现不支持会话搜索。");
        return Optional.empty();
      }
      out.printf("会话搜索结果（第 %d 页）：%n", pageNumber);
      List<SessionListItem> items = page.items();
      if (items.isEmpty()) {
        out.println("未找到匹配的会话。");
      } else {
        for (int index = 0; index < items.size(); index++) {
          SessionListItem item = items.get(index);
          out.printf(
              "  %2d) %-44s %-16s %-9s %s%n",
              index + 1, item.id(), item.profileName(), item.status(), item.lastActiveAt());
        }
      }
      out.printf("输入序号选择，%s 下一页，%s 上一页，%s 取消：%n", NEXT, PREVIOUS, CANCEL);
      String line = arbiter.readLine(InputRole.SESSION_SELECTOR, "> ");
      if (line == null) {
        return Optional.empty();
      }
      String command = line.trim();
      if (command.isEmpty() || CANCEL.equalsIgnoreCase(command)) {
        return Optional.empty();
      }
      if (NEXT.equalsIgnoreCase(command)) {
        if (page.hasMore()) {
          previousCursors.push(cursor == null ? EMPTY_CURSOR : cursor);
          cursor = page.nextCursor();
          pageNumber++;
        } else {
          out.println("已经是最后一页。");
        }
        continue;
      }
      if (PREVIOUS.equalsIgnoreCase(command)) {
        if (previousCursors.isEmpty()) {
          out.println("已经是第一页。");
        } else {
          String restored = previousCursors.pop();
          cursor = EMPTY_CURSOR.equals(restored) ? null : restored;
          pageNumber = Math.max(1, pageNumber - 1);
        }
        continue;
      }
      Optional<SessionListItem> selected = parseSelection(command, items);
      if (selected.isPresent()) {
        return selected;
      }
      out.println("序号超出范围，请重新输入。");
    }
  }

  private static Optional<SessionListItem> parseSelection(
      String command, List<SessionListItem> items) {
    try {
      int index = Integer.parseInt(command);
      if (index >= 1 && index <= items.size()) {
        return Optional.of(items.get(index - 1));
      }
      return Optional.empty();
    } catch (NumberFormatException notNumber) {
      return Optional.empty();
    }
  }
}
