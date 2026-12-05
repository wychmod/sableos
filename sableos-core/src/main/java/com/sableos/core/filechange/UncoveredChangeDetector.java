package com.sableos.core.filechange;

import java.util.List;

/**
 * 未确认归属变更探测端口（025）：找出同一次运行里经 Shell / MCP 等非文件工具产生、无法确认归属的改动。
 *
 * <p>core 不能依赖 storage，默认实现返回空列表；{@code sableos-storage} 按 {@code tool_invocations} 实现真实探测。
 */
public interface UncoveredChangeDetector {

  /** 按 {@code runId} 探测未覆盖提示。 */
  List<UncoveredChangeNotice> detect(String runId);
}
