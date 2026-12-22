package com.sableos.web.api;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseStatus;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 063 T017：固定 5 字段信封、CRUD、上传、409 删除保护与领域错误映射。 */
class KnowledgeApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-22T00:00:00Z");
  private static final Principal ADMIN =
      new Principal("admin", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());

  private KnowledgeBackend backend;
  private KnowledgeBindingService bindings;
  private AccessAuthorizer authorizer;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    backend = mock(KnowledgeBackend.class);
    bindings = mock(KnowledgeBindingService.class);
    authorizer = mock(AccessAuthorizer.class);
    when(authorizer.requireAuthenticated(any())).thenReturn(ADMIN);
    when(authorizer.requireAdmin(any())).thenReturn(ADMIN);
    mvc =
        MockMvcBuilders.standaloneSetup(new KnowledgeApiController(backend, bindings, authorizer))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("列表返回 5 字段信封、容量与 ACTIVE 索引代")
  void listUsesEnvelopeAndCapacity() throws Exception {
    KnowledgeBase base = base("kb_eng", "eng-kb");
    when(backend.list()).thenReturn(List.of(base));
    when(backend.documents("kb_eng")).thenReturn(List.of(document("doc-1", 128L)));
    when(backend.activeGeneration("kb_eng"))
        .thenReturn(
            Optional.of(
                new KnowledgeGeneration(
                    "kgen_1",
                    "kb_eng",
                    1,
                    KnowledgeGenerationStatus.ACTIVE,
                    4,
                    1,
                    3,
                    null,
                    NOW,
                    NOW)));

    mvc.perform(get("/api/v1/knowledge-bases"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.data[0].id").value("kb_eng"))
        .andExpect(jsonPath("$.data[0].documentCount").value(1))
        .andExpect(jsonPath("$.data[0].totalBytes").value(128))
        .andExpect(jsonPath("$.data[0].chunkCount").value(3))
        .andExpect(jsonPath("$.data[0].generationStatus").value("ACTIVE"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").isEmpty());
    verify(authorizer).requireAuthenticated(any());
  }

  @Test
  @DisplayName("创建解析结构化请求并要求管理员")
  void createParsesRequestAndRequiresAdmin() throws Exception {
    when(backend.create(any(KnowledgeCreateRequest.class))).thenReturn(base("kb_new", "new-kb"));
    when(backend.documents("kb_new")).thenReturn(List.of());
    when(backend.activeGeneration("kb_new")).thenReturn(Optional.empty());

    mvc.perform(
            post("/api/v1/knowledge-bases")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"id\":\"kb_new\",\"name\":\"new-kb\",\"description\":\"docs\","
                        + "\"chunkSize\":400,\"chunkOverlap\":40}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value("kb_new"))
        .andExpect(jsonPath("$.data.name").value("new-kb"));
    verify(authorizer).requireAdmin(any());
  }

  @Test
  @DisplayName("multipart 上传交给字节摄取并返回去重字段")
  void uploadUsesMultipartBytes() throws Exception {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(backend.ingestBytes(
            "kb_eng", "guide.md", "# Guide".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        .thenReturn(
            new KnowledgeIngestResult(
                "kb_eng", "doc-1", "sha", false, "kgen_2", KnowledgeGenerationStatus.BUILDING, 2));
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "guide.md", MediaType.TEXT_MARKDOWN_VALUE, "# Guide".getBytes());

    mvc.perform(multipart("/api/v1/knowledge-bases/kb_eng/documents").file(file))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.documentId").value("doc-1"))
        .andExpect(jsonPath("$.data.deduplicated").value(false))
        .andExpect(jsonPath("$.data.generationStatus").value("BUILDING"));
  }

  @Test
  @DisplayName("被 Agent 引用时删除返回 409 KNOWLEDGE_BASE_IN_USE 与 boundAgents")
  void deleteInUseReturns409WithBoundAgents() throws Exception {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(bindings.boundAgents("kb_eng")).thenReturn(List.of("eng-agent", "review-agent"));

    mvc.perform(delete("/api/v1/knowledge-bases/kb_eng"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.message").value(containsString("KNOWLEDGE_BASE_IN_USE")))
        .andExpect(jsonPath("$.data.errorCode").value("KNOWLEDGE_BASE_IN_USE"))
        .andExpect(jsonPath("$.data.boundAgents[0]").value("eng-agent"))
        .andExpect(jsonPath("$.data.boundAgents[1]").value("review-agent"));
    verify(backend, never()).delete("kb_eng");
  }

  @Test
  @DisplayName("未引用时删除成功")
  void deleteUnusedSucceeds() throws Exception {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(bindings.boundAgents("kb_eng")).thenReturn(List.of());

    mvc.perform(delete("/api/v1/knowledge-bases/kb_eng"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").doesNotExist());
    verify(backend).delete("kb_eng");
  }

  @Test
  @DisplayName("删除文档的索引构建失败返回非 200，不伪装成功")
  void deleteDocumentBuildFailureReturnsConflict() throws Exception {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(backend.deleteDocument("kb_eng", "doc-1"))
        .thenThrow(new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代激活失败", true));

    mvc.perform(delete("/api/v1/knowledge-bases/kb_eng/documents/doc-1"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.message").value(containsString("INDEX_BUILD_FAILED")));
  }

  @Test
  @DisplayName("领域错误映射：不存在 404、名称冲突 409、文档拒绝 400")
  void mapsKnowledgeErrors() throws Exception {
    when(backend.find("ghost")).thenReturn(Optional.empty());
    mvc.perform(get("/api/v1/knowledge-bases/ghost"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value(containsString("KNOWLEDGE_BASE_NOT_FOUND")));

    when(backend.create(any(KnowledgeCreateRequest.class)))
        .thenThrow(
            new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT, "知识库名称已存在"));
    mvc.perform(
            post("/api/v1/knowledge-bases")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"duplicate\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value(containsString("NAME_CONFLICT")));

    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(backend.ingestBytes(any(), any(), any()))
        .thenThrow(new KnowledgeException(KnowledgeErrorCode.UNSUPPORTED_DOCUMENT_TYPE, "不支持的类型"));
    MockMultipartFile file =
        new MockMultipartFile("file", "bad.exe", "application/octet-stream", new byte[] {1});
    mvc.perform(multipart("/api/v1/knowledge-bases/kb_eng/documents").file(file))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(containsString("UNSUPPORTED_DOCUMENT_TYPE")));
  }

  private static KnowledgeBase base(String id, String name) {
    return new KnowledgeBase(
        id,
        name,
        "docs",
        null,
        null,
        null,
        800,
        120,
        "kgen_1",
        KnowledgeBaseStatus.READY,
        NOW,
        NOW);
  }

  private static KnowledgeDocument document(String id, long bytes) {
    return new KnowledgeDocument(
        id,
        "kb_eng",
        "guide.md",
        "Guide",
        "text/markdown",
        "sha",
        bytes,
        KnowledgeDocumentStatus.INDEXED,
        null,
        NOW,
        NOW);
  }
}
