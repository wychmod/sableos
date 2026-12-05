package com.sableos.storage.filechange;

import com.sableos.core.filechange.FileChangeAttribution;
import com.sableos.core.filechange.UncoveredChangeDetector;
import com.sableos.core.filechange.UncoveredChangeNotice;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 按 {@code tool_invocations} 探测未确认归属的变更（025）。
 *
 * <p>只有 {@code write_file} / {@code edit_file} / {@code multi_edit} 走 {@code
 * ProtectedFileCommitter}；其余能改文件的 调用（Shell、MCP、未知工具）都只发提示，<b>绝不</b>进入自动回退覆盖范围。
 */
public class JpaUncoveredChangeDetector implements UncoveredChangeDetector {

  private static final String SOURCE_SHELL_TOOL = "SHELL_TOOL";
  private static final String SOURCE_EXTERNAL_PROCESS = "EXTERNAL_PROCESS";
  private static final String CONTROL_CHARS = "[\\r\\n]";
  private static final String SHELL_TOOL_NAMES = "shell";
  private static final Set<String> CONFIRMED_FILE_TOOLS =
      Set.of("write_file", "edit_file", "multi_edit", "file_change_rollback");
  private static final int MAX_SUMMARY_LENGTH = 200;

  private final ToolInvocationRepository repository;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：repository 是注入的 Spring 协作者，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public JpaUncoveredChangeDetector(ToolInvocationRepository repository) {
    this.repository = repository;
  }

  @Override
  public List<UncoveredChangeNotice> detect(String runId) {
    List<ToolInvocation> invocations = repository.findByRunIdOrderByIdAsc(runId);
    List<UncoveredChangeNotice> notices = new ArrayList<>();
    for (ToolInvocation invocation : invocations) {
      String toolName = invocation.getToolName();
      if (toolName == null || CONFIRMED_FILE_TOOLS.contains(toolName)) {
        continue;
      }
      notices.add(
          new UncoveredChangeNotice(
              SHELL_TOOL_NAMES.equals(toolName) ? SOURCE_SHELL_TOOL : SOURCE_EXTERNAL_PROCESS,
              invocation.getToolCallId(),
              summary(toolName),
              FileChangeAttribution.UNCONFIRMED));
    }
    return List.copyOf(notices);
  }

  /** 脱敏摘要：只点名工具名，不回显调用入参。 */
  private static String summary(String toolName) {
    String text = "本次运行含未经文件提交器确认的改动（工具：" + toolName + "），不在自动回退覆盖范围内";
    String safe = text.replaceAll(CONTROL_CHARS, "_");
    return safe.length() <= MAX_SUMMARY_LENGTH ? safe : safe.substring(0, MAX_SUMMARY_LENGTH);
  }
}
