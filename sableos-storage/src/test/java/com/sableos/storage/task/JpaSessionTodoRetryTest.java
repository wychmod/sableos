package com.sableos.storage.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.task.SessionTodoItem;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class JpaSessionTodoRetryTest {
  private final SessionTodoRepository repository = mock(SessionTodoRepository.class);
  private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
  private final JpaSessionTodoStore store =
      new JpaSessionTodoStore(repository, Clock.systemUTC(), manager);
  private final List<SessionTodoItem> items =
      List.of(new SessionTodoItem("A", SessionTodoItem.PENDING, null));

  @Test
  void insertConflictRollsBackBeforeRereadingTheWinningRow() {
    TransactionStatus first = mock(TransactionStatus.class);
    TransactionStatus second = mock(TransactionStatus.class);
    when(manager.getTransaction(any())).thenReturn(first).thenReturn(second);
    SessionTodoEntity existing = new SessionTodoEntity();
    existing.setSessionId("s");
    existing.clearInsertPending();
    when(repository.findById("s")).thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
    when(repository.saveAndFlush(any(SessionTodoEntity.class)))
        .thenThrow(new DataIntegrityViolationException("concurrent insert"))
        .thenReturn(existing);
    store.replace("s", items);
    InOrder order = inOrder(manager, repository);
    order.verify(manager).getTransaction(any());
    order.verify(repository).findById("s");
    order.verify(repository).saveAndFlush(any(SessionTodoEntity.class));
    order.verify(manager).rollback(first);
    order.verify(manager).getTransaction(any());
    order.verify(repository).findById("s");
    order.verify(repository).saveAndFlush(existing);
    order.verify(manager).commit(second);
    assertThat(existing.isNew()).isFalse();
    assertThat(existing.getItemCount()).isEqualTo(1);
  }

  @Test
  void persistentLockFailureStopsAndPropagates() {
    when(manager.getTransaction(any())).thenAnswer(invocation -> mock(TransactionStatus.class));
    CannotAcquireLockException locked = new CannotAcquireLockException("locked");
    when(repository.findById("s")).thenThrow(locked);
    assertThatThrownBy(() -> store.replace("s", items)).isSameAs(locked);
    verify(repository, times(5)).findById("s");
    verify(manager, times(5)).rollback(any());
    verify(manager, never()).commit(any());
  }
}
