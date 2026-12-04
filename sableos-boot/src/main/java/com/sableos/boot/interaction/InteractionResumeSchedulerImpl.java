package com.sableos.boot.interaction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.interaction.InteractionResumeScheduler;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.SuspendedRunState;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStore;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.AsyncTaskExecutor;

/** 022：决定生效后在独立线程打开同一运行上下文并恢复 ReAct 循环。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：RunStore / InteractionStore 等均为注入的共享协作者，本类不返回它们。")
public final class InteractionResumeSchedulerImpl implements InteractionResumeScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(InteractionResumeSchedulerImpl.class);

  private final AsyncTaskExecutor executor;
  private final AgentService agentService;
  private final SessionManager sessionManager;
  private final RunStore runStore;
  private final InteractionStore interactionStore;
  private final RunCoordinator runCoordinator;
  private final ObjectMapper mapper;

  public InteractionResumeSchedulerImpl(
      AsyncTaskExecutor executor,
      AgentService agentService,
      SessionManager sessionManager,
      RunStore runStore,
      InteractionStore interactionStore,
      RunCoordinator runCoordinator) {
    this.executor = executor;
    this.agentService = agentService;
    this.sessionManager = sessionManager;
    this.runStore = runStore;
    this.interactionStore = interactionStore;
    this.runCoordinator = runCoordinator;
    this.mapper =
        new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  }

  @Override
  @SuppressFBWarnings(
      value = "CRLF_INJECTION_LOGS",
      justification =
          "确认误报：runId / requestId 已在日志内联净化；error 仅用于输出堆栈，不拼入消息模板。" + "撤销条件：新增未净化的用户可控字符串入日志。")
  public void schedule(String runId, String requestId, String suspendedStateJson) {
    executor.execute(
        () -> {
          try {
            resume(runId, requestId, suspendedStateJson);
          } catch (RuntimeException error) {
            LOG.error(
                "交互恢复失败：runId={} requestId={}",
                runId.replaceAll("[\r\n]", "_"),
                requestId.replaceAll("[\r\n]", "_"),
                error);
            runCoordinator.fail(runId, error);
          }
        });
  }

  private void resume(String runId, String requestId, String scheduledStateJson) {
    RunRecord record = runStore.findById(runId).orElse(null);
    if (record == null || record.status().isTerminal()) {
      return;
    }
    RunInteraction interaction = interactionStore.findById(requestId).orElse(null);
    if (interaction == null) {
      return;
    }
    String stateJson =
        scheduledStateJson != null ? scheduledStateJson : record.suspendedStateJson();
    if (stateJson == null || stateJson.isBlank()) {
      throw new IllegalStateException("RESUME_STATE_INVALID");
    }
    SuspendedRunState state;
    try {
      state = mapper.readValue(stateJson, SuspendedRunState.class);
    } catch (JsonProcessingException error) {
      throw new IllegalStateException("RESUME_STATE_INVALID", error);
    }
    Session session =
        sessionManager
            .get(record.sessionId())
            .orElseThrow(() -> new IllegalStateException("恢复运行的会话不存在"));
    runCoordinator.ensureActive(record);
    runCoordinator.bindWorker(runId, Thread.currentThread());
    try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId));
        TraceContext.Scope trace = TraceContext.openIfAbsent()) {
      agentService.resume(session, state, interaction);
    }
  }
}
