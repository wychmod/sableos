package com.sableos.storage;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.Usage;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.SessionAuditReader;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import java.util.List;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

/**
 * 按会话 / traceId 分页读取审计的 JPA 实现（审计查询 P1）。
 *
 * <p>分页完全在 SQL 侧完成：每页固定按 {@code id DESC} 取 {@code limit + 1} 条，多出的一条只用于判定 {@code hasMore}，不会出现在
 * 结果里；游标条件是 {@code id < beforeId}，因此同一秒内写入的多条记录既不重复也不遗漏。映射口径与 {@link JpaRunAuditReader}
 * 完全一致（错误文本读出时脱敏、枚举解析容错），避免同一行在两个入口下呈现不同形状。
 *
 * <p><b>为什么本类标 {@code @Repository}</b>：它的依赖只有两个仓库与一个可选脱敏器，{@code JpaWorkOrderStore} 已有同类先例； 脱敏器用
 * {@link ObjectProvider} 取（缺失时退回空规则），因此 storage 模块自身的 Spring 测试上下文（无 {@code SensitiveDataSanitizer}
 * bean）也能装配，不影响 018 的装配根。
 */
@Repository
public class JpaSessionAuditReader implements SessionAuditReader {

  private static final Sort ID_DESC = Sort.by(Sort.Direction.DESC, "id");

  private final LlmCallRepository llmCalls;
  private final ToolInvocationRepository toolInvocations;
  private final SensitiveDataSanitizer sanitizer;

  /** Spring 装配入口：脱敏器可选（storage 模块测试上下文里没有这个 bean）。 */
  @Autowired
  public JpaSessionAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      ObjectProvider<SensitiveDataSanitizer> sanitizer) {
    this(llmCalls, toolInvocations, sanitizer.getIfAvailable());
  }

  /** 直接构造入口（单元测试与显式装配）：{@code sanitizer} 为 null 时退回空规则。 */
  public JpaSessionAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      SensitiveDataSanitizer sanitizer) {
    this.llmCalls = llmCalls;
    // 保留显式构造入口：装配根与单测都直接 new，无需经过 ObjectProvider。
    this.toolInvocations = toolInvocations;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
  }

  @Override
  public AuditPage readBySessionId(String sessionId, AuditQuery llmQuery, AuditQuery toolQuery) {
    requireKey(sessionId, "sessionId");
    AuditSlice<RunAuditReader.LlmCallAuditRecord> llm =
        page(
            llmQuery,
            cursor ->
                cursor == null
                    ? llmCalls.findBySessionIdOrderByIdDesc(sessionId, pageable(llmQuery))
                    : llmCalls.findBySessionIdAndIdLessThanOrderByIdDesc(
                        sessionId, cursor, pageable(llmQuery)),
            LlmCall::getId,
            this::toLlm);
    AuditSlice<RunAuditReader.ToolInvocationAuditRecord> tools =
        page(
            toolQuery,
            cursor ->
                cursor == null
                    ? toolInvocations.findBySessionIdOrderByIdDesc(sessionId, pageable(toolQuery))
                    : toolInvocations.findBySessionIdAndIdLessThanOrderByIdDesc(
                        sessionId, cursor, pageable(toolQuery)),
            ToolInvocation::getId,
            this::toTool);
    return new AuditPage(llm, tools, AuditUsage.aggregate(llm.items()));
  }

  @Override
  public AuditPage readByTraceId(String traceId, AuditQuery llmQuery, AuditQuery toolQuery) {
    requireKey(traceId, "traceId");
    AuditSlice<RunAuditReader.LlmCallAuditRecord> llm =
        page(
            llmQuery,
            cursor ->
                cursor == null
                    ? llmCalls.findByTraceIdOrderByIdDesc(traceId, pageable(llmQuery))
                    : llmCalls.findByTraceIdAndIdLessThanOrderByIdDesc(
                        traceId, cursor, pageable(llmQuery)),
            LlmCall::getId,
            this::toLlm);
    AuditSlice<RunAuditReader.ToolInvocationAuditRecord> tools =
        page(
            toolQuery,
            cursor ->
                cursor == null
                    ? toolInvocations.findByTraceIdOrderByIdDesc(traceId, pageable(toolQuery))
                    : toolInvocations.findByTraceIdAndIdLessThanOrderByIdDesc(
                        traceId, cursor, pageable(toolQuery)),
            ToolInvocation::getId,
            this::toTool);
    return new AuditPage(llm, tools, AuditUsage.aggregate(llm.items()));
  }

  /**
   * 执行一次游标分页：取 {@code limit + 1} 条，多出来的一条只用于判定 {@code hasMore}。
   *
   * @param query 分页条件
   * @param fetch 按游标取实体（游标为 null 表示首页）
   * @param idOf 实体主键提取（用作下一页游标）
   * @param mapper 实体到审计记录的映射
   */
  private static <E, R> AuditSlice<R> page(
      AuditQuery query,
      Function<Long, List<E>> fetch,
      Function<E, Long> idOf,
      Function<E, R> mapper) {
    List<E> rows = fetch.apply(query.beforeId());
    boolean hasMore = rows.size() > query.limit();
    List<E> visible = hasMore ? rows.subList(0, query.limit()) : rows;
    List<R> items = visible.stream().map(mapper).toList();
    // 游标取本页最后一条返回记录的 id（有下一页时必然存在）。调用方按可见性过滤后仍沿用它，
    // 因为它是「下一页从哪继续」的稳定锚点，不会让分页停在原地重复取同一页。
    Long nextCursor = hasMore ? idOf.apply(visible.get(visible.size() - 1)) : null;
    return new AuditSlice<>(items, hasMore, nextCursor);
  }

  private static Pageable pageable(AuditQuery query) {
    return PageRequest.of(0, query.limit() + 1, ID_DESC);
  }

  private static void requireKey(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " 不能为空");
    }
  }

  private RunAuditReader.LlmCallAuditRecord toLlm(LlmCall call) {
    Usage usage = null;
    if (call.getPromptTokens() != null
        || call.getCompletionTokens() != null
        || call.getTotalTokens() != null
        || call.getCacheReadTokens() != null
        || call.getCacheWriteTokens() != null) {
      usage =
          new Usage(
              call.getPromptTokens(),
              call.getCompletionTokens(),
              call.getTotalTokens(),
              call.getCacheReadTokens(),
              call.getCacheWriteTokens());
    }
    return new RunAuditReader.LlmCallAuditRecord(
        call.getId(),
        call.getSessionId(),
        call.getRunId(),
        RunAuditReader.associationAvailable(call.getRunId()),
        call.getAttemptIndex(),
        call.getProvider(),
        call.getModel(),
        usage,
        call.getTraceId(),
        call.isSuccess(),
        sanitize(call.getErrorMessage()),
        call.getDurationMs(),
        call.getCreatedAt(),
        parseEnum(FinishReason.class, call.getFinishReason()),
        parseEnum(FailureCategory.class, call.getFailureCategory()),
        parseEnum(RecoveryAction.class, call.getRecoveryAction()));
  }

  private RunAuditReader.ToolInvocationAuditRecord toTool(ToolInvocation invocation) {
    boolean minimized = ToolAuditArgumentMinimizer.isMinimized(invocation.getInputJson());
    return new RunAuditReader.ToolInvocationAuditRecord(
        invocation.getId(),
        invocation.getSessionId(),
        invocation.getRunId(),
        RunAuditReader.associationAvailable(invocation.getRunId()),
        invocation.getToolCallId(),
        invocation.getExecutionMode(),
        invocation.getToolName(),
        invocation.isSuccess(),
        sanitize(invocation.getErrorMessage()),
        invocation.getDurationMs(),
        invocation.getTraceId(),
        invocation.getCreatedAt(),
        minimized,
        // 048：与 JpaRunAuditReader 同一口径——只回填最小化行，且读出时再脱敏一遍。
        minimized ? sanitize(invocation.getInputJson()) : null);
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  private String sanitize(String value) {
    if (value == null) {
      return null;
    }
    return sanitizer.sanitize(value).text();
  }
}
