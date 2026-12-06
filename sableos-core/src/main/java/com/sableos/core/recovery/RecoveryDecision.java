package com.sableos.core.recovery;

import java.time.Duration;

/** 单次恢复评估决策记录（用于 RECOVERY_STAGE 事件与结构化日志）。 */
public record RecoveryDecision(
    int turn,
    int attemptIndex,
    int recoveriesUsedBefore,
    int maxRecoveriesPerStep,
    FailureCategory category,
    RecoveryAction action,
    RecoveryReasonCode reasonCode,
    Duration plannedWait,
    Duration remainingBudget,
    boolean shouldProceed,
    String safeMessage) {}
