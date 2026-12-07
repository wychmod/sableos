package com.sableos.web.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryBackendUnavailableException;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateConflictException;
import com.sableos.core.memory.MemoryCandidateNotFoundException;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryEntryNotFoundException;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 027：记忆管理 6 端点的 HTTP 契约（5 字段信封、401 / 403 / 404 / 409 / 503）。 */
class MemoryAdminApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of("alpha"));

  private MemoryConfirmationService confirmationService;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    confirmationService = mock(MemoryConfirmationService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(new MemoryAdminApiController(confirmationService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("候选列表返回 5 字段信封与候选视图")
  void listCandidates_envelope() throws Exception {
    when(confirmationService.listVisibleCandidates(any(), eq("alpha"), isNull(), anyInt()))
        .thenReturn(List.of(candidate()));

    mvc.perform(get("/api/v1/agents/alpha/memory/candidates"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").hasJsonPath())
        .andExpect(jsonPath("$.data[0].id").value("mc_1"))
        .andExpect(jsonPath("$.data[0].status").value("PENDING"))
        .andExpect(jsonPath("$.data[0].category").value("CONVENTION"));
  }

  @Test
  @DisplayName("缺少 scope 批准返回 400")
  void approveMissingScope_badRequest() throws Exception {
    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/mc_1/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"编辑后\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("批准成功返回 APPROVED")
  void approve_ok() throws Exception {
    when(confirmationService.approve(any(), any())).thenReturn(approvedCandidate());

    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/mc_1/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"CORE\",\"content\":\"编辑后的事实\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("APPROVED"))
        .andExpect(jsonPath("$.data.targetScope").value("CORE"));
  }

  @Test
  @DisplayName("候选不存在返回 404")
  void approveNotFound_404() throws Exception {
    when(confirmationService.approve(any(), any()))
        .thenThrow(new MemoryCandidateNotFoundException());

    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/missing/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"CORE\"}"))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("状态冲突返回 409")
  void approveConflict_409() throws Exception {
    when(confirmationService.approve(any(), any()))
        .thenThrow(new MemoryCandidateConflictException("CANDIDATE_EXPIRED", "候选已过期，不能写入"));

    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/mc_1/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"CORE\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value("候选已过期，不能写入"));
  }

  @Test
  @DisplayName("提交前后端不可达返回 503")
  void approveBackendUnavailable_503() throws Exception {
    when(confirmationService.approve(any(), any()))
        .thenThrow(new MemoryBackendUnavailableException("后端不可达", null));

    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/mc_1/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"CORE\"}"))
        .andExpect(status().isServiceUnavailable());
  }

  @Test
  @DisplayName("未认证返回 401")
  void unauthenticated_401() throws Exception {
    when(confirmationService.listVisibleCandidates(any(), any(), any(), anyInt()))
        .thenThrow(new UnauthenticatedException("Authentication required"));

    mvc.perform(get("/api/v1/agents/alpha/memory/candidates")).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("越权返回 403")
  void forbidden_403() throws Exception {
    when(confirmationService.listVisibleCandidates(any(), any(), any(), anyInt()))
        .thenThrow(new ForbiddenException("Access denied"));

    mvc.perform(get("/api/v1/agents/alpha/memory/candidates")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("越权作废条目返回 404（不泄露存在性）")
  void invalidateNotFound_404() throws Exception {
    org.mockito.Mockito.doThrow(new MemoryEntryNotFoundException())
        .when(confirmationService)
        .invalidateEntry(any(), any(), any());

    mvc.perform(delete("/api/v1/agents/alpha/memory/entries/101")).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("授权写入返回条目视图")
  void createEntry_ok() throws Exception {
    when(confirmationService.createEntry(any(), any()))
        .thenReturn(
            new MemoryEntryRecord(
                "101",
                "alpha",
                MemoryFactScope.ARCHIVAL,
                "默认发布窗口为每周四",
                NOW,
                new MemoryFactMetadata(
                    null,
                    null,
                    null,
                    null,
                    MemoryCategory.CONVENTION,
                    null,
                    "admin-1",
                    NOW,
                    null,
                    null),
                null));

    mvc.perform(
            post("/api/v1/agents/alpha/memory/entries")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"ARCHIVAL\",\"content\":\"默认发布窗口为每周四\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.entryId").value("101"))
        .andExpect(jsonPath("$.data.scope").value("ARCHIVAL"))
        .andExpect(jsonPath("$.data.expired").value(false));
  }

  @Test
  @DisplayName("列出记忆条目：认证后返回条目视图，默认排除已作废")
  void listEntries_ok() throws Exception {
    when(confirmationService.listEntries(any(), eq("alpha"), eq(false)))
        .thenReturn(List.of(entry("101", false), entry("102", false)));

    mvc.perform(get("/api/v1/agents/alpha/memory/entries"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data[0].entryId").value("101"))
        .andExpect(jsonPath("$.data[0].scope").value("ARCHIVAL"))
        .andExpect(jsonPath("$.data[0].expired").value(false));
  }

  @Test
  @DisplayName("列出记忆条目：includeInvalidated=true 透传到服务层")
  void listEntriesIncludeInvalidated() throws Exception {
    when(confirmationService.listEntries(any(), eq("alpha"), eq(true)))
        .thenReturn(List.of(entry("101", true)));

    mvc.perform(get("/api/v1/agents/alpha/memory/entries").param("includeInvalidated", "true"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(1));
  }

  @Test
  @DisplayName("列出记忆条目：未认证 401")
  void listEntriesUnauthenticated_401() throws Exception {
    when(confirmationService.listEntries(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
        .thenThrow(new UnauthenticatedException("Authentication required"));

    mvc.perform(get("/api/v1/agents/alpha/memory/entries")).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("列出记忆条目：非管理员 403")
  void listEntriesForbidden_403() throws Exception {
    when(confirmationService.listEntries(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
        .thenThrow(new ForbiddenException("Access denied"));

    mvc.perform(get("/api/v1/agents/alpha/memory/entries")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("拒绝候选返回 REJECTED")
  void reject_ok() throws Exception {
    when(confirmationService.reject(any(), any()))
        .thenReturn(
            new MemoryCandidate(
                "mc_1",
                "alpha",
                "run-1",
                "web:u1:alpha",
                "u1",
                "protected",
                null,
                null,
                "一次性请求",
                null,
                MemoryCategory.FACT,
                MemoryFactScope.ARCHIVAL,
                null,
                "fp",
                null,
                CandidateStatus.REJECTED,
                CandidateWriteStage.NONE,
                null,
                false,
                "不保留",
                0,
                null,
                null,
                "admin-1",
                NOW,
                NOW,
                NOW));

    mvc.perform(
            post("/api/v1/agents/alpha/memory/candidates/mc_1/reject")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"不保留\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("REJECTED"));
  }

  @Test
  @DisplayName("对账端点返回收敛后的候选")
  void reconcile_ok() throws Exception {
    when(confirmationService.reconcile(any(), eq("alpha"), eq("mc_1")))
        .thenReturn(approvedCandidate());

    mvc.perform(post("/api/v1/agents/alpha/memory/candidates/mc_1/reconcile"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("APPROVED"));
  }

  private static MemoryEntryRecord entry(String entryId, boolean invalidated) {
    return new MemoryEntryRecord(
        entryId,
        "alpha",
        MemoryFactScope.ARCHIVAL,
        "默认发布窗口为每周四",
        NOW,
        new MemoryFactMetadata(
            null,
            null,
            null,
            null,
            MemoryCategory.CONVENTION,
            null,
            null,
            null,
            invalidated ? NOW : null,
            invalidated ? "admin-1" : null),
        null);
  }

  private static MemoryCandidate candidate() {
    return new MemoryCandidate(
        "mc_1",
        "alpha",
        "run-1",
        "web:u1:alpha",
        "u1",
        "protected",
        42L,
        "trace-1",
        "项目要求所有并发锁使用 ReentrantLock",
        null,
        MemoryCategory.CONVENTION,
        MemoryFactScope.CORE,
        null,
        "fp",
        null,
        CandidateStatus.PENDING,
        CandidateWriteStage.NONE,
        null,
        false,
        null,
        0,
        null,
        null,
        null,
        null,
        NOW,
        NOW);
  }

  private static MemoryCandidate approvedCandidate() {
    MemoryCandidate base = candidate();
    return new MemoryCandidate(
        base.id(),
        base.profileName(),
        base.sourceRunId(),
        base.sourceSessionId(),
        base.sourceOwnerPrincipalId(),
        base.sourceVisibility(),
        base.extractionLlmCallId(),
        base.extractionTraceId(),
        base.factSummary(),
        "编辑后的事实",
        base.category(),
        base.suggestedScope(),
        MemoryFactScope.CORE,
        base.factFingerprint(),
        "cid",
        CandidateStatus.APPROVED,
        CandidateWriteStage.CONFIRMED,
        "101",
        false,
        null,
        1,
        null,
        null,
        "admin-1",
        NOW,
        NOW,
        NOW);
  }
}
