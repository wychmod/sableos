package com.sableos.core.agent;

/** Agent 文件系统边界违规：调用方不得把写入落到 {@code agents/} 真实路径之外。 */
public final class AgentBoundaryException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  private final boolean symlink;

  private AgentBoundaryException(String message, boolean symlink) {
    super(message);
    this.symlink = symlink;
  }

  /** 符号链接导致的边界拒绝。 */
  public static AgentBoundaryException symlink(String message) {
    return new AgentBoundaryException(message, true);
  }

  /** 非目录、真实路径越界或路径形态违规。 */
  public static AgentBoundaryException outside(String message) {
    return new AgentBoundaryException(message, false);
  }

  /** 是否为符号链接违规；PersonaService 据此映射 {@code SYMLINK_ESCAPE}。 */
  public boolean symlink() {
    return symlink;
  }
}
