package com.sableos.memory;

import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryRecallQuery;
import com.sableos.core.profile.Profile;
import com.sableos.core.session.Session;
import java.time.Instant;
import java.util.List;

/**
 * 长期记忆统一门面：对上提供组装上下文、写入、检索三个能力。
 *
 * <p>实现类同时实现 {@link com.sableos.core.memory.MemoryProvider}，把 {@code memorySection(Profile)} 桥接到
 * 同一套长期记忆数据。
 *
 * <p>027 起追加带元信息写入、结构化读取与按需召回三个 {@code default} 扩展方法，既有实现与调用方零改动。
 */
public interface MemoryService {

  /** 为当前会话构建长期记忆段文本；无记忆返回空字符串。 */
  String buildContext(Session session);

  /** 记住一条内容，按 scope 路由到核心区或归档区。 */
  void remember(String content, MemoryScope scope, Profile profile);

  /**
   * 按关键词检索归档记忆，返回匹配条目列表。
   *
   * <p>只搜归档区；返回的是后端渲染后的文本（Markdown / SQLite 带 {@code - [时间] } 前缀，Mem0 为原始 {@code
   * memory}，顺序也由后端决定）。Mem0 档当前不过滤 scope，可能返回核心记忆，见 {@link com.sableos.memory.store.Mem0MemoryStore}
   * 类注释。
   */
  List<String> recall(String keyword, Profile profile);

  /**
   * 027：带来源 / 时效 / 关联键元信息写入长期记忆，返回后端条目 ID。
   *
   * <p>默认实现退化为无元信息写入并返回 {@code null}（旧实现零改动）。
   */
  default String rememberWithMetadata(
      String content, MemoryScope scope, Profile profile, MemoryFactMetadata metadata) {
    remember(content, scope, profile);
    return null;
  }

  /** 027：读取目标 Agent 的结构化长期记忆条目；默认返回空列表。 */
  default List<MemoryEntryRecord> listEntries(String profileName, boolean includeInvalidated) {
    return List.of();
  }

  /**
   * 027：按当前任务文本做按需召回并渲染记忆段（核心区永不截断；归档区按相关性 × 时效精选）。
   *
   * <p>默认返回空串（不注入任何记忆段）；{@link MemoryServiceImpl} 重写为真实按需召回。
   */
  default String memorySection(Profile profile, MemoryRecallQuery query) {
    return "";
  }

  /** 027：供按需召回使用的当前时刻。 */
  default Instant now() {
    return Instant.now();
  }
}
