package com.sableos.core.interaction;

import com.sableos.core.run.RunStatus;

/** 提交决定后的结果。 */
public record InteractionRespondResult(
    RunInteraction interaction,
    boolean idempotentReplay,
    RunStatus runStatus,
    boolean resumeScheduled) {}
