package com.sableos.core.filechange;

import com.sableos.core.security.Principal;
import java.util.List;

/** 变更查询、只读预览与确认归属回退编排服务（025）。 */
public interface FileRollbackService {

  /** 校验 018 Run {@code READ} 权限后返回按序变更清单。 */
  List<FileChangeRecord> listChanges(String runId, Principal principal);

  /** 校验 018 Run {@code READ} 权限后返回只读预览（含磁盘当前版本匹配状态与 Shell 未覆盖提示）。 */
  FileChangePreview preview(String runId, Principal principal);

  /**
   * 校验 018 Run 写 / 回退权限后，按 {@code changeSeq DESC} 逆序对指定（或全部）{@code CONFIRMED} 变更执行受保护回退。
   *
   * <p>每次回退均经 {@link ProtectedFileCommitter} 并写入 {@code file_change_records} 与 {@code
   * tool_invocations} 双审计。
   *
   * @param changeIds 为空表示该 {@code runId} 下全部 {@code CONFIRMED} 记录
   */
  RollbackReport rollback(String runId, List<String> changeIds, Principal principal);
}
