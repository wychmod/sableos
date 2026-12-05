package com.sableos.core.filechange;

import java.util.List;

/** 025 两个窄端口的默认空实现（core 单测与无 storage 装配时使用）。 */
public final class NoOpFileChangePorts {

  private NoOpFileChangePorts() {}

  /** 不写 {@code tool_invocations} 的审计端口。 */
  public static final class AuditSink implements FileChangeAuditSink {

    @Override
    public void recordRollback(RollbackAuditEntry entry) {
      // 无 storage 装配时不落审计
    }
  }

  /** 不探测未覆盖变更的探测器。 */
  public static final class UncoveredDetector implements UncoveredChangeDetector {

    @Override
    public List<UncoveredChangeNotice> detect(String runId) {
      return List.of();
    }
  }
}
