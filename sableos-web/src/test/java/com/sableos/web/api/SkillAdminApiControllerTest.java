package com.sableos.web.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.skill.SkillBindingImpact;
import com.sableos.core.skill.SkillDistributionService;
import com.sableos.core.skill.SkillDuplicateVersionException;
import com.sableos.core.skill.SkillImportResult;
import com.sableos.core.skill.SkillInUseException;
import com.sableos.core.skill.SkillPackage;
import com.sableos.core.skill.SkillPackageDetail;
import com.sableos.core.skill.SkillPackageStatus;
import com.sableos.core.skill.SkillSourceType;
import com.sableos.core.skill.SkillValidationException;
import com.sableos.core.skill.SkillValidationReport;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 028：Skill 管理端点鉴权、5 字段信封与 400 / 409 映射。 */
class SkillAdminApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");

  private static MockMvc mvcFor(SkillDistributionService target) {
    return MockMvcBuilders.standaloneSetup(new SkillAdminApiController(target))
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());

  private SkillDistributionService service;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    service = mock(SkillDistributionService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(new SkillAdminApiController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("列表返回 5 字段信封")
  void listEnvelope() throws Exception {
    when(service.listSkills(any())).thenReturn(List.of(detail("1.0.0")));

    mvc.perform(get("/api/v1/skills"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").hasJsonPath())
        .andExpect(jsonPath("$.data[0].activePackage.name").value("report-format"))
        .andExpect(jsonPath("$.data[0].bindingImpact.boundAgents[0]").value("agent-a"));
  }

  @Test
  @DisplayName("JSON 导入成功返回登记结果")
  void importJsonOk() throws Exception {
    when(service.importFiles(any(), any(), eq("1.0.0"), anyString(), any()))
        .thenReturn(importResult());

    mvc.perform(
            post("/api/v1/skills/import")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"report-format\",\"version\":\"1.0.0\",\"sourceRef\":\"src\","
                        + "\"files\":{\"SKILL.md\":\"---\\nname: report-format\\ndescription: d\\n---\\n正文\"}}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.packageView.name").value("report-format"))
        .andExpect(jsonPath("$.data.packageView.status").value("ACTIVE"))
        .andExpect(jsonPath("$.data.bindingImpact.boundAgents[0]").value("agent-a"));
  }

  @Test
  @DisplayName("空 files 返回 400")
  void importEmptyFilesBadRequest() throws Exception {
    mvc.perform(
            post("/api/v1/skills/import")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"1.0.0\",\"files\":{}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("校验失败 400 且 data 带问题码")
  void validationFailureBadRequest() throws Exception {
    SkillValidationReport report =
        new SkillValidationReport(
            false,
            null,
            "1.0.0",
            "",
            0,
            0,
            List.of(),
            List.of(
                new com.sableos.core.skill.SkillValidationIssue("PATH_TRAVERSAL", "../x", "越界")));
    SkillDistributionService failing = mock(SkillDistributionService.class);
    org.mockito.Mockito.doThrow(
            new SkillValidationException("Skill 包校验失败 [PATH_TRAVERSAL]: 越界", report))
        .when(failing)
        .importFiles(
            any(), any(), any(), org.mockito.ArgumentMatchers.nullable(String.class), any());

    mvcFor(failing)
        .perform(
            post("/api/v1/skills/import")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"1.0.0\",\"files\":{\"SKILL.md\":\"x\"}}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.data.issues[0].code").value("PATH_TRAVERSAL"));
  }

  @Test
  @DisplayName("重复版本 409")
  void duplicateVersionConflict() throws Exception {
    SkillDistributionService failing = mock(SkillDistributionService.class);
    org.mockito.Mockito.doThrow(new SkillDuplicateVersionException("report-format", "1.0.0"))
        .when(failing)
        .importFiles(
            any(), any(), any(), org.mockito.ArgumentMatchers.nullable(String.class), any());

    mvcFor(failing)
        .perform(
            post("/api/v1/skills/import")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"1.0.0\",\"files\":{\"SKILL.md\":\"x\"}}"))
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.message")
                .value(org.hamcrest.Matchers.containsString("report-format@1.0.0")));
  }

  @Test
  @DisplayName("有引用删除 409 且 data 列出受影响 Agent")
  void deleteInUseConflict() throws Exception {
    org.mockito.Mockito.doThrow(new SkillInUseException("report-format", List.of("agent-a")))
        .when(service)
        .deleteSkill(any(), eq("report-format"));

    mvc.perform(delete("/api/v1/skills/report-format"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.data.skillName").value("report-format"))
        .andExpect(jsonPath("$.data.boundAgents[0]").value("agent-a"));
  }

  @Test
  @DisplayName("未认证 401，非管理员 403")
  void authGates() throws Exception {
    SkillDistributionService unauth =
        mock(
            SkillDistributionService.class,
            org.mockito.Mockito.withSettings()
                .defaultAnswer(
                    invocation -> {
                      throw new UnauthenticatedException("Authentication required");
                    }));
    mvcFor(unauth).perform(get("/api/v1/skills")).andExpect(status().isUnauthorized());

    SkillDistributionService forbidden =
        mock(
            SkillDistributionService.class,
            org.mockito.Mockito.withSettings()
                .defaultAnswer(
                    invocation -> {
                      throw new ForbiddenException("Access denied");
                    }));
    mvcFor(forbidden).perform(get("/api/v1/skills")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("详情不存在 404")
  void detailNotFound() throws Exception {
    when(service.getSkill(any(), eq("missing"))).thenReturn(Optional.empty());

    mvc.perform(get("/api/v1/skills/missing")).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("绑定影响端点返回断链信息")
  void bindingsEndpoint() throws Exception {
    when(service.inspectBindings(any(), eq("report-format")))
        .thenReturn(
            new SkillBindingImpact(
                "report-format", "1.0.0", List.of("agent-a"), true, List.of("agent-b")));

    mvc.perform(get("/api/v1/skills/report-format/bindings"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.hasBrokenLinks").value(true))
        .andExpect(jsonPath("$.data.brokenLinkAgents[0]").value("agent-b"));
  }

  private static SkillPackageDetail detail(String version) {
    return new SkillPackageDetail(
        skillPackage(version),
        List.of(skillPackage(version)),
        new SkillBindingImpact("report-format", version, List.of("agent-a"), false, List.of()));
  }

  private static SkillPackage skillPackage(String version) {
    return new SkillPackage(
        1L,
        "report-format",
        version,
        SkillSourceType.ZIP_ARCHIVE,
        "repo:skills/report-format",
        "a".repeat(64),
        "差异报告格式",
        100,
        2,
        SkillPackageStatus.ACTIVE,
        "valid=true",
        "admin-1",
        NOW,
        NOW,
        NOW);
  }

  private static SkillImportResult importResult() {
    return new SkillImportResult(
        skillPackage("1.0.0"),
        new SkillValidationReport(
            true, "report-format", "1.0.0", "a".repeat(64), 100, 2, List.of(), List.of()),
        new SkillBindingImpact("report-format", null, List.of("agent-a"), false, List.of()),
        false,
        null);
  }
}
