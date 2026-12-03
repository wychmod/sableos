package com.sableos.core.interaction;

import com.sableos.core.run.RunRecord;

/** 启动期对账探针：核验已进入 DISPATCHING/UNKNOWN 的动作是否有可核验的完成证据。 */
public interface ActionReconciliationProbe {

  ReconciliationResult reconcile(RunRecord run, RunInteraction interaction);

  record ReconciliationResult(
      ExecutionOutcome outcome, Long toolInvocationId, String evidenceSummary) {}
}
