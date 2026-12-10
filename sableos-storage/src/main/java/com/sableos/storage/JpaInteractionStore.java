package com.sableos.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.PageRequest;

/** {@link InteractionStore} 的 JPA 实现。 */
public class JpaInteractionStore implements InteractionStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Set<String>> STRING_SET = new TypeReference<>() {};

  private final RunInteractionRepository repository;

  public JpaInteractionStore(RunInteractionRepository repository) {
    this.repository = repository;
  }

  @Override
  public void insert(RunInteraction interaction) {
    RunInteractionEntity entity = new RunInteractionEntity();
    entity.setRequestId(interaction.requestId());
    entity.setRunId(interaction.runId());
    entity.setSessionId(interaction.sessionId());
    entity.setTraceId(interaction.traceId());
    entity.setInteractionType(interaction.type().name());
    entity.setStatus(interaction.status().name());
    entity.setInitiatorPrincipalId(interaction.initiatorPrincipalId());
    entity.setEligiblePrincipalsJson(json(interaction.eligiblePrincipals()));
    entity.setEligibleRolesJson(json(interaction.eligibleRoles()));
    entity.setToolCallId(interaction.toolCallId());
    entity.setToolName(interaction.toolName());
    entity.setLogicalTarget(interaction.logicalTarget());
    entity.setResolvedTarget(interaction.resolvedTarget());
    entity.setTargetVersion(interaction.targetVersion());
    entity.setParamsHash(interaction.paramsHash());
    entity.setParamsSummary(interaction.paramsSummary());
    entity.setPromptPayloadJson(interaction.promptPayloadJson());
    entity.setDecidedByPrincipalId(interaction.decidedByPrincipalId());
    entity.setDecisionPayloadJson(interaction.decisionPayloadJson());
    entity.setDecisionNote(interaction.decisionNote());
    entity.setDecidedAt(interaction.decidedAt());
    entity.setExecutionPhase(interaction.executionPhase().name());
    entity.setExecutionOutcome(interaction.executionOutcome().name());
    entity.setExecutionToolInvocationId(interaction.executionToolInvocationId());
    entity.setInvalidationReason(interaction.invalidationReason());
    entity.setVersion(interaction.version());
    entity.setExpiresAt(interaction.expiresAt());
    entity.setCreatedAt(interaction.createdAt());
    entity.setUpdatedAt(interaction.updatedAt());
    entity.insertAsNew();
    repository.save(entity);
  }

  @Override
  public Optional<RunInteraction> findById(String requestId) {
    return repository.findById(requestId).map(JpaInteractionStore::toRecord);
  }

  @Override
  public List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
    return repository.findByRunIdOrderByCreatedAtAsc(runId).stream()
        .map(JpaInteractionStore::toRecord)
        .toList();
  }

  @Override
  public Optional<RunInteraction> findPendingByRunId(String runId) {
    return repository
        .findByRunIdAndStatusOrderByCreatedAtAsc(runId, InteractionStatus.PENDING.name())
        .stream()
        .findFirst()
        .map(JpaInteractionStore::toRecord);
  }

  @Override
  public List<RunInteraction> findExpiredPending(Instant now, int limit) {
    return repository
        .findByStatusAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
            InteractionStatus.PENDING.name(), now, PageRequest.of(0, Math.max(1, limit)))
        .stream()
        .map(JpaInteractionStore::toRecord)
        .toList();
  }

  @Override
  public List<RunInteraction> findDispatchingUnknown() {
    return repository
        .findByExecutionPhaseAndExecutionOutcome(
            ExecutionPhase.DISPATCHING.name(), ExecutionOutcome.UNKNOWN.name())
        .stream()
        .map(JpaInteractionStore::toRecord)
        .toList();
  }

  @Override
  public List<RunInteraction> findApprovedPreExecByRunId(String runId) {
    return repository
        .findByRunIdAndStatusAndExecutionPhaseOrderByCreatedAtAsc(
            runId, InteractionStatus.APPROVED.name(), ExecutionPhase.PRE_EXEC.name())
        .stream()
        .map(JpaInteractionStore::toRecord)
        .toList();
  }

  @Override
  public List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit) {
    return repository
        .findByStatusAndExecutionPhaseAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
            InteractionStatus.APPROVED.name(),
            ExecutionPhase.PRE_EXEC.name(),
            now,
            PageRequest.of(0, Math.max(1, limit)))
        .stream()
        .map(JpaInteractionStore::toRecord)
        .toList();
  }

  @Override
  public boolean casTransitionFromPending(
      String requestId,
      long expectedVersion,
      InteractionStatus targetStatus,
      String decidedByPrincipalId,
      String decisionPayloadJson,
      String decisionNote,
      ExecutionPhase initialExecutionPhase,
      String invalidationReason,
      Instant now) {
    return repository.casTransitionFromPending(
            requestId,
            expectedVersion,
            targetStatus.name(),
            decidedByPrincipalId,
            decisionPayloadJson,
            decisionNote,
            (initialExecutionPhase == null ? ExecutionPhase.NONE : initialExecutionPhase).name(),
            invalidationReason,
            now)
        == 1;
  }

  @Override
  public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
    return repository.casMarkDispatching(requestId, expectedVersion, now) == 1;
  }

  @Override
  public boolean markExecutionConfirmed(
      String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
    return repository.markExecutionConfirmed(requestId, toolInvocationId, finalPhase.name(), now)
        == 1;
  }

  @Override
  public boolean markExecutionClosed(
      String requestId,
      ExecutionPhase finalPhase,
      ExecutionOutcome finalOutcome,
      String invalidationReason,
      Instant now) {
    return repository.markExecutionClosed(
            requestId, finalPhase.name(), finalOutcome.name(), invalidationReason, now)
        == 1;
  }

  static RunInteraction toRecord(RunInteractionEntity entity) {
    return new RunInteraction(
        entity.getRequestId(),
        entity.getRunId(),
        entity.getSessionId(),
        entity.getTraceId(),
        InteractionType.valueOf(entity.getInteractionType()),
        InteractionStatus.valueOf(entity.getStatus()),
        entity.getInitiatorPrincipalId(),
        parseSet(entity.getEligiblePrincipalsJson()),
        parseSet(entity.getEligibleRolesJson()),
        entity.getToolCallId(),
        entity.getToolName(),
        entity.getLogicalTarget(),
        entity.getResolvedTarget(),
        entity.getTargetVersion(),
        entity.getParamsHash(),
        entity.getParamsSummary(),
        entity.getPromptPayloadJson(),
        entity.getDecidedByPrincipalId(),
        entity.getDecisionPayloadJson(),
        entity.getDecisionNote(),
        entity.getDecidedAt(),
        ExecutionPhase.valueOf(entity.getExecutionPhase()),
        ExecutionOutcome.valueOf(entity.getExecutionOutcome()),
        entity.getExecutionToolInvocationId(),
        entity.getInvalidationReason(),
        entity.getVersion(),
        entity.getExpiresAt(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static Set<String> parseSet(String json) {
    if (json == null || json.isBlank()) {
      return Set.of();
    }
    try {
      return MAPPER.readValue(json, STRING_SET);
    } catch (JsonProcessingException ignored) {
      return Set.of();
    }
  }

  private static String json(Set<String> values) {
    try {
      return MAPPER.writeValueAsString(values == null ? Set.of() : values);
    } catch (JsonProcessingException ignored) {
      return "[]";
    }
  }
}
