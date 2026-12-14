package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.checkpoint.ResumeState;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.session.Session;

/**
 * 快照完整性与会话归属（058 检查 1）。
 *
 * <p>只回答「这份快照描述的还是不是同一个运行」：版本可识别、运行 / 会话标识一贯、快照链可恢复、会话与运行属于同一主体。
 * 任何一项不成立都拦下——不能拿一份对不上号的快照去核对现场，那等于核对另一次运行。
 */
public final class SnapshotIntegrityChecker implements VerificationChecker {

  @Override
  public String name() {
    return "快照完整性";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    ResumeContext context = facts.resume();
    if (context == null || context.latest() == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.NO_CHECKPOINT,
          "找不到该运行的快照，无法恢复",
          "本次未改动任何数据",
          "确认运行标识是否正确；若运行从未执行过，请重新发起任务而不是恢复");
    }
    RunCheckpoint latest = context.latest();
    if (!equalsSafe(latest.runId(), context.runId())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.SNAPSHOT_INVALID,
          "快照记录的不是该运行",
          "快照链与运行记录不一致，恢复可能作用到另一次运行",
          "核对运行标识后重新发起恢复；如持续出现，请检查快照表与运行表的一致性");
    }
    if (!equalsSafe(latest.sessionId(), context.sessionId())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.SNAPSHOT_INVALID,
          "快照的会话标识与运行记录不一致",
          "恢复会把历史接到错误的会话上",
          "核对运行记录里的会话标识后重新发起恢复");
    }
    if (context.state() != ResumeState.UNKNOWN) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.NOT_RESUMABLE,
          "该运行的进度已有确定结论（终态或不可识别），不提供断点恢复",
          "本次未改动任何数据",
          "若仍需继续，请在原会话里发起新的一轮对话，而不是恢复");
    }
    CheckpointPayload payload = context.payload();
    if (payload == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.PAYLOAD_INVALID,
          "快照内容不可解析，无法确定恢复位置",
          "无法判断哪些调用已确认、预算剩多少",
          "继续执行可能在已完成的步骤上重复产生副作用；请在原会话发起新一轮对话");
    }
    return sessionOwnership(facts);
  }

  /**
   * 会话归属：会话必须仍存在，且与运行记录里的会话是同一个。
   *
   * <p>没有会话读取口的轻量装配只能跳过这一项，并如实说明「未核对」——不能因为没端口就算通过。
   */
  private CheckOutcome sessionOwnership(VerificationFacts facts) {
    if (!facts.sessionResolved()) {
      return CheckOutcome.skipped("本次装配没有会话读取口，未核对会话归属");
    }
    Session session = facts.session();
    if (session == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.SESSION_OWNERSHIP,
          "原会话已不存在，无法把进度接回去",
          "恢复没有可续写的历史，原任务的成果可能仍在磁盘上",
          "确认会话未被删除；如已删除，请在原会话所在渠道发起新一轮对话");
    }
    String expected = facts.runId() == null ? null : facts.resume().sessionId();
    if (expected != null && !expected.equals(session.id())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.SESSION_OWNERSHIP,
          "会话标识与运行记录不一致",
          "恢复会把历史写到另一个会话",
          "核对运行记录里的会话标识后重新发起恢复");
    }
    if (facts.record() != null
        && facts.record().ownerPrincipalId() != null
        && session.ownerPrincipalId() != null
        && !facts.record().ownerPrincipalId().equals(session.ownerPrincipalId())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.SESSION_OWNERSHIP,
          "会话归属已变化，与原运行的主体不一致",
          "恢复会把原任务的进度交给另一个主体",
          "确认会话属主；如归属确已转移，请由当前属主发起新一轮对话");
    }
    return CheckOutcome.ok();
  }

  private static boolean equalsSafe(String left, String right) {
    return left == null ? right == null : left.equals(right);
  }
}
