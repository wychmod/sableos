package com.sableos.core.filechange;

import java.nio.file.Path;

/**
 * 受控测试门闩钩子（025）。生产默认 {@link #NO_OP}，专供 TC-025-05 在两处竞态窗口精准暂停验证。
 *
 * <p>实现不得在生产装配中注册；测试注入的实例只允许阻塞等待，不得改动任何状态。
 */
public interface CommitStageHook {

  /** 生产默认空实现。 */
  CommitStageHook NO_OP = new CommitStageHook() {};

  /** 门闩 1：预校验 / 审批通过后、进入 {@code ProtectedFileCommitter} 加锁之前。 */
  default void afterPrecheckBeforeLock(Path requestedPath) {}

  /** 门闩 2：临界区锁已持有、最终实路径 / 沙箱 / 版本复核全部通过后、物理落盘之前。 */
  default void afterFinalCheckBeforeCommit(Path resolvedRealPath) {}
}
