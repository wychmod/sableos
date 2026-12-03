package com.sableos.boot.run;

import com.sableos.core.run.RunStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** 启动后把上次进程留下的 ACCEPTED / RUNNING 收敛成失败。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：RunStore 与 Clock 是 Spring 注入的共享协作者，构造注入共享同一引用正是意图；本类不返回它们。"
            + "撤销条件：一旦新增暴露上述字段的 getter 或 public 字段，须重新评估。")
public class RunStartupReconciler implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(RunStartupReconciler.class);

  private final RunStore runStore;
  private final Clock clock;

  public RunStartupReconciler(RunStore runStore, Clock clock) {
    this.runStore = runStore;
    this.clock = clock;
  }

  @Override
  public void run(ApplicationArguments args) {
    int count =
        runStore.reconcileOrphanedRuns(clock.instant(), "RESTART_INTERRUPTED", "服务重启导致运行中断");
    LOG.info("启动收敛孤儿运行：count={}", count);
  }
}
