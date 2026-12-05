package com.sableos.memory;

import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.memory.MemoryRecallQuery;
import com.sableos.core.profile.Profile;
import com.sableos.core.session.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@link MemoryService} 的默认实现，同时实现 {@link MemoryProvider} 供 {@code PromptBuilder} 消费。
 *
 * <p>所有长期记忆按 Agent 隔离（第 30 节）：同一个 Agent 下的不同会话共享长期记忆，不同 Agent 之间互不干扰。隔离键由 {@link
 * ToolExecutionContext#agentName()} 承载——工具执行路径由 {@code ToolExecutor} 置入；本类负责把**读路径**也带上同一上下文，
 * 否则「工具写入 Agent A 的记忆、提示词却读到全局路径」这种半隔离最难查。
 *
 * <p><b>027 按需召回</b>：{@link #memorySection(Profile, MemoryRecallQuery)} 先按 Agent 硬过滤加载结构化条目，
 * 核心区（CORE）永不截断、 已过期核心事实保留原文并标注失效、已作废核心不注入；归档区（ARCHIVAL）按「相关性 × 来源有效性 × 时效」打分，
 * 已过期或已作废一律排除，按分数降序截断到条数与字符上限。
 */
public class MemoryServiceImpl implements MemoryService, MemoryProvider {

  /** 核心区过期提示（与各后端渲染口径保持一致）。 */
  static final String EXPIRED_CORE_NOTICE =
      "以下标注 [已过期·待复核] 的核心记忆已超过有效期，仅供核对参考，请勿作为当前有效事实直接执行，待授权用户更新或作废。";

  private static final String EXPIRED_MARK_FORMAT = "- [已过期·待复核 expiredAt=%s] %s";
  private static final String ARCHIVE_LINE_FORMAT = "- %s";
  private static final String ARCHIVE_LINE_DATED_FORMAT = "- [%s] %s";
  private static final int MIN_TOKEN_LENGTH = 2;

  private final LongTermMemoryStore store;
  private final Clock clock;
  private final double minScore;
  private final int maxArchivalEntries;
  private final int maxArchivalChars;

  public MemoryServiceImpl(LongTermMemoryStore store) {
    this(store, Clock.systemUTC());
  }

  public MemoryServiceImpl(LongTermMemoryStore store, Clock clock) {
    this(
        store,
        clock,
        0.0d,
        MemoryRecallQuery.DEFAULT_MAX_ENTRIES,
        MemoryRecallQuery.DEFAULT_MAX_CHARS);
  }

  /**
   * @param minScore 按需召回最低相关性阈值；{@code <= 0} 表示只要词项有任一命中即注入
   * @param maxArchivalEntries 归档条目上限（≤ 0 时用契约默认值）
   * @param maxArchivalChars 归档段字符上限（≤ 0 时用契约默认值）
   */
  public MemoryServiceImpl(
      LongTermMemoryStore store,
      Clock clock,
      double minScore,
      int maxArchivalEntries,
      int maxArchivalChars) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.minScore = Math.max(0.0d, minScore);
    this.maxArchivalEntries =
        maxArchivalEntries <= 0 ? MemoryRecallQuery.DEFAULT_MAX_ENTRIES : maxArchivalEntries;
    this.maxArchivalChars =
        maxArchivalChars <= 0 ? MemoryRecallQuery.DEFAULT_MAX_CHARS : maxArchivalChars;
  }

  @Override
  public String buildContext(Session session) {
    Objects.requireNonNull(session, "session 不能为空");
    return withAgent(session.profileName(), () -> store.load(session.profileName()));
  }

  @Override
  public String memorySection(Profile profile) {
    Objects.requireNonNull(profile, "profile 不能为空");
    return withAgent(profile.name(), () -> store.load(profile.name()));
  }

  @Override
  public String memorySection(Profile profile, MemoryRecallQuery query) {
    Objects.requireNonNull(profile, "profile 不能为空");
    if (query == null) {
      return memorySection(profile);
    }
    return withAgent(profile.name(), () -> renderRecall(profile.name(), query));
  }

  @Override
  public void remember(String content, MemoryScope scope, Profile profile) {
    Objects.requireNonNull(content, "content 不能为空");
    Objects.requireNonNull(scope, "scope 不能为空");
    Objects.requireNonNull(profile, "profile 不能为空");
    withAgent(
        profile.name(),
        () -> {
          store.append(content, scope, profile.name());
          return null;
        });
  }

  @Override
  public String rememberWithMetadata(
      String content, MemoryScope scope, Profile profile, MemoryFactMetadata metadata) {
    Objects.requireNonNull(content, "content 不能为空");
    Objects.requireNonNull(scope, "scope 不能为空");
    Objects.requireNonNull(profile, "profile 不能为空");
    return withAgent(
        profile.name(), () -> store.appendWithMetadata(content, scope, profile.name(), metadata));
  }

  @Override
  public List<String> recall(String keyword, Profile profile) {
    Objects.requireNonNull(keyword, "keyword 不能为空");
    Objects.requireNonNull(profile, "profile 不能为空");
    return withAgent(profile.name(), () -> store.recallByKeyword(keyword, profile.name()));
  }

  @Override
  public List<MemoryEntryRecord> listEntries(String profileName, boolean includeInvalidated) {
    Objects.requireNonNull(profileName, "profileName 不能为空");
    return withAgent(profileName, () -> store.loadEntries(profileName, includeInvalidated));
  }

  @Override
  public Instant now() {
    return clock.instant();
  }

  /** 在「当前 Agent」上下文里委托 store，结束后**复原**原值（不是清空）：若外层已置入别的 Agent（例如工具执行路径本身）， 清空会把外层上下文一起抹掉。 */
  private static <T> T withAgent(String agentName, Supplier<T> action) {
    String previous = ToolExecutionContext.agentName();
    ToolExecutionContext.setAgentName(agentName);
    try {
      return action.get();
    } finally {
      ToolExecutionContext.setAgentName(previous);
    }
  }

  // ---------------------------------------------------------------- 027 按需召回

  /**
   * 按需召回渲染：核心区原始顺序全量保留（过期标注、作废排除），归档区按分数精选后按分数降序拼接。
   *
   * <p>读不到结构化条目（旧后端未实现 {@code loadEntries}）时，退回兼容的整段加载。
   */
  private String renderRecall(String profileName, MemoryRecallQuery query) {
    List<MemoryEntryRecord> entries = store.loadEntries(profileName, false);
    if (entries.isEmpty()) {
      return store.load(profileName);
    }
    Instant now = query.now() == null ? clock.instant() : query.now();
    List<MemoryEntryRecord> core = new ArrayList<>();
    List<MemoryEntryRecord> archival = new ArrayList<>();
    for (MemoryEntryRecord entry : entries) {
      // 硬过滤：跨 Agent 私有事实绝不进入候选集。
      if (!profileName.equals(entry.profileName())) {
        continue;
      }
      if (entry.scope() == MemoryFactScope.CORE) {
        if (!entry.isInvalidated()) {
          core.add(entry);
        }
      } else if (!entry.isInvalidated()) {
        archival.add(entry);
      }
    }
    String coreSection = renderCoreSection(core, now);
    String archiveSection = renderArchiveSection(archival, query, now);
    return (coreSection + "\n" + archiveSection).strip();
  }

  /** 核心区：永不截断；已过期保留原文并显式标注；有已过期项时前置固定提示头。 */
  private static String renderCoreSection(List<MemoryEntryRecord> core, Instant now) {
    List<String> lines = new ArrayList<>(core.size());
    boolean anyExpired = false;
    for (MemoryEntryRecord entry : core) {
      if (entry.isExpiredAt(now)) {
        anyExpired = true;
        lines.add(
            String.format(
                EXPIRED_MARK_FORMAT,
                entry.metadata() == null ? "" : entry.metadata().expiresAt(),
                entry.content()));
      } else {
        lines.add(ARCHIVE_LINE_DATED_FORMAT.formatted(entry.createdAt(), entry.content()));
      }
    }
    if (anyExpired) {
      lines.add(0, EXPIRED_CORE_NOTICE);
    }
    return String.join("\n", lines);
  }

  /** 归档区：相关性 × 时效打分后降序截断；已过期一律排除；低于阈值不注入。 */
  private String renderArchiveSection(
      List<MemoryEntryRecord> archival, MemoryRecallQuery query, Instant now) {
    Set<String> taskTerms = tokenize(query.taskText());
    List<Scored> scored = new ArrayList<>(archival.size());
    for (MemoryEntryRecord entry : archival) {
      if (entry.isExpiredAt(now)) {
        continue;
      }
      double relevance = relevance(taskTerms, entry);
      if (!taskTerms.isEmpty() && relevance < Math.max(minScore, Double.MIN_NORMAL)) {
        continue;
      }
      double freshness = freshness(entry, now);
      scored.add(new Scored(entry, relevance * freshness));
    }
    scored.sort((left, right) -> Double.compare(right.score(), left.score()));

    // 调用方给的额度再收一次，确保 sableos.memory.recall.* 的部署级上限真正生效。
    int maxEntries =
        Math.min(
            query.maxArchivalEntries() <= 0
                ? MemoryRecallQuery.DEFAULT_MAX_ENTRIES
                : query.maxArchivalEntries(),
            maxArchivalEntries);
    int maxChars =
        Math.min(
            query.maxArchivalChars() <= 0
                ? MemoryRecallQuery.DEFAULT_MAX_CHARS
                : query.maxArchivalChars(),
            maxArchivalChars);
    List<String> lines = new ArrayList<>();
    int used = 0;
    for (Scored candidate : scored) {
      if (lines.size() >= maxEntries) {
        break;
      }
      String line = ARCHIVE_LINE_FORMAT.formatted(candidate.entry().content());
      if (used + line.length() > maxChars && !lines.isEmpty()) {
        break;
      }
      lines.add(line);
      used += line.length() + 1;
    }
    return String.join("\n", lines);
  }

  /** 时效系数：越新越高；无有效期或刚写入为 1.0，随时间轻微衰减但不为 0。 */
  private static double freshness(MemoryEntryRecord entry, Instant now) {
    if (entry.createdAt() == null) {
      return 1.0d;
    }
    long ageDays = Math.max(0L, Duration.between(entry.createdAt(), now).toDays());
    return 0.85d + 0.15d * Math.exp(-ageDays / 90.0d);
  }

  /** 词项重叠率 + 子串加权，归一化到 [0, 1]；无任务文本时返回 1.0（保留全部有效归档，由条数上限兜底）。 */
  private static double relevance(Set<String> taskTerms, MemoryEntryRecord entry) {
    if (taskTerms.isEmpty()) {
      return 1.0d;
    }
    String content = entry.content() == null ? "" : entry.content().toLowerCase(Locale.ROOT);
    if (content.isBlank()) {
      return 0.0d;
    }
    int hits = 0;
    for (String term : taskTerms) {
      if (content.contains(term)) {
        hits++;
      }
    }
    if (hits == 0) {
      return 0.0d;
    }
    double overlap = (double) hits / taskTerms.size();
    // 子串整体命中再加权，避免「只命中一个短词」被当成高相关。
    double bonus = content.contains(String.join("", taskTerms)) ? 0.2d : 0.0d;
    return Math.min(1.0d, overlap + bonus);
  }

  /**
   * 确定性分词：小写后按「字母 / 数字」切词，保留长度 ≥ {@value #MIN_TOKEN_LENGTH} 的词项， 并对每个词补一层字符级 2-gram（覆盖中文混排）。
   *
   * <p>用字符判定而非正则切分：{@code \p{N}} 这类带花括号的正则字面量会触发 PMD {@code UndefineMagicConstantRule} 的消息模板解析异常（它把
   * {@code {N}} 当成 MessageFormat 参数），并非代码缺陷。
   */
  private static Set<String> tokenize(String taskText) {
    Set<String> terms = new LinkedHashSet<>();
    if (taskText == null || taskText.isBlank()) {
      return terms;
    }
    String normalized = taskText.toLowerCase(Locale.ROOT);
    StringBuilder word = new StringBuilder();
    for (int index = 0; index <= normalized.length(); index++) {
      boolean boundary =
          index == normalized.length() || !Character.isLetterOrDigit(normalized.charAt(index));
      if (boundary) {
        addWordTerms(terms, word.toString());
        word.setLength(0);
      } else {
        word.append(normalized.charAt(index));
      }
    }
    return terms;
  }

  /** 加入一个词项本身，并补 2-gram（中文按字切，英文按字切后去噪由长度阈值兜底）。 */
  private static void addWordTerms(Set<String> terms, String word) {
    if (word.length() < MIN_TOKEN_LENGTH) {
      return;
    }
    terms.add(word);
    for (int i = 0; i + MIN_TOKEN_LENGTH <= word.length(); i++) {
      terms.add(word.substring(i, i + MIN_TOKEN_LENGTH));
    }
  }

  /** 带分数的归档候选。 */
  private record Scored(MemoryEntryRecord entry, double score) {}
}
