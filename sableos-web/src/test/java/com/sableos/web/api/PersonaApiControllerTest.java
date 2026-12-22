package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.persona.Persona;
import com.sableos.persona.PersonaDraft;
import com.sableos.persona.PersonaErrorCode;
import com.sableos.persona.PersonaException;
import com.sableos.persona.PersonaInstantiateRequest;
import com.sableos.persona.PersonaInstantiation;
import com.sableos.persona.PersonaListing;
import com.sableos.persona.PersonaQuery;
import com.sableos.persona.PersonaService;
import com.sableos.persona.PersonaSource;
import com.sableos.web.GlobalExceptionHandler;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 062 REST 契约：固定 5 字段信封、查询参数和稳定错误码。 */
class PersonaApiControllerTest {

  private PersonaService service;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    service = mock(PersonaService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(new PersonaApiController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("列表返回 5 字段信封与 items/diagnostics 载荷")
  void listUsesEnvelopeAndParsesFilters() throws Exception {
    when(service.list(any(), any()))
        .thenReturn(new PersonaListing(List.of(builtinPersona()), List.of()));

    mvc.perform(
            get("/api/v1/personas")
                .param("source", "builtin")
                .param("category", "engineering")
                .param("keyword", "review"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.data.items[0].id").value("code-reviewer"))
        .andExpect(jsonPath("$.data.items[0].source").value("BUILTIN"))
        .andExpect(jsonPath("$.data.items[0].readonly").value(true))
        .andExpect(jsonPath("$.data.diagnostics").isArray())
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()));

    ArgumentCaptor<PersonaQuery> query = ArgumentCaptor.forClass(PersonaQuery.class);
    verify(service).checkReadAccess(any());
    verify(service).list(any(), query.capture());
    assertThat(query.getValue().source()).isEqualTo(PersonaSource.BUILTIN);
    assertThat(query.getValue().category()).isEqualTo("engineering");
    assertThat(query.getValue().keyword()).isEqualTo("review");
  }

  @Test
  @DisplayName("非法 source 在查询前返回 400")
  void invalidSourceReturnsBadRequest() throws Exception {
    mvc.perform(get("/api/v1/personas").param("source", "invalid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(containsString("source")));

    verify(service).checkReadAccess(any());
  }

  @Test
  @DisplayName("创建请求解析为领域草稿并返回 CUSTOM 视图")
  void createMapsDraftAndReturnsCustomView() throws Exception {
    Persona custom = customPersona();
    when(service.create(any(), any())).thenReturn(custom);

    mvc.perform(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "id": "team-reviewer",
                      "name": "团队审查员",
                      "category": "engineering",
                      "summary": "按团队规范审查",
                      "tags": ["review"],
                      "version": 2,
                      "recommendedTools": ["read_file"],
                      "body": "# 正文"
                    }
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value("team-reviewer"))
        .andExpect(jsonPath("$.data.source").value("CUSTOM"))
        .andExpect(jsonPath("$.data.readonly").value(false));

    ArgumentCaptor<PersonaDraft> draft = ArgumentCaptor.forClass(PersonaDraft.class);
    verify(service).checkWriteAccess(any());
    verify(service).create(any(), draft.capture());
    assertThat(draft.getValue().id()).isEqualTo("team-reviewer");
    assertThat(draft.getValue().version()).isEqualTo(2);
  }

  @Test
  @DisplayName("缺失请求体先鉴权再返回 400 信封")
  void missingCreateBodyReturnsBadRequestAfterAuthCheck() throws Exception {
    mvc.perform(post("/api/v1/personas").contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(containsString("请求体")));

    verify(service).checkWriteAccess(any());
  }

  @Test
  @DisplayName("404 / 409 / 400 与 CRLF 日志净化口径")
  void mapsStablePersonaErrorCodes() throws Exception {
    when(service.get(any(), eq("missing-persona")))
        .thenThrow(new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "不存在"));
    when(service.get(any(), eq("code-reviewer")))
        .thenThrow(new PersonaException(PersonaErrorCode.BUILTIN_READONLY, "只读\r\n不可修改"));
    when(service.instantiate(any(), eq("general-assistant"), any()))
        .thenThrow(new PersonaException(PersonaErrorCode.PROVIDER_REQUIRED, "缺少 provider"));

    mvc.perform(get("/api/v1/personas/missing-persona"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value(containsString("PERSONA_NOT_FOUND")));

    mvc.perform(get("/api/v1/personas/code-reviewer"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.message").value(containsString("BUILTIN_READONLY")))
        .andExpect(jsonPath("$.message").value(not(containsString("\r"))))
        .andExpect(jsonPath("$.message").value(not(containsString("\n"))));

    mvc.perform(
            post("/api/v1/personas/general-assistant/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"agentName\":\"a1\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(containsString("PROVIDER_REQUIRED")));
  }

  @Test
  @DisplayName("实例化请求保留 previewOnly 与工具覆写语义")
  void instantiateMapsPreviewAndOverrides() throws Exception {
    PersonaInstantiation preview =
        new PersonaInstantiation(
            "general-assistant",
            PersonaSource.BUILTIN,
            "preview-agent",
            "---\nname: preview-agent\n---\n",
            List.of("tool not registered: ghost"),
            true,
            false);
    when(service.instantiate(any(), eq("general-assistant"), any())).thenReturn(preview);

    mvc.perform(
            post("/api/v1/personas/general-assistant/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "agentName": "preview-agent",
                      "provider": {"name": "mock", "model": "mock-model"},
                      "tools": ["read_file", "ghost"],
                      "description": "覆盖描述",
                      "previewOnly": true
                    }
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.previewOnly").value(true))
        .andExpect(jsonPath("$.data.created").value(false))
        .andExpect(jsonPath("$.data.warnings[0]").value("tool not registered: ghost"));

    ArgumentCaptor<PersonaInstantiateRequest> request =
        ArgumentCaptor.forClass(PersonaInstantiateRequest.class);
    verify(service).instantiate(any(), eq("general-assistant"), request.capture());
    assertThat(request.getValue().previewOnly()).isTrue();
    assertThat(request.getValue().provider().name()).isEqualTo("mock");
    assertThat(request.getValue().tools()).containsExactly("read_file", "ghost");
    assertThat(request.getValue().description()).isEqualTo("覆盖描述");
  }

  @Test
  @DisplayName("删除成功仍返回统一信封")
  void deleteReturnsEnvelope() throws Exception {
    mvc.perform(delete("/api/v1/personas/team-reviewer"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));

    verify(service).delete(any(), eq("team-reviewer"));
  }

  private static Persona builtinPersona() {
    return new Persona(
        "code-reviewer",
        "代码审查专家",
        "engineering",
        "只读审查",
        List.of("review"),
        1,
        List.of("read_file", "grep"),
        Map.of("max_iterations", 12),
        "# 正文",
        PersonaSource.BUILTIN,
        true);
  }

  private static Persona customPersona() {
    return new Persona(
        "team-reviewer",
        "团队审查员",
        "engineering",
        "按团队规范审查",
        List.of("review"),
        2,
        List.of("read_file"),
        Map.of(),
        "# 正文",
        PersonaSource.CUSTOM,
        false);
  }
}
