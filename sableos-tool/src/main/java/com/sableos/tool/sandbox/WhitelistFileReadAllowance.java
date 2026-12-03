package com.sableos.tool.sandbox;

import com.sableos.core.terminal.FilePathReadAllowance;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;

/**
 * 文件只读白名单判定（026）：复用 {@link WhitelistSandbox} 的策略快照与 {@link WhitelistPolicy#resolveRealPath}
 * 解析逻辑，与工具执行时的路径校验零策略分叉。
 *
 * <p>任何异常或无法解析的路径一律拒绝（fail-closed）。
 */
public final class WhitelistFileReadAllowance implements FilePathReadAllowance {

  private final WhitelistSandbox sandbox;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：WhitelistSandbox 是注入的协作者，本类只读取其不可变策略快照，不暴露也不修改它。")
  public WhitelistFileReadAllowance(WhitelistSandbox sandbox) {
    this.sandbox = sandbox;
  }

  @Override
  public boolean isReadAllowed(Path absolutePath) {
    if (absolutePath == null || sandbox == null) {
      return false;
    }
    try {
      Path resolved = WhitelistPolicy.resolveRealPath(absolutePath.toAbsolutePath().normalize());
      return sandbox.currentPolicy().allowedRoots().stream().anyMatch(resolved::startsWith);
    } catch (RuntimeException invalid) {
      return false;
    }
  }
}
