package com.sableos.web.api;

import com.sableos.core.diagnostics.AgentDiagnosticsReport;
import com.sableos.core.diagnostics.AgentDiagnosticsService;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 配置与依赖诊断端点（031）。
 *
 * <p>薄门面：认证、Agent 名校验与对象级管理权全部在 {@link AgentDiagnosticsService#inspect} 内按固定顺序完成； 本类只负责 404
 * 投影与五字段信封。响应由 {@link com.sableos.web.NoStoreCacheInterceptor} 统一加 {@code Cache-Control: no-store}。
 */
@RestController
@RequestMapping("/api/v1/agents")
@Tag(name = "Agent Diagnostics", description = "按 Agent 查看实际生效配置与依赖状态（031）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本端点自身先过 018 "
            + "AccessAuthorizer 的认证与 Agent 对象级管理权（401 / 403），暴露面另由部署方式兜底。")
public class AgentDiagnosticsApiController {

  private static final Logger LOG = LoggerFactory.getLogger(AgentDiagnosticsApiController.class);

  private final AgentDiagnosticsService diagnostics;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：注入的是只读诊断协作者，本类不返回它，也不暴露其内部字段或集合。" + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public AgentDiagnosticsApiController(AgentDiagnosticsService diagnostics) {
    this.diagnostics = diagnostics;
  }

  /** 读取一个已登记 Agent 的诊断报告；缺失或失联的子依赖按报告状态表示。 */
  @Operation(summary = "读取 Agent 配置与依赖诊断")
  @GetMapping("/{name}/diagnostics")
  public ApiResponse<AgentDiagnosticsReport> diagnostics(@PathVariable String name) {
    Optional<AgentDiagnosticsReport> report = diagnostics.inspect(PrincipalContext.current(), name);
    if (report.isEmpty()) {
      LOG.info("Agent diagnostics: agent={} status=404", safe(name));
      throw new ResourceNotFoundException("Agent 不存在: " + name);
    }
    LOG.info("Agent diagnostics: agent={} status=200", safe(name));
    return ApiResponse.ok(report.get());
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? "" : value.replaceAll("[\r\n]", "_");
  }
}
