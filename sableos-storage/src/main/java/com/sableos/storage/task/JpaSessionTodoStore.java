package com.sableos.storage.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link SessionTodoStore} 的 JPA 实现（024）：单行 JSON 快照，整表覆盖写。
 *
 * <p>非空清单按 {@code session_id} 单行 upsert；空列表删除该行（仅清空当前会话，不留冗余空行）。 会话软归档（017）不触碰本表，因此归档后清单仍可按权回看。
 */
public class JpaSessionTodoStore implements SessionTodoStore {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final TypeReference<List<SessionTodoItem>> ITEM_LIST = new TypeReference<>() {};

  private final SessionTodoRepository repository;
  private final Clock clock;

  public JpaSessionTodoStore(SessionTodoRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void replace(String sessionId, List<SessionTodoItem> todos) {
    String key = Objects.requireNonNull(sessionId, "sessionId 不能为空");
    List<SessionTodoItem> items = List.copyOf(Objects.requireNonNull(todos, "todos 不能为空"));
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
  @Transactional(readOnly = true)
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
