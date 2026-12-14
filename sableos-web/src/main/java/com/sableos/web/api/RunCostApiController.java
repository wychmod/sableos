package com.sableos.web.api;

import com.sableos.core.cost.RunCostService;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.RunAction;
import com.sableos.web.api.dto.RunCostView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 按 {@code runId} 读取费用估算的只读端点（055）。
 *
 * <p><b>零迁移</b>：数据全部来自既有 {@code llm_calls}。授权与 {@code GET /api/v1/runs/{runId}} 同口径——未认证 401、无权
 * 403、运行不存在 404；本类不新写鉴权，复用 018 {@link AccessAuthorizer}。
 *
 * <p>未装配费用服务（轻量上下文）时返回 404，而不是伪造一个「0 元」报告。
 */
@RestController
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "端点内部调用 018 AccessAuthorizer：未认证 401、越权 403、运行不存在 404；"
            + "注入的 RunCostService / RunCoordinator 是协作者，本类不把它们返回给调用方。")
public class RunCostApiController {

  private final RunCostService costService;
  private final RunCoordinator coordinator;
  private final AccessAuthorizer authorizer;

  public RunCostApiController(
      RunCostService costService, RunCoordinator coordinator, AccessAuthorizer authorizer) {
    this.costService = costService;
    this.coordinator = coordinator;
    this.authorizer = authorizer;
  }

  /**
   * 查询某次运行的费用估算。
   *
   * @param runId 运行标识
   * @return 五字段信封包装的费用报告
   */
  @GetMapping("/api/v1/runs/{runId}/cost")
  public ApiResponse<RunCostView> cost(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record =
        coordinator.find(runId).orElseThrow(() -> new ResourceNotFoundException("运行不存在"));
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    if (costService == null) {
      throw new ResourceNotFoundException("本次部署未启用费用估算: " + runId);
    }
    return ApiResponse.ok(RunCostView.from(costService.readByRunId(runId)));
  }
}
