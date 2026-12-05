package com.sableos.core.filechange;

import java.util.ArrayList;
import java.util.List;

/** 025 测试用的审计与未覆盖探测记录器。 */
public final class RecordingFileChangePorts {

  private RecordingFileChangePorts() {}

  /** 把回退审计条目全部记下来，供断言双审计是否落。 */
  public static final class RecordingAuditSink implements FileChangeAuditSink {

    private final List<RollbackAuditEntry> entries = new ArrayList<>();

    @Override
    public synchronized void recordRollback(RollbackAuditEntry entry) {
      entries.add(entry);
    }

    public synchronized List<RollbackAuditEntry> entries() {
      return List.copyOf(entries);
    }
  }

  /** 固定返回一组未覆盖提示的探测器。 */
  public static final class FixedUncoveredDetector implements UncoveredChangeDetector {

    private final List<UncoveredChangeNotice> notices;

    public FixedUncoveredDetector(List<UncoveredChangeNotice> notices) {
      this.notices = List.copyOf(notices);
    }

    @Override
    public List<UncoveredChangeNotice> detect(String runId) {
      return notices;
    }
  }
}
