package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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

import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.filechange.WorkspaceCleanupBlockedException;
import com.sableos.core.filechange.WorkspaceCleanupResult;
import com.sableos.core.filechange.WorkspaceConflictException;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.web.GlobalExceptionHandler;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 025 / TC-025-04：任务隔离工作区三端点的 HTTP 契约（5 字段信封、401 / 403 / 404 / 409 与阻断明细）。 */
class TaskWorkspaceApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String WORKSPACE_ID = "ws-task-a";

  /**
   * 夹具路径的唯一来源。
   *
   * <p><b>为什么用 {@link Path#of(String)} 归一化后断言</b>：响应里的路径由 {@code TaskWorkspaceApiController.toView}
   * 取 {@code Path.toString()} 得到，而 Windows 上 {@code Path.of("/tmp/x")} 的 {@code toString()} 是
   * {@code \tmp\x}。期望值走同一归一化即可在 Linux / Windows 上表达同一语义，且仍是精确相等断言， 不放宽成 {@code contains}。
   */
  private static final String ROOT_PATH = "/tmp/sableos/ws-task-a";

  private static final String SOURCE_REPO_PATH = "/tmp/sableos/repo";

  private static final Principal OWNER =
      new Principal("lead", PrincipalType.USER, Set.of(), Set.of());

  private TaskWorkspaceService workspaceService;
  private AccessAuthorizer accessAuthorizer;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    workspaceService = mock(TaskWorkspaceService.class);
    accessAuthorizer = mock(AccessAuthorizer.class);
    when(accessAuthorizer.requireAuthenticated(any())).thenReturn(OWNER);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new TaskWorkspaceApiController(workspaceService, accessAuthorizer))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  private static TaskWorkspace workspace(TaskWorkspaceType type) {
    return new TaskWorkspace(
        WORKSPACE_ID,
        "wo-1",
        "run-025",
        "web:lead:agent",
        "lead",
        type,
        Path.of(ROOT_PATH),
        type == TaskWorkspaceType.GIT_WORKTREE ? Path.of(SOURCE_REPO_PATH) : null,
        type == TaskWorkspaceType.GIT_WORKTREE ? "HEAD" : null,
        type == TaskWorkspaceType.GIT_WORKTREE ? "sableos/task-ws-task-a" : null,
        TaskWorkspaceStatus.ACTIVE,
        null,
        null,
        NOW,
        NOW,
        null);
  }

  @Test
  @DisplayName("创建：200 + 固定 5 字段信封；请求体按命令组装，缺省 type 落 DIRECTORY")
  void createReturnsEnvelopeAndForwardsCommand() throws Exception {
    when(workspaceService.createOrBind(any(), any()))
        .thenReturn(workspace(TaskWorkspaceType.DIRECTORY));

    mvc.perform(
            post("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"workOrderId":"wo-1","runId":"run-025","sessionId":"web:lead:agent"}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(Matchers.nullValue()))
        .andExpect(content().string(Matchers.containsString("\"traceId\"")))
        .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE_ID))
        .andExpect(jsonPath("$.data.type").value("DIRECTORY"))
        .andExpect(jsonPath("$.data.status").value("ACTIVE"))
        .andExpect(jsonPath("$.data.ownerPrincipalId").value("lead"));

    ArgumentCaptor<CreateTaskWorkspaceCommand> captor =
        ArgumentCaptor.forClass(CreateTaskWorkspaceCommand.class);
    verify(workspaceService).createOrBind(captor.capture(), any());
    assertThat(captor.getValue().workspaceId()).isEqualTo(WORKSPACE_ID);
    assertThat(captor.getValue().workOrderId()).isEqualTo("wo-1");
    assertThat(captor.getValue().runId()).isEqualTo("run-025");
    assertThat(captor.getValue().sessionId()).isEqualTo("web:lead:agent");
    assertThat(captor.getValue().requestedType()).isEqualTo(TaskWorkspaceType.DIRECTORY);
  }

  @Test
  @DisplayName("创建：GIT_WORKTREE 透传源仓库与基线；非法 type 直接 400")
  void createForwardsGitWorktreeAndRejectsUnknownType() throws Exception {
    when(workspaceService.createOrBind(any(), any()))
        .thenReturn(workspace(TaskWorkspaceType.GIT_WORKTREE));

    mvc.perform(
            post("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"type":"GIT_WORKTREE","sourceRepoPath":"%s","baseRef":"main"}
                    """
                        .formatted(SOURCE_REPO_PATH)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.type").value("GIT_WORKTREE"))
        .andExpect(jsonPath("$.data.sourceRepoPath").value(Path.of(SOURCE_REPO_PATH).toString()))
        .andExpect(jsonPath("$.data.rootPath").value(Path.of(ROOT_PATH).toString()))
        .andExpect(jsonPath("$.data.branchName").value("sableos/task-ws-task-a"));

    mvc.perform(
            post("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"SNAPSHOT\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("查询：200 返回工作区；不存在 404")
  void getReturnsWorkspaceOrNotFound() throws Exception {
    when(workspaceService.get(eq(WORKSPACE_ID), any()))
        .thenReturn(Optional.of(workspace(TaskWorkspaceType.DIRECTORY)));
    mvc.perform(get("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE_ID))
        .andExpect(jsonPath("$.data.rootPath").value(Path.of(ROOT_PATH).toString()))
        .andExpect(jsonPath("$.data.sourceRepoPath").value(Matchers.nullValue()));

    when(workspaceService.get(eq(WORKSPACE_ID), any())).thenReturn(Optional.empty());
    mvc.perform(get("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }

  @Test
  @DisplayName("清理：200 返回清理结果；force 参数原样下传")
  void cleanupReturnsResultAndForwardsForce() throws Exception {
    when(workspaceService.get(eq(WORKSPACE_ID), any()))
        .thenReturn(Optional.of(workspace(TaskWorkspaceType.DIRECTORY)));
    when(workspaceService.cleanup(eq(WORKSPACE_ID), anyBoolean(), any()))
        .thenReturn(
            new WorkspaceCleanupResult(
                WORKSPACE_ID,
                TaskWorkspaceStatus.CLEANED,
                true,
                List.of(),
                List.of(),
                0,
                "CLEANED"));

    mvc.perform(delete("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("CLEANED"))
        .andExpect(jsonPath("$.data.cleaned").value(true))
        .andExpect(jsonPath("$.data.detail").value("CLEANED"));
    verify(workspaceService).cleanup(eq(WORKSPACE_ID), eq(false), any());

    mvc.perform(
            delete("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID).param("force", "true"))
        .andExpect(status().isOk());
    verify(workspaceService).cleanup(eq(WORKSPACE_ID), eq(true), any());
  }

  @Test
  @DisplayName("清理被阻断：409 且 data 带引用清单 / 脏文件清单，零删除")
  void blockedCleanupReturnsConflictWithDetails() throws Exception {
    when(workspaceService.get(eq(WORKSPACE_ID), any()))
        .thenReturn(Optional.of(workspace(TaskWorkspaceType.DIRECTORY)));
    WorkspaceCleanupResult blocked =
        new WorkspaceCleanupResult(
            WORKSPACE_ID,
            TaskWorkspaceStatus.ACTIVE,
            false,
            List.of("run-other"),
            List.of(" M README.md"),
            2,
            WorkspaceCleanupBlockedException.UNCOMMITTED_CHANGES_EXIST);
    when(workspaceService.cleanup(eq(WORKSPACE_ID), anyBoolean(), any()))
        .thenThrow(
            new WorkspaceCleanupBlockedException(
                WORKSPACE_ID, WorkspaceCleanupBlockedException.UNCOMMITTED_CHANGES_EXIST, blocked));

    mvc.perform(delete("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE_ID))
        .andExpect(jsonPath("$.data.cleaned").value(false))
        .andExpect(jsonPath("$.data.activeReferenceIds[0]").value("run-other"))
        .andExpect(jsonPath("$.data.uncommittedFiles[0]").value(" M README.md"))
        .andExpect(jsonPath("$.data.unmergedCommitCount").value(2))
        .andExpect(jsonPath("$.data.detail").value("UNCOMMITTED_CHANGES_EXIST"));
  }

  @Test
  @DisplayName("标识冲突 409、越权 403、缺身份 401——错误信封仍为 5 字段")
  void errorsKeepEnvelopeShape() throws Exception {
    when(workspaceService.createOrBind(any(), any()))
        .thenThrow(new WorkspaceConflictException(WORKSPACE_ID));
    mvc.perform(post("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409));

    when(workspaceService.get(eq(WORKSPACE_ID), any()))
        .thenThrow(new ForbiddenException("Access denied"));
    mvc.perform(get("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));

    when(accessAuthorizer.requireAuthenticated(any()))
        .thenThrow(new UnauthenticatedException("Authentication required"));
    mvc.perform(get("/api/v1/workspaces/tasks/{workspaceId}", WORKSPACE_ID))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(401))
        .andExpect(content().string(Matchers.containsString("\"traceId\"")));
  }
}
