package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.filechange.CommitProtectionLevel;
import com.sableos.core.filechange.FileChangeAttribution;
import com.sableos.core.filechange.FileChangePreview;
import com.sableos.core.filechange.FileChangePreviewItem;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileRollbackService;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.RollbackItemOutcome;
import com.sableos.core.filechange.RollbackItemResult;
import com.sableos.core.filechange.RollbackReport;
import com.sableos.core.filechange.RollbackStatus;
import com.sableos.core.filechange.UncoveredChangeNotice;
import com.sableos.core.run.RunNotFoundException;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 025 / TC-025-03：按运行的文件变更查询、只读预览与回退端点的 HTTP 契约（5 字段信封、401 / 403 / 404）。 */
class FileChangeApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String RUN_ID = "run-025";
  private static final String SESSION_ID = "web:lead:agent";
  private static final String REAL_PATH = "/tmp/sableos/a.txt";
  private static final String PRE_HASH = "a".repeat(64);
  private static final String POST_HASH = "b".repeat(64);
  private static final String DIFF_SHA = "c".repeat(64);
  private static final Principal OWNER =
      new Principal("lead", PrincipalType.USER, Set.of(), Set.of());

  private FileRollbackService rollbackService;
  private AccessAuthorizer accessAuthorizer;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    rollbackService = mock(FileRollbackService.class);
    accessAuthorizer = mock(AccessAuthorizer.class);
    when(accessAuthorizer.requireAuthenticated(any())).thenReturn(OWNER);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new FileChangeApiController(rollbackService, accessAuthorizer))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  private static FileChangeRecord record(String changeId, int changeSeq) {
    return new FileChangeRecord(
        changeId,
        RUN_ID,
        SESSION_ID,
        "ws-task-a",
        "call-1",
        "write_file",
        FileOperationType.WRITE,
        FileChangeAttribution.CONFIRMED,
        changeSeq,
        REAL_PATH,
        REAL_PATH,
        new FileVersion(REAL_PATH, true, PRE_HASH, 12L, NOW, "key-pre"),
        new FileVersion(REAL_PATH, true, POST_HASH, 20L, NOW, "key-post"),
        DIFF_SHA,
        "--- a.txt",
        "interaction-1",
        "artifact-1",
        "/tmp/sableos/snapshots/chg_1.snap",
        CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
        RollbackStatus.ACTIVE,
        null,
        null,
        null,
        null,
        null,
        "trace-1",
        NOW,
        NOW);
  }

  @Test
  @DisplayName("列出：200 + 固定 5 字段信封 + 变更明细（版本、diff 指纹、保护级别与回退状态）")
  void listReturnsChanges() throws Exception {
    when(rollbackService.listChanges(eq(RUN_ID), any()))
        .thenReturn(List.of(record("chg_1", 1), record("chg_2", 2)));

    mvc.perform(get("/api/v1/runs/{runId}/file-changes", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(Matchers.nullValue()))
        .andExpect(content().string(Matchers.containsString("\"traceId\"")))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data[0].changeId").value("chg_1"))
        .andExpect(jsonPath("$.data[0].changeSeq").value(1))
        .andExpect(jsonPath("$.data[0].operationType").value("WRITE"))
        .andExpect(jsonPath("$.data[0].attribution").value("CONFIRMED"))
        .andExpect(jsonPath("$.data[0].preVersionHash").value(PRE_HASH))
        .andExpect(jsonPath("$.data[0].postVersionHash").value(POST_HASH))
        .andExpect(jsonPath("$.data[0].diffSha256").value(DIFF_SHA))
        .andExpect(jsonPath("$.data[0].protectionLevel").value("FULL_LOCAL_COOPERATIVE"))
        .andExpect(jsonPath("$.data[0].rollbackStatus").value("ACTIVE"));
  }

  @Test
  @DisplayName("预览：只读，200 返回逐条可回退判定与 Shell 未覆盖提示")
  void previewReturnsEligibilityAndUncoveredNotices() throws Exception {
    FileChangePreview preview =
        new FileChangePreview(
            RUN_ID,
            SESSION_ID,
            List.of(
                new FileChangePreviewItem(record("chg_1", 1), true, POST_HASH, true, null),
                new FileChangePreviewItem(
                    record("chg_2", 2), false, "d".repeat(64), false, "FILE_MODIFIED_EXTERNALLY")),
            List.of(
                new UncoveredChangeNotice(
                    "SHELL_TOOL", "call-9", "含未经确认的改动", FileChangeAttribution.UNCONFIRMED)),
            1,
            1,
            1);
    when(rollbackService.preview(eq(RUN_ID), any())).thenReturn(preview);

    mvc.perform(get("/api/v1/runs/{runId}/file-changes/preview", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.runId").value(RUN_ID))
        .andExpect(jsonPath("$.data.confirmedChanges.length()").value(2))
        .andExpect(jsonPath("$.data.confirmedChanges[0].rollbackEligible").value(true))
        .andExpect(jsonPath("$.data.confirmedChanges[1].rollbackEligible").value(false))
        .andExpect(
            jsonPath("$.data.confirmedChanges[1].ineligibleReason")
                .value("FILE_MODIFIED_EXTERNALLY"))
        .andExpect(jsonPath("$.data.uncoveredNotices[0].source").value("SHELL_TOOL"))
        .andExpect(jsonPath("$.data.uncoveredNotices[0].attribution").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.data.rollbackableCount").value(1))
        .andExpect(jsonPath("$.data.conflictedCount").value(1))
        .andExpect(jsonPath("$.data.uncoveredCount").value(1));
  }

  @Test
  @DisplayName("回退：200 返回逐条结果报告；请求体 changeIds 原样下传，缺省体按全部处理")
  void rollbackReturnsReportAndForwardsChangeIds() throws Exception {
    RollbackReport report =
        new RollbackReport(
            RUN_ID,
            "trace-rb",
            "lead",
            NOW,
            List.of(
                new RollbackItemResult(
                    "chg_1",
                    REAL_PATH,
                    RollbackItemOutcome.ROLLED_BACK,
                    POST_HASH,
                    POST_HASH,
                    PRE_HASH,
                    null),
                new RollbackItemResult(
                    "chg_2",
                    REAL_PATH,
                    RollbackItemOutcome.CONFLICT_PRESERVED,
                    POST_HASH,
                    "d".repeat(64),
                    null,
                    "用户改动保留")),
            List.of(),
            1,
            1,
            0,
            0);
    when(rollbackService.rollback(eq(RUN_ID), anyList(), any())).thenReturn(report);

    mvc.perform(
            post("/api/v1/runs/{runId}/file-changes/rollback", RUN_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changeIds\":[\"chg_2\",\"chg_1\"]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.rollbackTraceId").value("trace-rb"))
        .andExpect(jsonPath("$.data.operatorPrincipalId").value("lead"))
        .andExpect(jsonPath("$.data.results.length()").value(2))
        .andExpect(jsonPath("$.data.results[0].outcome").value("ROLLED_BACK"))
        .andExpect(jsonPath("$.data.results[1].outcome").value("CONFLICT_PRESERVED"))
        .andExpect(jsonPath("$.data.restoredCount").value(1))
        .andExpect(jsonPath("$.data.conflictCount").value(1));

    ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
    verify(rollbackService).rollback(eq(RUN_ID), captor.capture(), any());
    assertThat(captor.getValue()).containsExactly("chg_2", "chg_1");

    mvc.perform(post("/api/v1/runs/{runId}/file-changes/rollback", RUN_ID))
        .andExpect(status().isOk());
    verify(rollbackService).rollback(eq(RUN_ID), eq(List.of()), any());
  }

  @Test
  @DisplayName("缺身份 401——错误信封仍为 5 字段")
  void unauthenticatedReturns401() throws Exception {
    doThrow(new UnauthenticatedException("Authentication required"))
        .when(accessAuthorizer)
        .requireAuthenticated(any());

    mvc.perform(get("/api/v1/runs/{runId}/file-changes", RUN_ID))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(401))
        .andExpect(content().string(Matchers.containsString("\"traceId\"")));
  }

  @Test
  @DisplayName("越权 403——非运行发起人不得读取他人运行的变更")
  void forbiddenReturns403() throws Exception {
    when(rollbackService.listChanges(eq(RUN_ID), any()))
        .thenThrow(new ForbiddenException("Access denied"));

    mvc.perform(get("/api/v1/runs/{runId}/file-changes", RUN_ID))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
  }

  @Test
  @DisplayName("运行不存在 404——预览与回退同样按 runId 定位")
  void unknownRunReturns404() throws Exception {
    when(rollbackService.preview(eq(RUN_ID), any())).thenThrow(new RunNotFoundException(RUN_ID));
    when(rollbackService.rollback(eq(RUN_ID), anyList(), any()))
        .thenThrow(new RunNotFoundException(RUN_ID));

    mvc.perform(get("/api/v1/runs/{runId}/file-changes/preview", RUN_ID))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.data").value(Matchers.nullValue()));
    mvc.perform(post("/api/v1/runs/{runId}/file-changes/rollback", RUN_ID))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }
}
