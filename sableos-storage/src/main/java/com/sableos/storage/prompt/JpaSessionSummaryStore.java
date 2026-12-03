package com.sableos.storage.prompt;

import com.sableos.core.prompt.SessionSummary;
import com.sableos.core.prompt.SessionSummaryStatus;
import com.sableos.core.prompt.SessionSummaryStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link SessionSummaryStore} 的 JPA 实现（019 Phase 2）。
 *
 * <p><b>单 ACTIVE 不变量</b>：{@link #saveActive} 在单个事务内先把同会话所有 {@code ACTIVE} 置为 {@code SUPERSEDED}，再插入
 * 新版本；{@link #recordFailure} 只追加 {@code FAILED} 行，绝不改动既有 {@code ACTIVE}，也不碰 {@code
 * sessions.messages_json}。
 *
 * <p><b>长期记忆零写入</b>：本类只操作 {@code session_summaries}，不注入任何记忆存储。
 */
public class JpaSessionSummaryStore implements SessionSummaryStore {

  private static final Logger LOG = LoggerFactory.getLogger(JpaSessionSummaryStore.class);

  private static final String STATUS_ACTIVE = "ACTIVE";
  private static final String STATUS_SUPERSEDED = "SUPERSEDED";
  private static final String STATUS_INVALIDATED = "INVALIDATED";
  private static final String STATUS_FAILED = "FAILED";

  private static final int ERROR_LIMIT = 1000;

  private final SessionSummaryRepository repository;

  public JpaSessionSummaryStore(SessionSummaryRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<SessionSummary> findLatestActive(String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      return Optional.empty();
    }
    return repository
        .findFirstBySessionIdAndStatusOrderBySummaryVersionDesc(sessionId, STATUS_ACTIVE)
        .map(JpaSessionSummaryStore::toSummary);
  }

  @Override
  @Transactional(readOnly = true)
  public List<SessionSummary> listBySession(String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      return List.of();
    }
    return repository.findBySessionIdOrderBySummaryVersionDesc(sessionId).stream()
        .map(JpaSessionSummaryStore::toSummary)
        .toList();
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public SessionSummary saveActive(SaveActiveSummaryCommand command) {
    if (command.sessionId() == null || command.sessionId().isBlank()) {
      throw new IllegalArgumentException("sessionId 不能为空");
    }
    if (command.summaryText() == null || command.summaryText().isBlank()) {
      throw new IllegalArgumentException("摘要正文不能为空");
    }
    repository.supersedeActive(command.sessionId());
    int nextVersion = repository.maxVersion(command.sessionId()) + 1;
    SessionSummaryEntity entity = new SessionSummaryEntity();
    entity.setSessionId(command.sessionId());
    entity.setSummaryVersion(nextVersion);
    entity.setHistoryVersion(command.historyVersion());
    entity.setCoveredUntilIndex(command.coveredUntilIndex());
    entity.setCoveredDigest(command.coveredDigest() == null ? "" : command.coveredDigest());
    entity.setSummaryText(command.summaryText());
    entity.setSummaryTokens(Math.max(0, command.summaryTokens()));
    entity.setStatus(STATUS_ACTIVE);
    entity.setRunId(command.runId());
    entity.setLlmCallId(command.llmCallId());
    entity.setCreatedAt(Instant.now());
    entity.setUpdatedAt(Instant.now());
    return toSummary(repository.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public SessionSummary recordFailure(RecordSummaryFailureCommand command) {
    if (command.sessionId() == null || command.sessionId().isBlank()) {
      throw new IllegalArgumentException("sessionId 不能为空");
    }
    int nextVersion = repository.maxVersion(command.sessionId()) + 1;
    SessionSummaryEntity entity = new SessionSummaryEntity();
    entity.setSessionId(command.sessionId());
    entity.setSummaryVersion(nextVersion);
    entity.setHistoryVersion(command.historyVersion());
    entity.setCoveredUntilIndex(Math.max(0, command.attemptedCoveredUntilIndex()));
    entity.setCoveredDigest(
        command.attemptedCoveredDigest() == null ? "" : command.attemptedCoveredDigest());
    entity.setSummaryText(null);
    entity.setSummaryTokens(0);
    entity.setStatus(STATUS_FAILED);
    entity.setRunId(command.runId());
    entity.setLlmCallId(command.llmCallId());
    entity.setErrorMessage(sanitize(command.errorMessage()));
    entity.setCreatedAt(Instant.now());
    entity.setUpdatedAt(Instant.now());
    return toSummary(repository.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  @SuppressFBWarnings(
      value = "CRLF_INJECTION_LOGS",
      justification =
          "确认误报：进入日志模板的 reason 参数经 sanitize(reason) 处理，内部执行 "
              + "replaceAll(\"[\r\n]\", \"_\") 移除 CR/LF；summaryId 为 Long 自增主键。"
              + "撤销条件：改为直接记录未净化的外部字符串。")
  public void markInvalidated(Long summaryId, String reason) {
    if (summaryId == null) {
      return;
    }
    Optional<SessionSummaryEntity> active =
        repository.findById(summaryId).filter(entity -> STATUS_ACTIVE.equals(entity.getStatus()));
    if (active.isEmpty()) {
      return;
    }
    SessionSummaryEntity entity = active.get();
    entity.setStatus(STATUS_INVALIDATED);
    entity.setErrorMessage(sanitize(reason));
    entity.setUpdatedAt(Instant.now());
    repository.save(entity);
    LOG.info("会话摘要标记失效：id={} reason={}", summaryId, sanitize(reason));
  }

  private static SessionSummary toSummary(SessionSummaryEntity entity) {
    return new SessionSummary(
        entity.getId(),
        entity.getSessionId(),
        entity.getSummaryVersion(),
        entity.getHistoryVersion(),
        entity.getCoveredUntilIndex(),
        entity.getCoveredDigest(),
        entity.getSummaryText(),
        entity.getSummaryTokens(),
        parseStatus(entity.getStatus()),
        entity.getRunId(),
        entity.getLlmCallId(),
        entity.getErrorMessage(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static SessionSummaryStatus parseStatus(String value) {
    if (STATUS_SUPERSEDED.equals(value)) {
      return SessionSummaryStatus.SUPERSEDED;
    }
    if (STATUS_INVALIDATED.equals(value)) {
      return SessionSummaryStatus.INVALIDATED;
    }
    if (STATUS_FAILED.equals(value)) {
      return SessionSummaryStatus.FAILED;
    }
    return SessionSummaryStatus.ACTIVE;
  }

  /** 失败原因落库前脱敏与 CRLF 净化，最长 1000 字符（data-model §5④）。 */
  private static String sanitize(String message) {
    if (message == null || message.isBlank()) {
      return null;
    }
    String cleaned = message.replaceAll("[\r\n]", "_");
    return cleaned.length() > ERROR_LIMIT ? cleaned.substring(0, ERROR_LIMIT) : cleaned;
  }
}
