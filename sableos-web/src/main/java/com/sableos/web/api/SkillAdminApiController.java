package com.sableos.web.api;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.skill.SkillBindingImpact;
import com.sableos.core.skill.SkillDistributionService;
import com.sableos.core.skill.SkillImportResult;
import com.sableos.core.skill.SkillPackageDetail;
import com.sableos.web.api.dto.SkillBindingImpactResponse;
import com.sableos.web.api.dto.SkillDetailResponse;
import com.sableos.web.api.dto.SkillImportJsonRequest;
import com.sableos.web.api.dto.SkillImportResponse;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Skill 分发管理门面（028）。
 *
 * <p>薄门面：只做请求解析与 DTO 映射；018 管理员鉴权（401 / 403）、校验（400）、重复版本与有引用删除（409） 全部由 {@link
 * SkillDistributionService} 保证，响应固定 5 字段 {@link ApiResponse} 信封。
 */
@RestController
@RequestMapping("/api/v1/skills")
@Tag(name = "Skills", description = "Skill 包导入、版本与绑定影响（028）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 "
            + "AccessAuthorizer.requireAdmin（401 / 403），暴露面另由部署方式兜底。")
public class SkillAdminApiController {

  private final SkillDistributionService distributionService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：SkillDistributionService 是注入的协作者引用，本类不返回它也不暴露其内部集合；"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public SkillAdminApiController(SkillDistributionService distributionService) {
    this.distributionService = distributionService;
  }

  /** 列出全部已登记生效的 Skill 及绑定影响。 */
  @Operation(summary = "列出 Skill")
  @GetMapping
  public ApiResponse<List<SkillDetailResponse>> list() {
    Principal principal = PrincipalContext.current();
    return ApiResponse.ok(
        distributionService.listSkills(principal).stream().map(SkillDetailResponse::from).toList());
  }

  /** 导入 / 升级 Skill 包：支持 zip 上传与 JSON 文件映射两种形态。 */
  @Operation(summary = "导入 Skill 包")
  @PostMapping(value = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ApiResponse<SkillImportResponse> importJson(@RequestBody SkillImportJsonRequest request) {
    // 契约：入口首行鉴权——未认证 / 非管理员不得因请求体问题先拿到 400。
    Principal principal = PrincipalContext.current();
    distributionService.requireAdmin(principal);
    if (request == null || request.files() == null || request.files().isEmpty()) {
      throw new IllegalArgumentException("files 不能为空");
    }
    Map<String, byte[]> files = new LinkedHashMap<>();
    for (Map.Entry<String, String> entry : request.files().entrySet()) {
      files.put(
          entry.getKey(),
          entry.getValue() == null
              ? new byte[0]
              : entry.getValue().getBytes(StandardCharsets.UTF_8));
    }
    SkillImportResult result =
        distributionService.importFiles(
            principal, request.name(), request.version(), request.sourceRef(), files);
    return ApiResponse.ok(SkillImportResponse.from(result));
  }

  /** 导入 zip 包（multipart）。 */
  @Operation(summary = "上传 zip 导入 Skill 包")
  @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<SkillImportResponse> importZip(
      @RequestPart(value = "file", required = false) MultipartFile file,
      @RequestParam(value = "version", required = false) String version,
      @RequestParam(value = "sourceRef", required = false) String sourceRef,
      @RequestParam(value = "name", required = false) String name) {
    // 同 importJson：先鉴权，再看请求参数。
    Principal principal = PrincipalContext.current();
    distributionService.requireAdmin(principal);
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("file 不能为空");
    }
    if (version == null || version.isBlank()) {
      throw new IllegalArgumentException("version 不能为空");
    }
    try (InputStream in = file.getInputStream()) {
      SkillImportResult result =
          distributionService.importZip(principal, name, version, sourceRef, in);
      return ApiResponse.ok(SkillImportResponse.from(result));
    } catch (IOException ioError) {
      throw new IllegalStateException("读取上传文件失败", ioError);
    }
  }

  /** 单个 Skill 详情（生效版本 + 历史 + 绑定影响）。 */
  @Operation(summary = "查看 Skill 详情")
  @GetMapping("/{name}")
  public ApiResponse<SkillDetailResponse> get(@PathVariable String name) {
    Principal principal = PrincipalContext.current();
    SkillPackageDetail detail =
        distributionService
            .getSkill(principal, name)
            .orElseThrow(() -> new ResourceNotFoundException("Skill 不存在"));
    return ApiResponse.ok(SkillDetailResponse.from(detail));
  }

  /** 实时扫描相对软链接，返回绑定与断链影响。 */
  @Operation(summary = "查看 Skill 绑定影响")
  @GetMapping("/{name}/bindings")
  public ApiResponse<SkillBindingImpactResponse> bindings(@PathVariable String name) {
    Principal principal = PrincipalContext.current();
    SkillBindingImpact impact = distributionService.inspectBindings(principal, name);
    return ApiResponse.ok(SkillBindingImpactResponse.from(impact));
  }

  /** 删除零引用的 Skill；存在绑定时 409 并列出影响 Agent。 */
  @Operation(summary = "删除 Skill")
  @DeleteMapping("/{name}")
  public ApiResponse<Void> delete(@PathVariable String name) {
    Principal principal = PrincipalContext.current();
    distributionService.deleteSkill(principal, name);
    return ApiResponse.ok(null);
  }
}
