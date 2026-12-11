package com.sableos.core.tool;

/**
 * 当前工具调用标识的线程上下文（044）。
 *
 * <p>工具返回结果里要随附「本次读取对应的 {@code toolCallId}」——同一会话先后读同一文件的旧 / 新版本必须能分别标记， 只按路径覆盖做不到（025 的会话级 tracker
 * 只保留最新一条）。{@code SableTool.execute} 的签名不带调用标识，故由 {@link ToolExecutor} 在执行前置入、执行后清除。
 *
 * <p><b>普通 {@code ThreadLocal}，不用 {@code InheritableThreadLocal}</b>（AGENTS.md §5.2）：并行派发时 {@code
 * ToolExecutor} 本身就跑在工作线程上，置入 / 清除都发生在真正执行工具的那条线程，无需跨线程继承；跨线程继承反而会让「父调用的标识」串到 未显式置入的子任务里。
 */
public final class ToolInvocationContext {

  private static final ThreadLocal<String> CURRENT_TOOL_CALL_ID = new ThreadLocal<>();

  private ToolInvocationContext() {}

  /** 当前工具调用标识；不在执行器上下文内（直接调用工具 / 单测）时为 {@code null}。 */
  public static String currentToolCallId() {
    return CURRENT_TOOL_CALL_ID.get();
  }

  /** 安装到当前线程；传 null 等价于清空。 */
  public static void setToolCallId(String toolCallId) {
    if (toolCallId == null) {
      CURRENT_TOOL_CALL_ID.remove();
    } else {
      CURRENT_TOOL_CALL_ID.set(toolCallId);
    }
  }

  /** 清除（执行工具后调用，避免线程复用时串到下一个调用）。 */
  public static void clear() {
    CURRENT_TOOL_CALL_ID.remove();
  }

  /** 换成下一个标识并返回原值（null 表示本作用域内没有标识）。 */
  public static String replace(String toolCallId) {
    String previous = CURRENT_TOOL_CALL_ID.get();
    setToolCallId(toolCallId);
    return previous;
  }

  /** 恢复 {@link #replace} 之前的值。 */
  public static void restore(String previous) {
    setToolCallId(previous);
  }
}
