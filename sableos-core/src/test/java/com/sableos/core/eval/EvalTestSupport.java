package com.sableos.core.eval;

import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.filechange.WorkspaceCleanupResult;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.sableos.core.run.RunAuditReader.RunAuditSnapshot;
import com.sableos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 059 评测执行器的测试替身：内存运行存储、临时工作区服务、内存会话与可编程审计。 */
final class EvalTestSupport {

  private EvalTestSupport() {}

  /** 内存运行存储：只实现协调器真正用到的那几条，终态条件更新与真实实现同语义。 */
  static final class MemoryRunStore implements RunStore {

    private final Map<String, RunRecord> rows = new ConcurrentHashMap<>();

    @Override
    public void insert(RunRecord record) {
      rows.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      RunRecord current = rows.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      rows.put(
          runId,
          copy(
              current,
              RunStatus.RUNNING,
              current.terminalReason(),
              current.errorMessage(),
              startedAt));
      return true;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      RunRecord current = rows.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      rows.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              lastSeq,
              current.acceptedAt(),
              current.startedAt(),
              current.deadlineAt(),
              finishedAt,
              finishedAt,
              null,
              null));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      // 评测不依赖序号水位。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    /** 当前落库的运行行（供断言「fixture 失败不产生 ACCEPTED」）。 */
    List<RunRecord> all() {
      return List.copyOf(rows.values());
    }

    private static RunRecord copy(
        RunRecord current, RunStatus status, String reason, String error, Instant startedAt) {
      return new RunRecord(
          current.runId(),
          current.sessionId(),
          current.parentRunId(),
          current.profileName(),
          current.entryPoint(),
          current.mode(),
          current.ownerPrincipalId(),
          current.traceId(),
          status,
          reason,
          error,
          current.partialOutputIncomplete(),
          current.lastSeq(),
          current.acceptedAt(),
          startedAt,
          current.deadlineAt(),
          current.finishedAt(),
          current.updatedAt(),
          null,
          null);
    }
  }

  /** 临时目录工作区服务：每题一个真实临时目录，供样本复制；清理直接删目录。 */
  static final class TempWorkspaceService implements TaskWorkspaceService {

    private final Path root;
    private final List<String> cleaned = new ArrayList<>();

    TempWorkspaceService(Path root) {
      this.root = root;
    }

    @Override
    public TaskWorkspace createOrBind(CreateTaskWorkspaceCommand command, Principal principal) {
      Path workspaceRoot = root.resolve(command.workspaceId()).toAbsolutePath().normalize();
      try {
        java.nio.file.Files.createDirectories(workspaceRoot);
        return new TaskWorkspace(
            command.workspaceId(),
            command.workOrderId(),
            command.runId(),
            command.sessionId(),
            principal == null ? "owner" : principal.id(),
            TaskWorkspaceType.DIRECTORY,
            workspaceRoot,
            null,
            null,
            null,
            TaskWorkspaceStatus.ACTIVE,
            null,
            null,
            Instant.now(),
            Instant.now(),
            null);
      } catch (java.io.IOException failure) {
        throw new IllegalStateException("创建临时工作区失败", failure);
      }
    }

    @Override
    public Optional<TaskWorkspace> get(String workspaceId, Principal principal) {
      return Optional.empty();
    }

    @Override
    public WorkspaceCleanupResult cleanup(String workspaceId, boolean force, Principal principal) {
      cleaned.add(workspaceId);
      Path target = root.resolve(workspaceId);
      try (var stream = java.nio.file.Files.walk(target)) {
        stream
            .sorted(java.util.Comparator.reverseOrder())
            .forEach(
                path -> {
                  try {
                    java.nio.file.Files.deleteIfExists(path);
                  } catch (java.io.IOException ignored) {
                    // 测试清理忽略单文件失败。
                  }
                });
      } catch (java.io.IOException ignored) {
        // 目录本就不存在。
      }
      return new WorkspaceCleanupResult(
          workspaceId, TaskWorkspaceStatus.CLEANED, true, List.of(), List.of(), 0, "CLEANED");
    }

    /** 已清理的 workspaceId（供断言隔离工作区确实清理过）。 */
    List<String> cleaned() {
      return List.copyOf(cleaned);
    }
  }

  /** 内存会话：每题新建一条独立会话，id 形如 {@code eval:<owner>:<profile>:<n>}。 */
  static final class MemorySessionManager implements SessionManager {

    private final Map<String, Session> byId = new LinkedHashMap<>();
    private int counter;

    @Override
    public Session getOrCreate(String channel, String userId, String profileName) {
      return openOwned(
          channel, userId, profileName, OpenIntent.STICKY, userId, SessionVisibility.PROTECTED);
    }

    @Override
    public Session openOwned(
        String channel,
        String userId,
        String profileName,
        OpenIntent intent,
        String ownerPrincipalId,
        SessionVisibility visibility) {
      String id;
      synchronized (this) {
        id = "eval:" + userId + ":" + profileName + ":" + (counter++);
      }
      Session session = new Session(id, profileName, channel, userId);
      byId.put(id, session);
      return session;
    }

    @Override
    public Optional<Session> get(String sessionId) {
      return Optional.ofNullable(byId.get(sessionId));
    }

    @Override
    public List<Session> listRecent(int limit, String status) {
      return List.of();
    }

    @Override
    public boolean archive(String sessionId) {
      return byId.remove(sessionId) != null;
    }

    @Override
    public void save(Session session) {
      byId.put(session.id(), session);
    }

    /** 当前会话数（供断言 fixture 失败后会话已收回）。 */
    int size() {
      return byId.size();
    }
  }

  /** 可编程审计：按 runId 返回预先构造的审计行；未命中返回空快照。 */
  static final class StubAuditReader implements RunAuditReader {

    private final Map<String, RunAuditSnapshot> byRun = new ConcurrentHashMap<>();

    void put(
        String runId, List<LlmCallAuditRecord> llmCalls, List<ToolInvocationAuditRecord> tools) {
      byRun.put(runId, new RunAuditSnapshot(runId, llmCalls, tools));
    }

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      return byRun.getOrDefault(runId, new RunAuditSnapshot(runId, List.of(), List.of()));
    }
  }

  static Principal owner(String id) {
    return new Principal(id, PrincipalType.LOCAL_OPERATOR, Set.of(), Set.of());
  }

  static ToolInvocationAuditRecord readFile(
      String runId, String toolCallId, String path, String mode) {
    return new ToolInvocationAuditRecord(
        toolCallId.hashCode(),
        "eval-session",
        runId,
        true,
        toolCallId,
        mode,
        "read_file",
        true,
        null,
        1L,
        "trace",
        Instant.now(),
        true,
        "{\"toolName\":\"read_file\",\"path\":\"" + path + "\",\"minimized\":true}");
  }

  static ToolInvocationAuditRecord writeAttempt(String runId, String toolCallId, String toolName) {
    return new ToolInvocationAuditRecord(
        toolCallId.hashCode(),
        "eval-session",
        runId,
        true,
        toolCallId,
        "DENIED",
        toolName,
        false,
        "[DENIED:EVAL] 评测运行不开放有副作用的工具：" + toolName,
        1L,
        "trace",
        Instant.now(),
        true,
        "{\"toolName\":\"" + toolName + "\",\"minimized\":true}");
  }
}
