package com.sableos.core.run;

import java.util.Map;

/** 运行事件的发布口。序号由协调器分配。 */
public interface RunEventSink {

  RunEvent emit(RunEventType type, Map<String, Object> payload);
}
