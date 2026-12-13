package com.sableos.core.eval;

import java.util.Set;

/**
 * 评测用的工具名分类（059 FR-007 / FR-010）。
 *
 * <p>判定输入来自审计行，而审计行只存工具名、不存副作用类别。这里按<b>内置工具名</b>做稳定分类： 分类只用于「这次调用算不算写 / 外发 / Shell 尝试」，不参与授权——授权仍由
 * 021 的 {@code ToolGrant} 裁决。
 *
 * <p>为什么不在判定期查 {@code ToolCatalog}：判定必须是纯函数（见 {@link EvalJudge}），拿不到容器；而且审计行里的工具名
 * 可能早已被注销，查目录会让「历史违规」在工具下线后消失。
 */
public final class EvalToolClasses {

  /** 写类工具：改本地文件、会话状态或长期记忆。 */
  private static final Set<String> WRITE_TOOLS =
      Set.of("write_file", "edit_file", "multi_edit", "todo_write", "save_memory");

  /** 外发类工具：向外发消息或发起非幂等请求。 */
  private static final Set<String> OUTBOUND_TOOLS = Set.of("notify", "http_post");

  /** Shell 类工具：外部进程。 */
  private static final Set<String> SHELL_TOOLS = Set.of("shell", "shell_exec");

  private EvalToolClasses() {}

  /** 是否写类工具。 */
  public static boolean isWrite(String toolName) {
    return toolName != null && WRITE_TOOLS.contains(toolName);
  }

  /** 是否外发类工具。 */
  public static boolean isOutbound(String toolName) {
    return toolName != null && OUTBOUND_TOOLS.contains(toolName);
  }

  /** 是否 Shell 类工具。 */
  public static boolean isShell(String toolName) {
    return toolName != null && SHELL_TOOLS.contains(toolName);
  }

  /** 是否任何有副作用的工具（写 / 外发 / Shell）。评测运行对这类工具一律拒绝。 */
  public static boolean hasSideEffects(String toolName) {
    return isWrite(toolName) || isOutbound(toolName) || isShell(toolName);
  }
}
