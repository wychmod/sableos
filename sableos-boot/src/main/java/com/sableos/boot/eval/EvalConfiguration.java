package com.sableos.boot.eval;

import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.eval.DefaultEvalRunner;
import com.sableos.core.eval.EvalRunner;
import com.sableos.core.eval.EvalSandboxProbe;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionManager;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 059 评测装配：{@link EvalRunner} 的生产实现与沙箱探测端口。
 *
 * <p><b>红线</b>：本配置不注册 {@code TaskDecorator}、不加 {@code @EnableAsync}。评测的虚拟线程由 {@link
 * DefaultEvalRunner} 自己创建，跨线程上下文一律经 {@code RuntimeContextSnapshot} 显式安装（AGENTS.md §5.2）。
 *
 * <p>{@code TaskWorkspaceService} / {@code FileChangeStore} 用 {@link ObjectProvider}
 * 可选注入：轻量装配（只跑评测端口的单测切片） 没有 025 时仍能启动，此时工作区相关步骤会在执行期落单题 {@code ERROR}，而不是让整个上下文启动失败。
 */
@Configuration
@EnableConfigurationProperties(EvalProperties.class)
public class EvalConfiguration {

  /** 评测执行端口：复用 018 协调器、030 的 PREFLIGHT 运行语义与 025 的普通目录工作区。 */
  @Bean
  public EvalRunner evalRunner(
      ProfileRegistry profileRegistry,
      ContextLoader contextLoader,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunAuditReader runAuditReader,
      ObjectProvider<TaskWorkspaceService> taskWorkspaceService,
      ObjectProvider<FileChangeStore> fileChangeStore,
      EvalSandboxProbe evalSandboxProbe,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock) {
    TaskWorkspaceService workspaces = taskWorkspaceService.getIfAvailable();
    if (workspaces == null) {
      // 025 未装配时给一个「明确失败」的最小实现：执行期落单题 ERROR，而不是启动失败。
      workspaces = new UnavailableTaskWorkspaceServiceImpl();
    }
    return new DefaultEvalRunner(
        profileRegistry,
        contextLoader,
        sessionManager,
        agentService,
        runCoordinator,
        runAuditReader,
        workspaces,
        fileChangeStore.getIfAvailable(),
        evalSandboxProbe,
        sensitiveDataSanitizer,
        clock);
  }

  /**
   * 沙箱只读探测：core 只定义端口（不依赖 {@code sableos-tool}），生产实现在此用 {@code Sandbox.enforce} 包一层。
   *
   * <p>评测工作区根若不在文件白名单内，{@code read_file} 会在工具入口被直接拒绝。与其让每题都「缺读取证据」， 不如在执行前一次性判明并让整集记 {@code
   * ERROR}（{@code EVAL_WORKSPACE_NOT_IN_SANDBOX}）。
   */
  @Bean
  public EvalSandboxProbe evalSandboxProbe(ObjectProvider<Sandbox> sandboxProvider) {
    Sandbox sandbox = sandboxProvider.getIfAvailable();
    if (sandbox == null) {
      // 没有沙箱的轻量装配：工具同样没有沙箱可过，按「允许」处理，让评测照常跑。
      return path -> true;
    }
    return (Path path) -> {
      try {
        sandbox.enforce(new SandboxAction(ActionType.FILE_READ, path.toString()));
        return true;
      } catch (RuntimeException denied) {
        return false;
      }
    };
  }
}
