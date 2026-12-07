package com.sableos.core.run;

import com.sableos.core.provider.Usage;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/**
 * 按会话或 traceId 分页读取模型 / 工具审计（审计查询 P1）。
 *
 * <p>与 {@link RunAuditReader} 同层：{@code llm_calls} 与 {@code tool_invocations} 一直按 {@code
 * session_id} 落库， 本接口补上「按会话」与「按 traceId」两个查询维度的分页读取口径。实现见 {@code
 * com.sableos.storage.JpaSessionAuditReader}；core 不依赖 storage，依赖方向保持不变。
 *
 * <p><b>游标语义</b>：两个审计列表各自独立分页，排序固定为 {@code id DESC}。{@code beforeId} 为上一页返回的 {@code
 * nextCursor}（即上次返回的最后一条 {@code id}），本页只返回 {@code id} 严格小于它的记录——因此同一秒（甚至同一毫秒）写入的多条记录
 * 不会因时间戳相等而重复或遗漏。{@code hasMore} 为真时 {@code nextCursor} 非空。
 */
public interface SessionAuditReader {

  /** 单页条数上限：一次最多取 200 条，避免把整表审计拖进内存。 */
  int MAX_LIMIT = 200;

  /** 缺省单页条数。 */
  int DEFAULT_LIMIT = 50;

  /**
   * 按会话读取一页模型审计与工具审计。
   *
   * @param sessionId 会话标识（{@code llm_calls.session_id} / {@code tool_invocations.session_id}）
   * @param llmQuery 模型审计分页条件
   * @param toolQuery 工具审计分页条件
   * @return 两个分页切片与本次返回模型审计的用量汇总
   */
  AuditPage readBySessionId(String sessionId, AuditQuery llmQuery, AuditQuery toolQuery);

  /**
   * 按链路标识读取一页模型审计与工具审计。
   *
   * @param traceId 链路标识（{@code trace_id} 列）
   * @param llmQuery 模型审计分页条件
   * @param toolQuery 工具审计分页条件
   * @return 两个分页切片与本次返回模型审计的用量汇总
   */
  AuditPage readByTraceId(String traceId, AuditQuery llmQuery, AuditQuery toolQuery);

  /**
   * 单个审计列表的分页条件。
   *
   * @param limit 单页条数，取值 {@code 1..MAX_LIMIT}
   * @param beforeId 游标：只返回 {@code id} 严格小于该值的记录；首页传 {@code null}
   */
  record AuditQuery(int limit, Long beforeId) {

    public AuditQuery {
      if (limit < 1 || limit > MAX_LIMIT) {
        throw new IllegalArgumentException("limit 必须在 1.." + MAX_LIMIT + " 之间");
      }
      if (beforeId != null && beforeId < 1L) {
        throw new IllegalArgumentException("before 必须为正整数");
      }
    }
  }

  /**
   * 一个审计列表的分页切片。
   *
   * @param items 本页记录（按 {@code id DESC}）
   * @param hasMore 是否还有更早的记录
   * @param nextCursor 下一页游标；仅 {@code hasMore} 为真时非空，取值是本页最后一条（最后扫描到的一条）的 {@code id}
   * @param <T> 审计记录类型
   */
  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification = "列表在紧凑构造器里复制为不可变 List，记录本身不持有调用方的可变集合。")
  record AuditSlice<T>(List<T> items, boolean hasMore, Long nextCursor) {

    public AuditSlice {
      items = items == null ? List.of() : List.copyOf(items);
    }

    /** 空切片：无记录且无下一页。 */
    public static <T> AuditSlice<T> empty() {
      return new AuditSlice<>(List.of(), false, null);
    }
  }

  /**
   * 一次分页查询的完整结果。
   *
   * @param llmCalls 模型审计切片
   * @param toolInvocations 工具审计切片
   * @param usage 本次返回模型审计的用量汇总（只统计返回的这一页）
   */
  record AuditPage(
      AuditSlice<RunAuditReader.LlmCallAuditRecord> llmCalls,
      AuditSlice<RunAuditReader.ToolInvocationAuditRecord> toolInvocations,
      AuditUsage usage) {}

  /**
   * 一页模型审计的 token 用量汇总。
   *
   * <p><b>三态口径</b>：字段为 {@code null} 表示本页没有任何记录提供该指标（不可用）；{@code 0} 表示记录明确返回零；正数为求和结果。
   * 汇总只覆盖本页返回的记录，且只对 {@link Usage} 非空的记录求和；只要其中一条记录对该指标返回 {@code null}，该指标即判为不可用（不 把未知当 0 相加）。缓存读写是
   * {@code promptTokens} 的分解子口径，<b>绝不</b>再加回 {@code promptTokens} 或 {@code totalTokens}。
   *
   * @param promptTokens 输入 token 合计（含缓存部分）；不可用为 null
   * @param completionTokens 输出 token 合计；不可用为 null
   * @param totalTokens 总 token 合计；不可用为 null
   * @param cacheReadTokens 缓存读取 token 合计；不可用为 null
   * @param cacheWriteTokens 缓存写入 token 合计；不可用为 null
   * @param llmCallCount 本页模型审计条数（含失败调用）
   */
  record AuditUsage(
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      Integer cacheReadTokens,
      Integer cacheWriteTokens,
      int llmCallCount) {

    /**
     * 对一页模型审计汇总用量。
     *
     * <p>口径与单次运行的 {@code SingleRunUsage} 一致：{@code llmCallCount}
     * 含失败尝试；只对<b>成功</b>调用求和（失败调用的用量本身不可信）； 一条成功调用缺少某个指标（及其后所有成功调用）会让该指标判为不可用，而不是把未知当 0
     * 相加；本页没有成功调用时所有指标为 null。
     *
     * @param calls 本页模型审计（可为 null）
     * @return 三态用量汇总
     */
    public static AuditUsage aggregate(Collection<RunAuditReader.LlmCallAuditRecord> calls) {
      List<Usage> measured = new ArrayList<>();
      int count = 0;
      if (calls != null) {
        for (RunAuditReader.LlmCallAuditRecord call : calls) {
          if (call == null) {
            continue;
          }
          count++;
          if (call.success()) {
            measured.add(
                call.usage() == null ? new Usage(null, null, null, null, null) : call.usage());
          }
        }
      }
      return new AuditUsage(
          sum(measured, Usage::promptTokens),
          sum(measured, Usage::completionTokens),
          sum(measured, Usage::totalTokens),
          sum(measured, Usage::cacheReadTokens),
          sum(measured, Usage::cacheWriteTokens),
          count);
    }

    private static Integer sum(List<Usage> usages, Function<Usage, Integer> metric) {
      if (usages.isEmpty()) {
        return null;
      }
      long total = 0L;
      for (Usage usage : usages) {
        Integer value = metric.apply(usage);
        if (value == null || value < 0) {
          return null;
        }
        total += value;
        if (total > Integer.MAX_VALUE) {
          return null;
        }
      }
      return (int) total;
    }
  }
}
