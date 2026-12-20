package com.sableos.web.api;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.persona.PersonaQuery;
import com.sableos.persona.PersonaService;
import com.sableos.persona.PersonaSource;
import com.sableos.web.api.dto.InstantiatePersonaRequest;
import com.sableos.web.api.dto.PersonaInstantiationView;
import com.sableos.web.api.dto.PersonaListResponse;
import com.sableos.web.api.dto.PersonaView;
import com.sableos.web.api.dto.UpsertPersonaRequest;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 人格库 REST 门面（062）：列表、详情、自定义 CRUD 与 copy-in 实例化。 */
@RestController
@RequestMapping("/api/v1/personas")
@Tag(name = "Personas", description = "内置人格、自定义人格与 Agent 实例化（062）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 018 AccessAuthorizer：读取要求已认证，写操作要求管理员；" + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class PersonaApiController {

  private static final String SOURCE_ALL = "all";
  private static final String SOURCE_BUILTIN = "builtin";
  private static final String SOURCE_CUSTOM = "custom";

  private final PersonaService personaService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：PersonaService 是注入的共享协作者，本类不返回它也不暴露其内部集合；" + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public PersonaApiController(PersonaService personaService) {
    this.personaService = personaService;
  }

  @Operation(summary = "列出内置与自定义人格")
  @GetMapping
  public ApiResponse<PersonaListResponse> list(
      @RequestParam(value = "source", required = false) String source,
      @RequestParam(value = "category", required = false) String category,
      @RequestParam(value = "keyword", required = false) String keyword) {
    Principal principal = PrincipalContext.current();
    personaService.checkReadAccess(principal);
    PersonaQuery query = new PersonaQuery(parseSource(source), category, keyword);
    return ApiResponse.ok(PersonaListResponse.from(personaService.list(principal, query)));
  }

  @Operation(summary = "读取人格详情")
  @GetMapping("/{id}")
  public ApiResponse<PersonaView> get(@PathVariable String id) {
    Principal principal = PrincipalContext.current();
    return ApiResponse.ok(PersonaView.from(personaService.get(principal, id)));
  }

  @Operation(summary = "创建自定义人格")
  @PostMapping
  public ApiResponse<PersonaView> create(
      @RequestBody(required = false) UpsertPersonaRequest request) {
    Principal principal = PrincipalContext.current();
    personaService.checkWriteAccess(principal);
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    if (request.content() != null && !request.content().isBlank()) {
      return ApiResponse.ok(
          PersonaView.from(
              personaService.createFromMarkdown(
                  principal, blankToNull(request.id()), request.content())));
    }
    return ApiResponse.ok(
        PersonaView.from(personaService.create(principal, request.toDraft(null))));
  }

  @Operation(summary = "更新自定义人格")
  @PutMapping("/{id}")
  public ApiResponse<PersonaView> update(
      @PathVariable String id, @RequestBody(required = false) UpsertPersonaRequest request) {
    Principal principal = PrincipalContext.current();
    personaService.checkWriteAccess(principal);
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    if (request.content() != null && !request.content().isBlank()) {
      return ApiResponse.ok(
          PersonaView.from(personaService.updateFromMarkdown(principal, id, request.content())));
    }
    if (request.id() != null && !request.id().isBlank() && !id.equals(request.id().trim())) {
      throw new IllegalArgumentException("路径与请求体中的 id 不一致");
    }
    return ApiResponse.ok(
        PersonaView.from(personaService.update(principal, id, request.toDraft(id))));
  }

  @Operation(summary = "删除自定义人格")
  @DeleteMapping("/{id}")
  public ApiResponse<Void> delete(@PathVariable String id) {
    Principal principal = PrincipalContext.current();
    personaService.delete(principal, id);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "copy-in 生成独立 Agent")
  @PostMapping("/{id}/instantiate")
  public ApiResponse<PersonaInstantiationView> instantiate(
      @PathVariable String id, @RequestBody(required = false) InstantiatePersonaRequest request) {
    Principal principal = PrincipalContext.current();
    personaService.checkWriteAccess(principal);
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    return ApiResponse.ok(
        PersonaInstantiationView.from(
            personaService.instantiate(principal, id, request.toDomain())));
  }

  private static PersonaSource parseSource(String source) {
    if (source == null) {
      return null;
    }
    String normalized = source.trim();
    if (normalized.isBlank() || equalsIgnoreCase(normalized, SOURCE_ALL)) {
      return null;
    }
    if (equalsIgnoreCase(normalized, SOURCE_BUILTIN)) {
      return PersonaSource.BUILTIN;
    }
    if (equalsIgnoreCase(normalized, SOURCE_CUSTOM)) {
      return PersonaSource.CUSTOM;
    }
    throw new IllegalArgumentException("source 只允许 all、builtin 或 custom");
  }

  private static boolean equalsIgnoreCase(String left, String right) {
    return left.length() == right.length() && left.regionMatches(true, 0, right, 0, right.length());
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
