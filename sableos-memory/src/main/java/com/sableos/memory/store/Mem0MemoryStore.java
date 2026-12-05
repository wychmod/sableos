package com.sableos.memory.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.Mem0Mode;
import com.sableos.memory.MemoryScope;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.client.RestClient;

/**
 * Mem0 后端：把 {@code append/load/recall} 翻译成 Mem0 REST 调用，支持两种部署形态（{@link Mem0Mode}）。
 *
 * <p><b>Platform（默认）</b>：{@code api.mem0.ai} v3，实体 ID 必须放进 {@code filters}，路径为 {@code
 * /v3/memories/add/}、{@code /v3/memories/}、{@code /v3/memories/search/}，鉴权由装配层注入 {@code
 * Authorization: Token}。
 *
 * <p><b>OSS（自托管 server）</b>：路径无版本前缀——{@code POST /memories}、{@code GET /memories?user_id=}、 {@code
 * POST /search}，鉴权由装配层注入 {@code X-API-Key}（server 关鉴权时可留空）。
 *
 * <p><b>写入统一 {@code infer=false}</b>：{@link LongTermMemoryStore#append} 的语义是「追加一条给定内容」。 交给 Mem0
 * 的抽取管线会改写、合并内容，且 Platform 默认异步落库——既违背契约一（写入立刻可读），也让核心区 「一字不少」无法保证。抽取/冲突消解应作为独立提炼步骤，不藏在 append 里。
 *
 * <p><b>scope 过滤在客户端完成</b>：两种形态的响应都带 metadata，{@code recall} 只留归档区，{@code load} 返回核心区全量 + 归档区前
 * {@value #MAX_ARCHIVE_ROWS} 条。
 *
 * <p><b>027 元信息</b>：{@code metadata} 载荷补充 {@code correlation_id} / {@code candidate_id} / {@code
 * source_run_id} / {@code source_session_id} / {@code category} / {@code expires_at} / {@code
 * confirmed_by} / {@code confirmed_at} / {@code created_at}，读取时解析 {@code id}、{@code score} 与 {@code
 * invalidated_at}。 缺这些字段的旧记录一律按「无过期、未作废」解析，与改动前行为完全一致。
 */
public class Mem0MemoryStore implements LongTermMemoryStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String PLATFORM_ADD_URI = "/v3/memories/add/";
  private static final String PLATFORM_GET_URI = "/v3/memories/";
  private static final String PLATFORM_SEARCH_URI = "/v3/memories/search/";
  private static final String PLATFORM_DELETE_URI = "/v3/memories/";

  private static final String OSS_ADD_URI = "/memories";
  private static final String OSS_GET_URI = "/memories";
  private static final String OSS_SEARCH_URI = "/search";
  private static final String OSS_DELETE_URI = "/memories";

  /** Platform 单页上限。 */
  private static final int PAGE_SIZE = 200;

  /** Platform 分页上限：防止异常大的记忆量把一次 load 拖成几十次请求。 */
  private static final int MAX_PAGES = 10;

  /** 归档区展示上限，对齐 SqliteMemoryStore。 */
  private static final int MAX_ARCHIVE_ROWS = 100;

  /** 检索候选数：多取再按 scope 过滤，避免归档条目被核心条目挤掉。 */
  private static final int SEARCH_TOP_K = 50;

  private static final String SCOPE_KEY = "scope";
  private static final String CID_KEY = "correlation_id";
  private static final String CANDIDATE_KEY = "candidate_id";
  private static final String RUN_KEY = "source_run_id";
  private static final String SESSION_KEY = "source_session_id";
  private static final String CATEGORY_KEY = "category";
  private static final String EXPIRES_KEY = "expires_at";
  private static final String CONFIRMED_BY_KEY = "confirmed_by";
  private static final String CONFIRMED_AT_KEY = "confirmed_at";
  private static final String CREATED_AT_KEY = "created_at";
  private static final String INVALIDATED_AT_KEY = "invalidated_at";
  private static final String INVALIDATED_BY_KEY = "invalidated_by";
  private static final String EXPIRED_MARK_FORMAT = "[已过期·待复核 expiredAt=%s] ";
  private static final String EXPIRED_CORE_NOTICE =
      "以下标注 [已过期·待复核] 的核心记忆已超过有效期，仅供核对参考，请勿作为当前有效事实直接执行，待授权用户更新或作废。";

  private final RestClient restClient;
  private final String userId;
  private final Mem0Mode mode;
  private final Clock clock;
  private final boolean probeEnabled;

  public Mem0MemoryStore(RestClient restClient, String userId, Mem0Mode mode) {
    this(restClient, userId, mode, Clock.systemUTC(), true);
  }

  public Mem0MemoryStore(
      RestClient restClient, String userId, Mem0Mode mode, Clock clock, boolean probeEnabled) {
    this.restClient = Objects.requireNonNull(restClient, "restClient 不能为空");
    this.userId = Objects.requireNonNull(userId, "userId 不能为空");
    this.mode = Objects.requireNonNull(mode, "mode 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.probeEnabled = probeEnabled;
  }

  @Override
  public void append(String content, MemoryScope scope, String profileName) {
    appendWithMetadata(content, scope, profileName, MemoryFactMetadata.empty());
  }

  @Override
  public String appendWithMetadata(
      String content, MemoryScope scope, String profileName, MemoryFactMetadata metadata) {
    Objects.requireNonNull(content, "content 不能为空");
    Objects.requireNonNull(scope, "scope 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("messages", List.of(Map.of("role", "user", "content", content)));
    body.put("user_id", userIdOf(profileName));
    body.put("metadata", metadataPayload(scope, metadata));
    body.put("infer", false);

    try {
      restClient.post().uri(addUri()).body(body).retrieve().toBodilessEntity();
    } catch (org.springframework.web.client.ResourceAccessException notSent) {
      // 连接建立失败 / 请求尚未发出：可确证未写入，交由确认服务安全回退 PENDING 并可重试。
      throw new com.sableos.core.memory.MemoryBackendUnavailableException("Mem0 后端不可达", notSent);
    }
    return metadata == null ? null : metadata.correlationId();
  }

  @Override
  public String load(String profileName) {
    Objects.requireNonNull(profileName, "profileName 不能为空");

    List<MemoryItem> all = fetchAll(profileName);
    Instant now = clock.instant();
    String core = renderCore(filterByScope(all, MemoryScope.CORE), now);
    String archive = renderArchive(filterByScope(all, MemoryScope.ARCHIVAL), now, MAX_ARCHIVE_ROWS);
    return (core + "\n" + archive).strip();
  }

  @Override
  public List<String> recallByKeyword(String keyword, String profileName) {
    Objects.requireNonNull(keyword, "keyword 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");

    JsonNode response =
        restClient
            .post()
            .uri(searchUri())
            .body(searchBody(keyword, profileName))
            .retrieve()
            .body(JsonNode.class);
    // 契约四：检索会跨 scope，必须在结果侧收一次，只留归档区，且排除过期 / 作废
    Instant now = clock.instant();
    return filterByScope(parseItems(response), MemoryScope.ARCHIVAL).stream()
        .filter(item -> !isSuppressed(item, now))
        .map(MemoryItem::memory)
        .filter(Objects::nonNull)
        .toList();
  }

  @Override
  public List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
    Objects.requireNonNull(profileName, "profileName 不能为空");
    List<MemoryEntryRecord> records = new ArrayList<>();
    for (MemoryItem item : fetchAll(profileName)) {
      String cid = metadataText(item, INVALIDATED_AT_KEY);
      if (!includeInvalidated && cid != null) {
        continue;
      }
      MemoryScope scope =
          scopeOf(item).equals(MemoryScope.CORE.name()) ? MemoryScope.CORE : MemoryScope.ARCHIVAL;
      records.add(
          new MemoryEntryRecord(
              item.id() == null ? fallbackId(profileName, scope, item) : item.id(),
              profileName,
              scope.toFactScope(),
              item.memory(),
              parseInstant(metadataText(item, CREATED_AT_KEY)),
              metadataOf(item),
              item.score()));
    }
    return List.copyOf(records);
  }

  @Override
  public MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
      String profileName, MemoryScope scope, String correlationId) {
    if (!probeEnabled) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("回查探针已禁用");
    }
    if (correlationId == null || correlationId.isBlank()) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("缺少关联键");
    }
    ProbeFetch result;
    try {
      result = fetchForProbe(profileName);
    } catch (RuntimeException networkFailure) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("读取 Mem0 记忆失败");
    }
    if (result.truncated()) {
      // 触及分页上限时无法证明「不存在」，一律保守返回 INDETERMINATE。
      return MemoryReconciliationProbe.ProbeResult.indeterminate("分页截断，无法证明写入证据不存在");
    }
    for (MemoryItem item : result.items()) {
      if (!scope.name().equals(scopeOf(item)) && !scopeOf(item).isBlank()) {
        continue;
      }
      if (correlationId.equals(metadataText(item, CID_KEY))) {
        return MemoryReconciliationProbe.ProbeResult.found(
            item.id() == null ? metadataText(item, CID_KEY) : item.id());
      }
    }
    return MemoryReconciliationProbe.ProbeResult.notFound();
  }

  @Override
  public boolean invalidateEntry(
      String profileName, String entryId, String operatorId, Instant invalidatedAt) {
    if (entryId == null || entryId.isBlank()) {
      return false;
    }
    List<MemoryItem> owned;
    try {
      owned = fetchAll(profileName);
    } catch (RuntimeException networkFailure) {
      return false;
    }
    boolean belongs = owned.stream().anyMatch(item -> entryId.equals(item.id()));
    if (!belongs) {
      // 非本 Agent 归属（或不存在）：拒绝作废，避免跨 Agent 影响。
      return false;
    }
    restClient.delete().uri(deleteUri(entryId)).retrieve().toBodilessEntity();
    return true;
  }

  private String addUri() {
    return mode == Mem0Mode.PLATFORM ? PLATFORM_ADD_URI : OSS_ADD_URI;
  }

  private String searchUri() {
    return mode == Mem0Mode.PLATFORM ? PLATFORM_SEARCH_URI : OSS_SEARCH_URI;
  }

  private String deleteUri(String entryId) {
    String base = mode == Mem0Mode.PLATFORM ? PLATFORM_DELETE_URI : OSS_DELETE_URI;
    return base.endsWith("/") ? base + entryId + "/" : base + "/" + entryId;
  }

  private Map<String, Object> searchBody(String keyword, String profileName) {
    if (mode == Mem0Mode.PLATFORM) {
      return Map.of(
          "query", keyword,
          "filters", Map.of("user_id", userIdOf(profileName)),
          "top_k", SEARCH_TOP_K);
    }
    // OSS 的实体 ID 在顶层，且不接受 Platform 的 filters/top_k 形状
    return Map.of("query", keyword, "user_id", userIdOf(profileName));
  }

  private Map<String, Object> metadataPayload(MemoryScope scope, MemoryFactMetadata metadata) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(SCOPE_KEY, scope.name());
    payload.put(CREATED_AT_KEY, clock.instant().toString());
    if (metadata == null) {
      return payload;
    }
    putIfPresent(payload, CID_KEY, metadata.correlationId());
    putIfPresent(payload, CANDIDATE_KEY, metadata.candidateId());
    putIfPresent(payload, RUN_KEY, metadata.sourceRunId());
    putIfPresent(payload, SESSION_KEY, metadata.sourceSessionId());
    putIfPresent(
        payload, CATEGORY_KEY, metadata.category() == null ? null : metadata.category().name());
    putIfPresent(
        payload,
        EXPIRES_KEY,
        metadata.expiresAt() == null ? null : metadata.expiresAt().toString());
    putIfPresent(payload, CONFIRMED_BY_KEY, metadata.confirmedBy());
    putIfPresent(
        payload,
        CONFIRMED_AT_KEY,
        metadata.confirmedAt() == null ? null : metadata.confirmedAt().toString());
    putIfPresent(
        payload,
        INVALIDATED_AT_KEY,
        metadata.invalidatedAt() == null ? null : metadata.invalidatedAt().toString());
    putIfPresent(payload, INVALIDATED_BY_KEY, metadata.invalidatedBy());
    return payload;
  }

  private static void putIfPresent(Map<String, Object> payload, String key, String value) {
    if (value != null) {
      payload.put(key, value);
    }
  }

  private List<MemoryItem> fetchAll(String profileName) {
    return mode == Mem0Mode.PLATFORM ? fetchPlatform(profileName) : fetchOss(profileName);
  }

  private ProbeFetch fetchForProbe(String profileName) {
    if (mode == Mem0Mode.PLATFORM) {
      return fetchPlatformForProbe(profileName);
    }
    return fetchOssForProbe(profileName);
  }

  /** Platform：POST + filters + page/page_size，响应为分页信封。 */
  private List<MemoryItem> fetchPlatform(String profileName) {
    return fetchPlatformForProbe(profileName).items();
  }

  private ProbeFetch fetchPlatformForProbe(String profileName) {
    List<MemoryItem> items = new ArrayList<>();
    for (int page = 1; page <= MAX_PAGES; page++) {
      int currentPage = page;
      JsonNode envelope =
          restClient
              .post()
              .uri(
                  uriBuilder ->
                      uriBuilder
                          .path(PLATFORM_GET_URI)
                          .queryParam("page", currentPage)
                          .queryParam("page_size", PAGE_SIZE)
                          .build())
              .body(Map.of("filters", Map.of("user_id", userIdOf(profileName))))
              .retrieve()
              .body(JsonNode.class);
      List<MemoryItem> pageItems = parseItems(envelope);
      if (pageItems.isEmpty()) {
        return new ProbeFetch(items, false);
      }
      items.addAll(pageItems);
      if (envelope.path("next").isNull() || items.size() >= envelope.path("count").asInt(0)) {
        return new ProbeFetch(items, false);
      }
      if (page == MAX_PAGES) {
        // 用满页数仍有下一页：数据被截断，探针不能据此断言「不存在」。
        return new ProbeFetch(items, true);
      }
    }
    return new ProbeFetch(items, false);
  }

  /** OSS：GET + user_id 查询，响应为数组（或带 results 的对象）。 */
  private List<MemoryItem> fetchOss(String profileName) {
    return fetchOssForProbe(profileName).items();
  }

  /**
   * OSS 探针抓取：按 {@code page/page_size} 分页拉取并统计是否触顶。
   *
   * <p><b>为什么必须分页</b>：OSS server 默认对 {@code GET /memories} 分页，单次请求只返回首页；若不分页就断言 {@code
   * NOT_FOUND}，会把「在后续页里」的已写入事实误判为未写，触发盲目追加（违反 TC-027-05 与 §C-027 ③）。
   */
  private ProbeFetch fetchOssForProbe(String profileName) {
    List<MemoryItem> items = new ArrayList<>();
    for (int page = 1; page <= MAX_PAGES; page++) {
      int currentPage = page;
      JsonNode response =
          restClient
              .get()
              .uri(
                  uriBuilder ->
                      uriBuilder
                          .path(OSS_GET_URI)
                          .queryParam("user_id", userIdOf(profileName))
                          .queryParam("page", currentPage)
                          .queryParam("page_size", PAGE_SIZE)
                          .build())
              .retrieve()
              .body(JsonNode.class);
      List<MemoryItem> pageItems = parseItems(response);
      if (pageItems.isEmpty()) {
        return new ProbeFetch(items, false);
      }
      items.addAll(pageItems);
      if (pageItems.size() < PAGE_SIZE) {
        return new ProbeFetch(items, false);
      }
      if (page == MAX_PAGES) {
        return new ProbeFetch(items, true);
      }
    }
    return new ProbeFetch(items, false);
  }

  /** 兼容三种响应壳：裸数组、{@code {results:[...]}}、{@code {memories:[...]}}。 */
  private static List<MemoryItem> parseItems(JsonNode response) {
    if (response == null || response.isNull()) {
      return List.of();
    }
    JsonNode array = response;
    if (!response.isArray()) {
      array = response.has("results") ? response.path("results") : response.path("memories");
    }
    if (!array.isArray()) {
      return List.of();
    }
    return MAPPER.convertValue(array, new TypeReference<List<MemoryItem>>() {});
  }

  /** Mem0 侧按 user_id 隔离记忆：整个 SableOS 实例固定前缀 {@code sableos}，Profile 作为后缀。 */
  private String userIdOf(String profileName) {
    return userId + ":" + profileName;
  }

  /** 按写入时 metadata 里的 scope 分拣 core / archival。 */
  private List<MemoryItem> filterByScope(List<MemoryItem> items, MemoryScope scope) {
    String target = scope.name();
    return items.stream().filter(item -> target.equals(scopeOf(item))).toList();
  }

  private static String scopeOf(MemoryItem item) {
    return item.metadata() == null ? "" : item.metadata().path(SCOPE_KEY).asText("");
  }

  private static String metadataText(MemoryItem item, String key) {
    if (item.metadata() == null || !item.metadata().hasNonNull(key)) {
      return null;
    }
    return item.metadata().path(key).asText(null);
  }

  private static MemoryFactMetadata metadataOf(MemoryItem item) {
    return new MemoryFactMetadata(
        metadataText(item, CANDIDATE_KEY),
        metadataText(item, CID_KEY),
        metadataText(item, RUN_KEY),
        metadataText(item, SESSION_KEY),
        parseCategory(metadataText(item, CATEGORY_KEY)),
        parseInstant(metadataText(item, EXPIRES_KEY)),
        metadataText(item, CONFIRMED_BY_KEY),
        parseInstant(metadataText(item, CONFIRMED_AT_KEY)),
        parseInstant(metadataText(item, INVALIDATED_AT_KEY)),
        metadataText(item, INVALIDATED_BY_KEY));
  }

  private static MemoryCategory parseCategory(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return MemoryCategory.valueOf(value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  private static Instant parseInstant(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(value);
    } catch (RuntimeException malformed) {
      return null;
    }
  }

  /** 归档区有效性：已作废或已过期一律不注入。 */
  private static boolean isSuppressed(MemoryItem item, Instant now) {
    if (metadataText(item, INVALIDATED_AT_KEY) != null) {
      return true;
    }
    Instant expiresAt = parseInstant(metadataText(item, EXPIRES_KEY));
    return expiresAt != null && !expiresAt.isAfter(now);
  }

  private static boolean isExpired(MemoryItem item, Instant now) {
    Instant expiresAt = parseInstant(metadataText(item, EXPIRES_KEY));
    return expiresAt != null && !expiresAt.isAfter(now);
  }

  /** 核心区：永不截断；已作废不注入；已过期保留原文并标注。 */
  private String renderCore(List<MemoryItem> items, Instant now) {
    List<String> rendered = new ArrayList<>(items.size());
    boolean anyExpired = false;
    for (MemoryItem item : items) {
      if (metadataText(item, INVALIDATED_AT_KEY) != null) {
        continue;
      }
      if (isExpired(item, now)) {
        anyExpired = true;
        rendered.add(
            String.format(EXPIRED_MARK_FORMAT, metadataText(item, EXPIRES_KEY)) + item.memory());
      } else if (item.memory() != null) {
        rendered.add(item.memory());
      }
    }
    if (anyExpired) {
      rendered.add(0, EXPIRED_CORE_NOTICE);
    }
    return String.join("\n", rendered);
  }

  /** 归档区：已作废或已过期一律不注入。 */
  private String renderArchive(List<MemoryItem> items, Instant now, int limit) {
    List<String> rendered = new ArrayList<>();
    for (MemoryItem item : items) {
      if (rendered.size() >= limit) {
        break;
      }
      if (isSuppressed(item, now) || item.memory() == null) {
        continue;
      }
      rendered.add(item.memory());
    }
    return String.join("\n", rendered);
  }

  private static String fallbackId(String profileName, MemoryScope scope, MemoryItem item) {
    return "mem0_"
        + Integer.toHexString((profileName + ":" + scope.name() + ":" + item.memory()).hashCode());
  }

  /** 探针抓取结果：条目是否因分页上限被截断。 */
  private record ProbeFetch(List<MemoryItem> items, boolean truncated) {}

  /** Mem0 单条记忆；未知字段由 Jackson 忽略。 */
  record MemoryItem(String id, String memory, JsonNode metadata, Double score) {}
}
