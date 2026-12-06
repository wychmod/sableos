package com.sableos.storage.preflight;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.preflight.PlannedChannelView;
import com.sableos.core.preflight.PreflightConfigSource;
import com.sableos.core.preflight.PreflightDetails;
import com.sableos.core.preflight.PreflightPreview;
import com.sableos.core.preflight.PreflightRun;
import com.sableos.core.preflight.PreflightStore;
import com.sableos.core.preflight.SourceStatus;
import com.sableos.core.preflight.SourceView;
import com.sableos.core.preflight.TestDeliveryResult;
import com.sableos.core.preflight.TestDeliveryStatus;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link PreflightStore} 的 JPA 实现（030）。
 *
 * <p>写路径全部走短事务：投递资格与结果收敛只能经条件更新，影响行数即结论，绝不先读后写。 进程重启后的 {@code IN_PROGRESS} 由 {@link
 * #markUnfinishedDeliveriesUnknown()} 收敛为 {@code UNKNOWN}，不会再次发起请求。
 */
public class JpaPreflightStore implements PreflightStore {

  /** {@code details_json} 容量上限：只放安全来源与计划渠道摘要，防止异常输入撑爆列。 */
  static final int DETAILS_JSON_MAX_CHARS = 16 * 1024;

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<List<SourceRow>> SOURCE_ROWS = new TypeReference<>() {};
  private static final TypeReference<List<ChannelRow>> CHANNEL_ROWS = new TypeReference<>() {};
  private static final String RESTART_REASON = "RESTART_INTERRUPTED";

  private final PreflightRunRepository repository;
  private final TransactionTemplate requiresNew;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 与事务管理器都是注入的 Spring 协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaPreflightStore(
      PreflightRunRepository repository, PlatformTransactionManager transactionManager) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
    this.requiresNew = new TransactionTemplate(transactionManager);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public void insert(PreflightRun run) {
    Objects.requireNonNull(run, "run 不能为空");
    // 必须沿用调用方事务：生产受理端口把 018 runs 与 V18 扩展行放在同一事务里，
    // 这里另开 REQUIRES_NEW 会让扩展行先提交、运行回滚后留下孤立报告。
    PreflightRunEntity entity = toEntity(run);
    entity.insertAsNew();
    repository.saveAndFlush(entity);
  }

  @Override
  public Optional<PreflightRun> findByRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return Optional.empty();
    }
    return repository.findById(runId).map(JpaPreflightStore::toRun);
  }

  @Override
  public void updatePreview(String runId, PreflightPreview preview, Instant observedAt) {
    updateReport(runId, preview, PreflightDetails.EMPTY, observedAt);
  }

  @Override
  public void updateReport(
      String runId, PreflightPreview preview, PreflightDetails details, Instant observedAt) {
    if (runId == null || runId.isBlank()) {
      return;
    }
    String text = preview == null ? null : preview.text();
    boolean truncated = preview != null && preview.truncated();
    String detailsJson = serializeDetails(details);
    Instant now = observedAt == null ? Instant.now() : observedAt;
    requiresNew.executeWithoutResult(
        status -> repository.updateReport(runId, text, truncated, detailsJson, now));
  }

  @Override
  public boolean claimTestDelivery(
      String runId, String toolCallId, String targetAlias, Instant now) {
    if (runId == null || runId.isBlank()) {
      return false;
    }
    Instant effective = now == null ? Instant.now() : now;
    Integer rows =
        requiresNew.execute(
            status -> repository.claimTestDelivery(runId, toolCallId, targetAlias, effective));
    return rows != null && rows == 1;
  }

  @Override
  public boolean recordTestDeliveryWithoutSend(
      String runId, String toolCallId, TestDeliveryResult result) {
    if (runId == null || result == null || result.status() == null) {
      return false;
    }
    String status = result.status().name();
    // 未发送路径只允许收敛到 SIMULATED / FAILED；其它状态视为调用方错误，直接拒绝。
    if (!TestDeliveryStatus.SIMULATED.name().equals(status)
        && !TestDeliveryStatus.FAILED.name().equals(status)) {
      throw new IllegalArgumentException("未发送的投递只能收敛为 SIMULATED 或 FAILED");
    }
    Instant now = Instant.now();
    Integer rows =
        requiresNew.execute(
            tx ->
                repository.recordTestDeliveryWithoutSend(
                    runId,
                    status,
                    result.toolCallId(),
                    result.targetAlias(),
                    result.reason(),
                    now));
    return rows != null && rows == 1;
  }

  @Override
  public void settleTestDelivery(String runId, String toolCallId, TestDeliveryResult result) {
    if (runId == null || result == null || result.status() == null) {
      return;
    }
    TestDeliveryStatus status = result.status();
    if (status == TestDeliveryStatus.NOT_REQUESTED || status == TestDeliveryStatus.IN_PROGRESS) {
      throw new IllegalArgumentException("实际投递只能收敛为 DELIVERED / FAILED / UNKNOWN / SIMULATED");
    }
    Instant now = Instant.now();
    requiresNew.executeWithoutResult(
        tx -> repository.settleTestDelivery(runId, status.name(), result.reason(), now));
  }

  /**
   * 启动对账：把上个进程遗留的 {@code IN_PROGRESS} 收敛为 {@code UNKNOWN}。
   *
   * @return 收敛行数
   */
  @Override
  public int reconcileUnfinishedDeliveries() {
    Integer rows =
        requiresNew.execute(
            status -> repository.markUnfinishedDeliveryUnknown(RESTART_REASON, Instant.now()));
    return rows == null ? 0 : rows;
  }

  private static PreflightRunEntity toEntity(PreflightRun run) {
    PreflightRunEntity entity = new PreflightRunEntity();
    entity.setRunId(run.runId());
    entity.setConfigVersion(run.configVersion());
    entity.setConfigObservedAt(run.configObservedAt());
    entity.setConfigSource(run.configSource().name());
    entity.setPolicyRevision(run.policyRevision());
    entity.setPreviewText(run.preview().text());
    entity.setPreviewTruncated(run.preview().truncated());
    entity.setDetailsJson(serializeDetails(run.details()));
    TestDeliveryResult delivery = run.testDelivery();
    entity.setTestDeliveryStatus(delivery.status().name());
    entity.setTestDeliveryCallId(delivery.toolCallId());
    entity.setTestDeliveryTargetAlias(delivery.targetAlias());
    entity.setTestDeliveryReason(delivery.reason());
    entity.setTestDeliveryAt(
        delivery.status() == TestDeliveryStatus.NOT_REQUESTED ? null : run.updatedAt());
    entity.setUpdatedAt(run.updatedAt());
    return entity;
  }

  private static PreflightRun toRun(PreflightRunEntity entity) {
    return new PreflightRun(
        entity.getRunId(),
        entity.getConfigVersion(),
        entity.getConfigObservedAt(),
        configSource(entity.getConfigSource()),
        entity.getPolicyRevision(),
        new PreflightPreview(entity.getPreviewText(), entity.isPreviewTruncated()),
        parseDetails(entity.getDetailsJson()),
        new TestDeliveryResult(
            deliveryStatus(entity.getTestDeliveryStatus()),
            entity.getTestDeliveryCallId(),
            entity.getTestDeliveryTargetAlias(),
            entity.getTestDeliveryReason()),
        entity.getUpdatedAt());
  }

  private static PreflightConfigSource configSource(String value) {
    if (value == null || value.isBlank()) {
      return PreflightConfigSource.REGISTERED;
    }
    for (PreflightConfigSource source : PreflightConfigSource.values()) {
      if (source.name().equals(value.trim())) {
        return source;
      }
    }
    return PreflightConfigSource.REGISTERED;
  }

  private static TestDeliveryStatus deliveryStatus(String value) {
    if (value == null || value.isBlank()) {
      return TestDeliveryStatus.NOT_REQUESTED;
    }
    for (TestDeliveryStatus status : TestDeliveryStatus.values()) {
      if (status.name().equals(value.trim())) {
        return status;
      }
    }
    return TestDeliveryStatus.UNKNOWN;
  }

  static String serializeDetails(PreflightDetails details) {
    PreflightDetails effective = details == null ? PreflightDetails.EMPTY : details;
    List<SourceRow> sources = new ArrayList<>(effective.sources().size());
    for (SourceView view : effective.sources()) {
      sources.add(
          new SourceRow(
              view.toolCallId(),
              view.source(),
              view.status() == null ? SourceStatus.FAILED.name() : view.status().name()));
    }
    List<ChannelRow> channels = new ArrayList<>(effective.plannedChannels().size());
    for (PlannedChannelView view : effective.plannedChannels()) {
      channels.add(new ChannelRow(view.toolCallId(), view.channel(), view.type()));
    }
    try {
      String json =
          MAPPER.writeValueAsString(new DetailsRow(sources, channels, effective.stepsTruncated()));
      if (json.length() <= DETAILS_JSON_MAX_CHARS) {
        return json;
      }
      // 超限时退化为「只保留截断标志」：报告仍可区分曾发生截断，绝不写入半截 JSON。
      return MAPPER.writeValueAsString(new DetailsRow(List.of(), List.of(), true));
    } catch (JsonProcessingException e) {
      return "{\"sources\":[],\"plannedChannels\":[],\"stepsTruncated\":true}";
    }
  }

  static PreflightDetails parseDetails(String json) {
    if (json == null || json.isBlank()) {
      return PreflightDetails.EMPTY;
    }
    try {
      DetailsRow row = MAPPER.readValue(json, DetailsRow.class);
      if (row == null) {
        return PreflightDetails.EMPTY;
      }
      List<SourceView> sources = new ArrayList<>();
      if (row.sources() != null) {
        for (SourceRow source : row.sources()) {
          sources.add(
              new SourceView(source.toolCallId(), source.source(), sourceStatus(source.status())));
        }
      }
      List<PlannedChannelView> channels = new ArrayList<>();
      if (row.plannedChannels() != null) {
        for (ChannelRow channel : row.plannedChannels()) {
          channels.add(
              new PlannedChannelView(channel.toolCallId(), channel.channel(), channel.type()));
        }
      }
      return new PreflightDetails(sources, channels, row.stepsTruncated());
    } catch (JsonProcessingException | IllegalArgumentException ignored) {
      return new PreflightDetails(List.of(), List.of(), true);
    }
  }

  private static SourceStatus sourceStatus(String value) {
    if (value == null) {
      return SourceStatus.FAILED;
    }
    return SourceStatus.READ.name().equals(value.trim()) ? SourceStatus.READ : SourceStatus.FAILED;
  }

  /** {@code details_json} 的线格式：字段名短、只放安全摘要。 */
  record DetailsRow(
      List<SourceRow> sources, List<ChannelRow> plannedChannels, boolean stepsTruncated) {}

  record SourceRow(String toolCallId, String source, String status) {}

  record ChannelRow(String toolCallId, String channel, String type) {}

  static boolean isNotRequested(String status) {
    return status == null || TestDeliveryStatus.NOT_REQUESTED.name().equals(status);
  }
}
