package com.sableos.web.api;

import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseInUseException;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.KnowledgeBaseRequest;
import com.sableos.web.api.dto.KnowledgeBaseView;
import com.sableos.web.api.dto.KnowledgeDocumentView;
import com.sableos.web.api.dto.KnowledgeGenerationView;
import com.sableos.web.api.dto.KnowledgeIngestView;
import com.sableos.web.api.dto.KnowledgeSearchView;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 知识库管理门面（063）：CRUD、文档摄取、重建、索引代、调试检索与删除保护。 */
@RestController
@RequestMapping("/api/v1/knowledge-bases")
@Tag(name = "Knowledge", description = "知识库摄取、双缓冲索引、调试检索与管理（063）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 018 AccessAuthorizer：读取要求已认证，写操作要求管理员；" + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class KnowledgeApiController {

  private final KnowledgeBackend backend;
  private final KnowledgeBindingService bindings;
  private final AccessAuthorizer authorizer;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：KnowledgeBackend / KnowledgeBindingService / AccessAuthorizer 都是注入的共享协作者，"
              + "本类不返回也不修改其内部集合；撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public KnowledgeApiController(
      KnowledgeBackend backend, KnowledgeBindingService bindings, AccessAuthorizer authorizer) {
    this.backend = backend;
    this.bindings = bindings;
    this.authorizer = authorizer;
  }

  @Operation(summary = "列出知识库")
  @GetMapping
  public ApiResponse<List<KnowledgeBaseView>> list() {
    requireRead();
    return ApiResponse.ok(backend.list().stream().map(this::view).toList());
  }

  @Operation(summary = "创建知识库")
  @PostMapping
  public ApiResponse<KnowledgeBaseView> create(
      @RequestBody(required = false) KnowledgeBaseRequest request) {
    requireWrite();
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    return ApiResponse.ok(view(backend.create(request.toCreateRequest(null))));
  }

  @Operation(summary = "读取知识库详情")
  @GetMapping("/{kbId}")
  public ApiResponse<KnowledgeBaseView> get(@PathVariable String kbId) {
    requireRead();
    return ApiResponse.ok(view(requireBase(kbId)));
  }

  @Operation(summary = "更新知识库元数据")
  @PutMapping("/{kbId}")
  public ApiResponse<KnowledgeBaseView> update(
      @PathVariable String kbId, @RequestBody(required = false) KnowledgeBaseRequest request) {
    requireWrite();
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    if (request.id() != null && !request.id().isBlank() && !request.id().trim().equals(kbId)) {
      throw new IllegalArgumentException("路径与请求体中的 id 不一致");
    }
    return ApiResponse.ok(view(backend.update(kbId, request.toCreateRequest(kbId))));
  }

  @Operation(summary = "删除知识库；仍被 Agent 绑定时返回 409")
  @DeleteMapping("/{kbId}")
  public ApiResponse<Void> delete(@PathVariable String kbId) {
    requireWrite();
    requireBase(kbId);
    List<String> boundAgents = bindings.boundAgents(kbId).stream().sorted().toList();
    if (!boundAgents.isEmpty()) {
      throw new KnowledgeBaseInUseException(kbId, boundAgents);
    }
    backend.delete(kbId);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "列出知识库文档")
  @GetMapping("/{kbId}/documents")
  public ApiResponse<List<KnowledgeDocumentView>> documents(@PathVariable String kbId) {
    requireRead();
    return ApiResponse.ok(
        backend.documents(kbId).stream().map(KnowledgeDocumentView::from).toList());
  }

  @Operation(summary = "上传文档（multipart）")
  @PostMapping(value = "/{kbId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<KnowledgeIngestView> upload(
      @PathVariable String kbId,
      @RequestPart(value = "file", required = false) MultipartFile file) {
    requireWrite();
    requireBase(kbId);
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("file 不能为空");
    }
    try {
      return ApiResponse.ok(
          KnowledgeIngestView.from(
              backend.ingestBytes(kbId, file.getOriginalFilename(), file.getBytes())));
    } catch (IOException error) {
      throw new IllegalStateException("读取上传文件失败", error);
    }
  }

  @Operation(summary = "删除文档并切换索引代")
  @DeleteMapping("/{kbId}/documents/{documentId}")
  public ApiResponse<Void> deleteDocument(
      @PathVariable String kbId, @PathVariable String documentId) {
    requireWrite();
    requireBase(kbId);
    backend.deleteDocument(kbId, documentId);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "重建索引")
  @PostMapping("/{kbId}/rebuild")
  public ApiResponse<KnowledgeGenerationView> rebuild(@PathVariable String kbId) {
    requireWrite();
    return ApiResponse.ok(KnowledgeGenerationView.from(backend.rebuild(kbId)));
  }

  @Operation(summary = "列出索引代")
  @GetMapping("/{kbId}/generations")
  public ApiResponse<List<KnowledgeGenerationView>> generations(@PathVariable String kbId) {
    requireRead();
    return ApiResponse.ok(
        backend.generations(kbId).stream().map(KnowledgeGenerationView::from).toList());
  }

  @Operation(summary = "调试检索")
  @PostMapping("/{kbId}/search")
  public ApiResponse<KnowledgeSearchView> search(
      @PathVariable String kbId,
      @RequestBody(required = false) com.sableos.web.api.dto.KnowledgeSearchRequest request) {
    requireRead();
    requireBase(kbId);
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    return ApiResponse.ok(
        KnowledgeSearchView.from(
            backend.search(new KnowledgeSearchRequest(kbId, request.query(), request.topK()))));
  }

  private KnowledgeBaseView view(KnowledgeBase base) {
    List<KnowledgeDocument> documents = backend.documents(base.id());
    KnowledgeGeneration generation = backend.activeGeneration(base.id()).orElse(null);
    return KnowledgeBaseView.from(base, documents, generation);
  }

  private KnowledgeBase requireBase(String kbId) {
    Optional<KnowledgeBase> base = backend.find(kbId);
    if (base.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId);
    }
    return base.get();
  }

  private void requireRead() {
    Principal principal = PrincipalContext.current();
    authorizer.requireAuthenticated(principal);
  }

  private void requireWrite() {
    Principal principal = PrincipalContext.current();
    authorizer.requireAdmin(principal);
  }
}
