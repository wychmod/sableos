package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.DefaultResumePreflight;

/**
 * 恢复前现场核对的稳定原因码（058）。
 *
 * <p>原因码是机器可读契约：CLI 退出码、Web 响应与验收断言都按它判定，不在任何地方回显可变的自然语言。前三个沿用 057 {@link DefaultResumePreflight}
 * 的取值，保证既有恢复链路的原因码不漂移；其余是本 feature 新增的现场核对结论。
 */
public final class ResumeReasonCodes {

  /** 快照不存在（沿用 057）。 */
  public static final String NO_CHECKPOINT = DefaultResumePreflight.REASON_NO_CHECKPOINT;

  /** 已有终态快照，不提供恢复（沿用 057）。 */
  public static final String NOT_RESUMABLE = DefaultResumePreflight.REASON_NOT_RESUMABLE;

  /** 快照载荷不可解析（沿用 057）。 */
  public static final String PAYLOAD_INVALID = DefaultResumePreflight.REASON_PAYLOAD_INVALID;

  /** 快照版本 / 运行标识 / 会话标识与当前运行不一致。 */
  public static final String SNAPSHOT_INVALID = "BLOCKED_SNAPSHOT_INVALID";

  /** 会话已不存在、归属变化或与运行主体不一致。 */
  public static final String SESSION_OWNERSHIP = "BLOCKED_SESSION_OWNERSHIP";

  /** 当前权限（Profile 声明 / 运行授权 / 工具可用性 / 安全模式）不再允许原任务的工具。 */
  public static final String PERMISSION_REVOKED = "BLOCKED_PERMISSION_REVOKED";

  /** Agent 定义或模型配置指纹已变化。 */
  public static final String CONFIG_CHANGED = "BLOCKED_CONFIG_CHANGED";

  /** 快照记录的任务工作区已不存在或不处于活动状态。 */
  public static final String WORKSPACE_MISSING = "BLOCKED_WORKSPACE_MISSING";

  /** 已确认写入的文件与快照记录的内容版本不一致（同一提交下手改过）。 */
  public static final String WORKTREE_CHANGED = "BLOCKED_WORKTREE_CHANGED";

  /** 子工单仍未终结：子运行可能还在推进。 */
  public static final String SUBTASK_UNFINISHED = "BLOCKED_SUBTASK_UNFINISHED";

  /** 快照里未完成的待办在现场已不存在（状态丢失）。 */
  public static final String TODO_STATE_MISSING = "BLOCKED_TODO_STATE_MISSING";

  /** 写类调用结果不明，且没有可核对的变更记录。 */
  public static final String AMBIGUOUS_WRITE = "BLOCKED_AMBIGUOUS_WRITE";

  /** 通知类调用结果不明：回执丢失无法确认是否送达。 */
  public static final String AMBIGUOUS_NOTIFY = "BLOCKED_AMBIGUOUS_NOTIFY";

  /** 脚本类调用结果不明：命令可能已执行。 */
  public static final String AMBIGUOUS_COMMAND = "BLOCKED_AMBIGUOUS_COMMAND";

  /** 未声明副作用的工具结果不明：保守按「可能已改过东西」处理。 */
  public static final String UNKNOWN_EFFECT = "BLOCKED_UNKNOWN_EFFECT";

  /** 核对过程自身异常（fail-closed：暂停恢复而不是放行）。 */
  public static final String VERIFIER_ERROR = "BLOCKED_VERIFIER_ERROR";

  /** 本次部署未启用断点续执行。 */
  public static final String RESUME_UNAVAILABLE = "RESUME_UNAVAILABLE";

  /** 恢复目标运行不存在。 */
  public static final String RUN_NOT_FOUND = "RUN_NOT_FOUND";

  private ResumeReasonCodes() {}
}
