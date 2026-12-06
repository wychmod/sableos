package com.sableos.web.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.preflight.PreflightReport;
import com.sableos.core.preflight.PreflightService;
import com.sableos.core.preflight.PreflightServiceImpl;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.PreflightAcceptedView;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 试跑入口与报告（030，{@code contracts/preflight-api.md} §1）。
 *
 * <p>薄门面：认证、Agent 名校验、对象级管理权与运行归属全部在 {@link PreflightService} 内按固定顺序完成；本类只负责请求体白名单校验、202 状态与五字段信封。
 *
 * <p><b>请求体白名单</b>：只接受 {@code message}；草稿、自定义接收器、会话 / 模式 / 运行标识等字段一律 400，服务端不接受客户端指定的执行边界。
 */
@RestController
@RequestMapping("/api/v1/agents")
@Tag(name = "Agent Preflight", description = "上线前试跑与报告（030）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本端点自身先过 018 "
            + "AccessAuthorizer 的认证与 Agent 对象级管理权（401 / 403），暴露面另由部署方式兜底。")
public class PreflightApiController {

  private static final Logger LOG = LoggerFactory.getLogger(PreflightApiController.class);

  private final PreflightService preflightService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：注入的是只读编排服务，本类不返回它，也不暴露其内部字段。" + "撤销条件：新增暴露该字段的 getter。")
  public PreflightApiController(PreflightService preflightService) {
    this.preflightService = preflightService;
  }

  /** 受理一次试跑：202 + {@code Location} 指向报告。 */
  @Operation(summary = "发起一次 Agent 试跑")
  @PostMapping("/{name}/preflights")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public ApiResponse<PreflightAcceptedView> start(
      @PathVariable String name,
      @RequestBody com.fasterxml.jackson.databind.JsonNode body,
      HttpServletResponse response) {
    String message = messageOf(body);
    PreflightServiceImpl.StartedRun started = startWithDetails(name, message);
    RunRecord record = started.record();
    response.setHeader(
        "Location",
        "/api/v1/agents/" + urlSegment(name) + "/preflights/" + urlSegment(record.runId()));
    response.setHeader("Cache-Control", "no-store");
    // findsecbugs 只认字面量净化写法：用户可控的 agent 名与 runId 必须在 LOG 调用处直接去除 CRLF。
    LOG.info(
        "Preflight accepted: agent={} runId={}",
        name.replaceAll("[\r\n]", "_"),
        record.runId().replaceAll("[\r\n]", "_"));
    return ApiResponse.ok(
        new PreflightAcceptedView(
            record.runId(),
            record.sessionId(),
            record.mode() == null ? null : record.mode().name(),
            record.status() == null ? null : record.status().name(),
            started.configVersion(),
            record.deadlineAt() == null ? null : record.deadlineAt().toString()));
  }

  /** 读取当前可见的部分或完成报告。 */
  @Operation(summary = "查询试跑报告")
  @GetMapping("/{name}/preflights/{runId}")
  public ApiResponse<PreflightReport> get(
      @PathVariable String name, @PathVariable String runId, HttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store");
    PreflightReport report = preflightService.get(PrincipalContext.current(), name, runId);
    return ApiResponse.ok(report);
  }

  /** preflightService 的生产实现是 {@link PreflightServiceImpl}；其它实现拿不到配置版本时回退空。 */
  private PreflightServiceImpl.StartedRun startWithDetails(String name, String message) {
    if (preflightService instanceof PreflightServiceImpl impl) {
      return impl.startDetailed(PrincipalContext.current(), name, message);
    }
    return new PreflightServiceImpl.StartedRun(
        preflightService.start(PrincipalContext.current(), name, message), null);
  }

  /**
   * 请求体白名单：MVC 已完成 JSON 语法解析，这里只接受对象且字段仅为 {@code message}。
   *
   * <p>非对象、缺 {@code message}、{@code message} 非文本，以及任何「草稿 / 接收器 / 会话 / 模式 / 运行标识」字段一律 400。
   */
  private static String messageOf(JsonNode node) {
    if (node == null || node.isNull()) {
      throw new IllegalArgumentException("message 不能为空");
    }
    if (!node.isObject()) {
      throw new IllegalArgumentException("请求体必须是 JSON 对象");
    }
    var fields = node.fieldNames();
    while (fields.hasNext()) {
      String field = fields.next();
      if (!"message".equals(field)) {
        throw new IllegalArgumentException("不支持的试跑参数：" + field);
      }
    }
    JsonNode message = node.get("message");
    if (message == null || !message.isTextual()) {
      throw new IllegalArgumentException("message 不能为空");
    }
    return message.asText();
  }

  private static String urlSegment(String value) {
    return value == null ? "" : value.replaceAll("[^A-Za-z0-9._:-]", "_");
  }
}
