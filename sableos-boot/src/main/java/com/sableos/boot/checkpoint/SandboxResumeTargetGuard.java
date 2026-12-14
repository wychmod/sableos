package com.sableos.boot.checkpoint;

import com.sableos.core.checkpoint.verify.ResumeTargetGuard;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import java.util.List;

/**
 * 用 24 节的沙箱白名单回答「恢复后还能不能碰这个目标」（058）。
 *
 * <p>只做判定：{@link Sandbox#enforce} 通过即返回 {@code true}，拒绝（{@code SandboxViolationException}）即返回
 * {@code false}。不创建、不写入、不发送任何东西——核对发生在恢复受理之前，任何外部动作都不该在这一步发生。
 *
 * <p>沙箱为 null（轻量装配未启用白名单）时全部放行：没有白名单就是没有可收紧的规则，此时剩下的一致性判定仍由其它检查负责。
 */
public final class SandboxResumeTargetGuard implements ResumeTargetGuard {

  private final Sandbox sandbox;

  public SandboxResumeTargetGuard(Sandbox sandbox) {
    this.sandbox = sandbox;
  }

  @Override
  public boolean allowsFileWrite(String path) {
    if (path == null || path.isBlank()) {
      return true;
    }
    return allows(new SandboxAction(ActionType.FILE_WRITE, path));
  }

  @Override
  public boolean allowsShell(String executable, List<String> arguments) {
    if (executable == null || executable.isBlank()) {
      return true;
    }
    return allows(new SandboxAction(ActionType.SHELL_COMMAND, executable, arguments));
  }

  @Override
  public boolean allowsHttp(String url) {
    if (url == null || url.isBlank()) {
      return true;
    }
    return allows(new SandboxAction(ActionType.HTTP_REQUEST, url));
  }

  private boolean allows(SandboxAction action) {
    if (sandbox == null) {
      return true;
    }
    try {
      sandbox.enforce(action);
      return true;
    } catch (RuntimeException denied) {
      return false;
    }
  }
}
