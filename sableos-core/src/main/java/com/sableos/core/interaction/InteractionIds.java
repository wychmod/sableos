package com.sableos.core.interaction;

import java.time.Clock;
import java.util.UUID;

/** 交互请求标识生成。 */
public final class InteractionIds {

  private InteractionIds() {}

  public static String newRequestId(Clock clock) {
    long millis = (clock == null ? Clock.systemUTC() : clock).millis();
    return "req_" + Long.toString(millis, 36) + UUID.randomUUID().toString().replace("-", "");
  }
}
