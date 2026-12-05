package com.sableos.core.memory;

import com.sableos.core.security.Principal;
import java.time.Instant;
import java.util.List;

/**
 * 候选审核、两阶段确认、重启对账与授权事实管理门面（027）。
 *
 * <p>全部写 / 删 / 查操作均内置 018 鉴权校验：未认证抛 {@code UnauthenticatedException}（401），越权抛 {@code
 * ForbiddenException}（403），跨 Agent 或不存在抛 {@link MemoryCandidateNotFoundException} / {@link
 * MemoryEntryNotFoundException}（404），状态冲突抛 {@link MemoryCandidateConflictException}（409）。
 */
public interface MemoryConfirmationService {

  /**
   * 批准命令。
   *
   * @param profileName 目标 Agent
   * @param candidateId 候选 ID
   * @param targetScope 必填显式分区（系统不猜测）
   * @param editedContent 可选编辑后正文；null 则沿用 {@code factSummary}
   * @param category 可选覆盖分类
   * @param expiresAt 可选有效期；null 表示永不过期
   */
  record ApproveCommand(
      String profileName,
      String candidateId,
      MemoryFactScope targetScope,
      String editedContent,
      MemoryCategory category,
      Instant expiresAt) {}

  /** 拒绝命令。 */
  record RejectCommand(String profileName, String candidateId, String reason) {}

  /** 授权手工写入命令。 */
  record CreateEntryCommand(
      String profileName,
      MemoryFactScope scope,
      String content,
      MemoryCategory category,
      Instant expiresAt) {}

  /** 列出当前主体有权查看来源的候选（按 Agent + 源会话 018 可见性过滤）。 */
  List<MemoryCandidate> listVisibleCandidates(
      Principal principal, String profileName, CandidateStatus statusFilter, int limit);

  /** 审核批准候选（幂等、防重复、两阶段提交；若已在 {@code PENDING_RECONCILIATION} 则自动走对账而非盲目追加）。 */
  MemoryCandidate approve(Principal principal, ApproveCommand command);

  /** 拒绝候选（零后端写入）。 */
  MemoryCandidate reject(Principal principal, RejectCommand command);

  /** 显式触发对账探针，尝试将 {@code PENDING_RECONCILIATION} 收敛为 APPROVED 或安全重试，无法确认则保留原态。 */
  MemoryCandidate reconcile(Principal principal, String profileName, String candidateId);

  /** 启动期自动收敛所有遗留 {@code WRITING} / {@code PENDING_RECONCILIATION} 候选；返回处理条数。 */
  int reconcileUnfinishedOnStartup();

  /** 授权手工新增一条带来源与有效期的长期记忆。 */
  MemoryEntryRecord createEntry(Principal principal, CreateEntryCommand command);

  /** 授权作废本 Agent 下指定条目（越权 403，跨 Agent 或不存在 404）。 */
  void invalidateEntry(Principal principal, String profileName, String entryId);

  /** 列出目标 Agent 下结构化长期记忆条目（供授权用户核查来源、时效与已过期核心事实）。 */
  List<MemoryEntryRecord> listEntries(
      Principal principal, String profileName, boolean includeInvalidated);
}
