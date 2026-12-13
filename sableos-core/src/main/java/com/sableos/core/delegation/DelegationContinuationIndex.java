package com.sableos.core.delegation;

import com.sableos.core.security.Principal;
import java.time.Instant;
import java.util.List;

/**
 * 054：只读子会话的续派候选查询。
 *
 * <p>按主会话维护运行期内存索引（有界、启动不预热、索引缺失即回查数据库），返回该主会话下**已完成的只读工单**， 供主 Agent 用来源工单编号提交追问。索引只服务列表，续派本身仍以
 * {@code work_orders} 为唯一裁决点。
 */
public interface DelegationContinuationIndex {

  /**
   * 列出该父会话下可续派的候选（已完成的只读工单），按完成时间倒序。
   *
   * <p>已认证但无权查看该父会话时抛 403；父会话不可见 / 不存在时按空列表返回，不泄露会话是否存在。
   *
   * @param principal 调用主体
   * @param parentSessionId 父会话标识
   * @return 候选视图；没有可续派工单时为空列表
   */
  List<ContinuationView> listContinuationCandidates(Principal principal, String parentSessionId);

  /**
   * 一个可续派的子会话视图。只含引用与脱敏摘要，不含子会话原始历史。
   *
   * @param workOrderId 最近一张可续派工单的编号（再次续派时作为来源工单）
   * @param childSessionId 原子子会话标识（首次与各次续派共用同一个）
   * @param status 该工单状态（候选列表中恒为 {@code COMPLETED}）
   * @param finishedAt 该工单完成时间
   * @param summary 脱敏摘要的截断副本
   * @param continuationCount 该子会话当前已累计的工单数（含首次）
   */
  record ContinuationView(
      String workOrderId,
      String childSessionId,
      String status,
      Instant finishedAt,
      String summary,
      int continuationCount) {}
}
