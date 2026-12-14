package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 按顺序逐项核对、第一个拦截处短路的默认实现（058）。
 *
 * <p><b>为什么短路</b>：后续检查依赖前面的结论（例如权限检查要先确认快照描述的是同一个运行）；拿一个已经不可信的现场继续判定，
 * 只会在第一个真问题后面堆一串连带失败，让用户以为「到处都坏了」。短路保留第一个真实原因。
 *
 * <p>核对器自身抛异常时按 {@link ResumeReasonCodes#VERIFIER_ERROR} 拦下：恢复被拦下是安全结论，恢复因为异常崩掉则不可诊断。
 */
public final class DefaultResumeVerifier implements ResumeVerifier {

  private final ResumeFactsCollector factsCollector;
  private final List<VerificationChecker> checkers;

  public DefaultResumeVerifier(
      ResumeFactsCollector factsCollector, List<VerificationChecker> checkers) {
    this.factsCollector = factsCollector;
    this.checkers = checkers == null ? List.of() : List.copyOf(checkers);
  }

  /** 生产装配：按「快照 → 权限 → 配置 → 工作区 → 子任务 → 待办 → 工具动作」的顺序。 */
  public static DefaultResumeVerifier standard(
      ResumeFactsCollector factsCollector,
      PermissionChecker permissionChecker,
      ToolActionChecker toolActionChecker) {
    return new DefaultResumeVerifier(
        factsCollector,
        List.of(
            new SnapshotIntegrityChecker(),
            permissionChecker,
            new ConfigFingerprintChecker(),
            new WorkspaceChecker(),
            new SubtaskChecker(),
            new TodoStateChecker(),
            toolActionChecker));
  }

  @Override
  public ResumeVerdict verify(ResumeContext context) {
    VerificationFacts facts;
    try {
      facts = factsCollector == null ? null : factsCollector.collect(context);
    } catch (RuntimeException failure) {
      return blockedWith(
          ResumeReasonCodes.VERIFIER_ERROR,
          List.of(
              new VerifierCheck(
                  "现场采集", VerifierCheck.Status.BLOCKED, ResumeReasonCodes.VERIFIER_ERROR)),
          "核对现场时读取失败，已按 fail-closed 暂停恢复",
          "本次未执行任何工具；原任务进度仍保留在快照里",
          "稍后重新发起恢复；如持续失败，请检查数据库与文件系统是否可读",
          pendingCount(context));
    }
    if (facts == null) {
      facts = emptyFacts(context);
    }
    List<VerifierCheck> checks = new ArrayList<>();
    List<ToolActionState> verified = new ArrayList<>();
    for (VerificationChecker checker : checkers) {
      CheckOutcome outcome;
      try {
        outcome = checker.check(facts);
      } catch (RuntimeException failure) {
        checks.add(
            new VerifierCheck(
                checker.name(), VerifierCheck.Status.BLOCKED, ResumeReasonCodes.VERIFIER_ERROR));
        return blockedWith(
            ResumeReasonCodes.VERIFIER_ERROR,
            checks,
            "「" + checker.name() + "」检查异常，已按 fail-closed 暂停恢复",
            "本次未执行任何工具；原任务进度仍保留在快照里",
            "稍后重新发起恢复；如持续失败，请检查该项检查依赖的数据是否可读",
            pendingCount(context));
      }
      if (outcome.blockage() != null) {
        checks.add(
            new VerifierCheck(
                checker.name(), VerifierCheck.Status.BLOCKED, outcome.blockage().reasonCode()));
        return ResumeVerdict.Blocked.of(outcome.blockage(), checks, pendingCount(context));
      }
      checks.add(
          new VerifierCheck(
              checker.name(),
              outcome.skipped() ? VerifierCheck.Status.SKIPPED : VerifierCheck.Status.PASS,
              outcome.skipped() ? outcome.skippedReason() : null));
      verified.addAll(outcome.verifiedCalls());
    }
    Set<String> missing = missingToolCallIds(context, verified);
    return new ResumeVerdict.Pass(
        checks, pendingVerificationCount(context, missing), List.copyOf(verified), missing);
  }

  /**
   * 缺结果的调用标识：快照里没有确认结果的调用，去掉「已被现场证据核实」的那些。
   *
   * <p>只读调用也在这里——它们会拿到中断说明，提示模型重新读取而不是凭旧结果作答。
   */
  static Set<String> missingToolCallIds(ResumeContext context, List<ToolActionState> verified) {
    Set<String> confirmed = new LinkedHashSet<>();
    for (ToolActionState action : verified) {
      if (action != null && action.toolCallId() != null) {
        confirmed.add(action.toolCallId());
      }
    }
    CheckpointPayload payload = context == null ? null : context.payload();
    if (payload == null) {
      return Set.of();
    }
    for (ToolActionState action : payload.toolActions()) {
      if (action.outcome() == ToolActionOutcome.CONFIRMED) {
        confirmed.add(action.toolCallId());
      }
    }
    Set<String> missing = new LinkedHashSet<>();
    for (ToolActionState action : payload.toolActions()) {
      if (action.toolCallId() == null || confirmed.contains(action.toolCallId())) {
        continue;
      }
      missing.add(action.toolCallId());
    }
    return missing;
  }

  /**
   * 仍需人工核对的在外操作数：缺结果的调用里<b>有副作用</b>的那些。
   *
   * <p>只读调用也会缺结果，但它们恢复后直接重读即可，不需要人来核对——把它们算进「待核对」会让一次纯读中断看起来像有在外副作用。
   *
   * @param context 恢复上下文
   * @param missing 缺结果的调用标识
   * @return 需要人工核对的调用数
   */
  static int pendingVerificationCount(ResumeContext context, Set<String> missing) {
    CheckpointPayload payload = context == null ? null : context.payload();
    if (payload == null || missing == null || missing.isEmpty()) {
      return 0;
    }
    int count = 0;
    for (ToolActionState action : payload.toolActions()) {
      if (action.toolCallId() != null
          && missing.contains(action.toolCallId())
          && action.sideEffect() != ToolActionSideEffect.NONE) {
        count++;
      }
    }
    return count;
  }

  private static int pendingCount(ResumeContext context) {
    return context == null || context.pendingVerificationItems() == null
        ? 0
        : context.pendingVerificationItems().size();
  }

  private static ResumeVerdict blockedWith(
      String reasonCode,
      List<VerifierCheck> checks,
      String explanation,
      String impactScope,
      String remediation,
      int pendingCount) {
    return ResumeVerdict.Blocked.of(
        new ResumeBlockage(reasonCode, explanation, impactScope, remediation),
        checks,
        pendingCount);
  }

  /** 采集器缺失时的最小事实（所有端口都标「未解析」，核对项会如实跳过而非伪装通过）。 */
  private static VerificationFacts emptyFacts(ResumeContext context) {
    return new VerificationFacts(
        context, null, null, null, null, null, List.of(), List.of(), List.of(), false, false, false,
        false, false);
  }
}
