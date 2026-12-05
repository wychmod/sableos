package com.sableos.storage.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link SessionTodoStore} 的 JPA 实现（024）：单行 JSON 快照，整表覆盖写。
 *
 * <p>非空清单按 {@code session_id} 单行 upsert；空列表删除该行（仅清空当前会话，不留冗余空行）。 会话软归档（017）不触碰本表，因此归档后清单仍可按权回看。
 *
 * <p>写路径用 {@link TransactionTemplate} 显式开事务而不是方法级 {@code @Transactional}：首次并发写同一会话时，
 * 两个调用都可能读到「无行」并走 INSERT，主键冲突会让当前事务整体回滚，必须换新事务重读后改走 UPDATE 才能收敛。 SQLite WAL 下同形状的竞争还会以 {@code
 * SQLITE_BUSY_SNAPSHOT}（读快照无法升级为写）失败，重试同样换新事务重读即可。
 */
public class JpaSessionTodoStore implements SessionTodoStore {

  /** 冲突后的重试次数上限；每次重试都在新事务里重读，命中行即改走 UPDATE。 */
  private static final int MAX_WRITE_RETRIES = 5;

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final TypeReference<List<SessionTodoItem>> ITEM_LIST = new TypeReference<>() {};

  private final SessionTodoRepository repository;
  private final Clock clock;
  private final TransactionTemplate transactionTemplate;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：仓储与事务管理器都是注入的 Spring 协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaSessionTodoStore(
      SessionTodoRepository repository,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.repository = repository;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  @Override
  public void replace(String sessionId, List<SessionTodoItem> todos) {
    String key = Objects.requireNonNull(sessionId, "sessionId 不能为空");
    List<SessionTodoItem> items = List.copyOf(Objects.requireNonNull(todos, "todos 不能为空"));
    for (int attempt = 1; ; attempt++) {
      try {
        transactionTemplate.executeWithoutResult(status -> replaceOnce(key, items));
        return;
      } catch (DataIntegrityViolationException | CannotAcquireLockException e) {
        if (attempt >= MAX_WRITE_RETRIES) {
          throw e;
        }
      }
    }
  }

  private void replaceOnce(String key, List<SessionTodoItem> items) {
    Optional<SessionTodoEntity> existing = repository.findById(key);
    if (items.isEmpty()) {
      existing.ifPresent(repository::delete);
      return;
    }
    SessionTodoEntity entity = existing.orElseGet(SessionTodoEntity::new);
    entity.setSessionId(key);
    entity.setItemsJson(writeItems(items));
    entity.setItemCount(items.size());
    entity.setUpdatedAt(Instant.now(clock));
    if (existing.isEmpty()) {
      entity.insertAsNew();
    }
    repository.saveAndFlush(entity);
  }

  @Override
  public List<SessionTodoItem> get(String sessionId) {
    String key = Objects.requireNonNull(sessionId, "sessionId 不能为空");
    return repository
        .findById(key)
        .map(entity -> readItems(entity.getItemsJson()))
        .orElse(List.of());
  }

  private static String writeItems(List<SessionTodoItem> items) {
    try {
      return MAPPER.writeValueAsString(items);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("会话任务清单无法序列化", e);
    }
  }

  private static List<SessionTodoItem> readItems(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return List.copyOf(MAPPER.readValue(json, ITEM_LIST));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("会话任务清单无法反序列化", e);
    }
  }
}
