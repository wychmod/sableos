package com.sableos.web.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactCleanupService;
import com.sableos.core.artifact.ArtifactPreview;
import com.sableos.core.artifact.ArtifactPreviewQuery;
import com.sableos.core.artifact.CleanupRun;
import com.sableos.core.artifact.CleanupSelection;
import com.sableos.core.artifact.CleanupSubmitResult;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工作区临时产物清理门面（034 / {@code contracts/cleanup-admin-api.md} §1）。
 *
 * <p>薄门面：认证、全工作区管理权限、范围核验与幂等判定都在 {@link ArtifactCleanupService} 内完成；本类只做参数白名单、状态码与 5
 * 字段信封。响应与日志只输出净化后的 ID、状态与原因码，绝不输出路径、存储键或产物正文。
 */
@RestController
@RequestMapping("/api/v1/artifacts")
@Tag(name = "Artifact Cleanup", description = "临时产物保留与清理（034）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 "
            + "AccessAuthorizer.requireAdmin（401 / 403），暴露面另由部署方式兜底。")
public class ArtifactCleanupApiController {

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactCleanupApiController.class);

  private final ArtifactCleanupService cleanupService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：注入的是只读编排服务，本类不返回它，也不暴露其内部字段。" + "撤销条件：新增暴露该字段的 getter。")
  public ArtifactCleanupApiController(ArtifactCleanupService cleanupService) {
    this.cleanupService = cleanupService;
  }

  /** 只读预览：分类、分页与保护理由。 */
  @Operation(summary = "预览可清理的临时产物")
  @GetMapping("/cleanup/preview")
  public ApiResponse<ArtifactPreview> preview(
      @RequestParam(required = false) String category,
      @RequestParam(required = false) Integer limit,
      @RequestParam(required = false) String cursor,
      HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    Principal principal = PrincipalContext.current();
    ArtifactPreviewQuery query =
        new ArtifactPreviewQuery(
            parseCategory(category),
            limit == null
                ? com.sableos.core.artifact.DefaultArtifactCleanupServiceImpl.DEFAULT_LIMIT
                : limit,
            cursor);
    return ApiResponse.ok(cleanupService.preview(query, principal));
  }

  /** 显式提交：新批次 202，同键同范围重放 200。 */
  @Operation(summary = "提交一次临时产物清理")
  @PostMapping("/cleanup-runs")
  public ResponseEntity<ApiResponse<CleanupRun>> submit(
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody JsonNode body,
      HttpServletResponse response) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new IllegalArgumentException("缺少 Idempotency-Key 请求头");
    }
    CleanupSelection selection = new CleanupSelection(artifactIdsOf(body));
    Principal principal = PrincipalContext.current();
    CleanupSubmitResult result = cleanupService.submit(selection, idempotencyKey, principal);
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("Location", "/api/v1/artifacts/cleanup-runs/" + result.run().cleanupRunId());
    // findsecbugs 只认字面量净化写法：runId 来自本次受理结果，仍在 LOG 调用处直接去除 CRLF。
    LOG.info(
        "Artifact cleanup submitted: runId={} status={} replay={}",
        result.run().cleanupRunId().replaceAll("[\r\n]", "_"),
        String.valueOf(result.run().status()).replaceAll("[\r\n]", "_"),
        Boolean.toString(result.replay()).replaceAll("[\r\n]", "_"));
    return ResponseEntity.status(result.replay() ? HttpStatus.OK : HttpStatus.ACCEPTED)
        .body(ApiResponse.ok(result.run()));
  }

  /** 按 ID 查询批次、逐项结果与释放量。 */
  @Operation(summary = "查询临时产物清理批次")
  @GetMapping("/cleanup-runs/{cleanupRunId}")
  public ApiResponse<CleanupRun> get(
      @PathVariable String cleanupRunId, HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    Principal principal = PrincipalContext.current();
    CleanupRun run =
        cleanupService
            .getRun(cleanupRunId, principal)
            .orElseThrow(() -> new ResourceNotFoundException("清理批次不存在"));
    return ApiResponse.ok(run);
  }

  /** 类别过滤：缺省不过滤；出现未知值一律 400。 */
  private static ArtifactCategory parseCategory(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    ArtifactCategory category = ArtifactCategory.parse(value);
    if (category == null) {
      throw new IllegalArgumentException("未知产物类别：" + value);
    }
    return category;
  }

  /**
   * 请求体白名单：只接受 {@code artifactIds} 字符串数组。
   *
   * <p>任何路径、存储键或执行边界字段（{@code path} / {@code storageKey} / {@code workspace} 等）都返回 400。
   */
  private static List<String> artifactIdsOf(JsonNode node) {
    if (node == null || !node.isObject()) {
      throw new IllegalArgumentException("请求体必须是 JSON 对象");
    }
    var fields = node.fieldNames();
    while (fields.hasNext()) {
      String field = fields.next();
      if (!"artifactIds".equals(field)) {
        throw new IllegalArgumentException("不支持的清理参数：" + field);
      }
    }
    JsonNode ids = node.get("artifactIds");
    if (ids == null || !ids.isArray() || ids.isEmpty()) {
      throw new IllegalArgumentException("artifactIds 不能为空");
    }
    List<String> values = new ArrayList<>(ids.size());
    for (JsonNode id : ids) {
      if (!id.isTextual()) {
        throw new IllegalArgumentException("artifactIds 必须是字符串数组");
      }
      values.add(id.asText());
    }
    return values;
  }
}
