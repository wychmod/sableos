package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.session.Session;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** {@link JpaSessionManager#getOrCreate} 只在主键/唯一约束冲突时回查，其它完整性失败原样抛出。 */
class JpaSessionManagerConflictTest {

  private final SessionRepository repository = mock(SessionRepository.class);

  private final JpaSessionManager manager = new JpaSessionManager(repository);

  @Test
  @DisplayName("唯一约束冲突时回查到已存在的行")
  void duplicateKeyConflict_reloadsExistingRow() {
    when(repository.findById("cli:u:demo"))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(row("cli:u:demo")));
    when(repository.saveAndFlush(any(SessionEntity.class)))
        .thenThrow(
            new DataIntegrityViolationException(
                "could not execute statement [duplicate key value violates unique constraint"
                    + " \"sessions_pkey\"]"));

    Session session = manager.getOrCreate("cli", "u", "demo");

    assertThat(session.id()).isEqualTo("cli:u:demo");
  }

  @Test
  @DisplayName("NOT NULL 等非冲突完整性失败原样抛出，不误判为已存在")
  void nonDuplicateIntegrityFailure_propagates() {
    when(repository.findById("cli:u:demo")).thenReturn(Optional.empty());
    DataIntegrityViolationException failure =
        new DataIntegrityViolationException(
            "could not execute statement [null value in column \"channel\" violates not-null"
                + " constraint]");
    when(repository.saveAndFlush(any(SessionEntity.class))).thenThrow(failure);

    assertThatThrownBy(() -> manager.getOrCreate("cli", "u", "demo")).isSameAs(failure);
  }

  private static SessionEntity row(String id) {
    SessionEntity entity = new SessionEntity();
    entity.setSessionId(id);
    entity.setProfileName("demo");
    entity.setChannel("cli");
    entity.setUserId("u");
    entity.setMessagesJson("[]");
    entity.setStatus("active");
    Instant now = Instant.now();
    entity.setCreatedAt(now);
    entity.setLastActiveAt(now);
    return entity;
  }
}
