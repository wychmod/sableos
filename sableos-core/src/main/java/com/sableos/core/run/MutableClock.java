package com.sableos.core.run;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

/** 测试可推进的时钟。生产用 {@link Clock#systemUTC()}。 */
public final class MutableClock extends Clock {

  private final ZoneId zone;
  private volatile Instant instant;

  public MutableClock(Instant start) {
    this.zone = ZoneId.of("UTC");
    this.instant = start;
  }

  public static MutableClock atEpoch() {
    return new MutableClock(Instant.EPOCH);
  }

  /** 把当前时刻设到指定点。 */
  public void set(Instant next) {
    this.instant = next;
  }

  /** 向前推进。 */
  public void advance(java.time.Duration duration) {
    this.instant = this.instant.plus(duration);
  }

  @Override
  public ZoneId getZone() {
    return zone;
  }

  @Override
  public Clock withZone(ZoneId zoneId) {
    return new MutableClock(instant);
  }

  @Override
  public Instant instant() {
    return instant;
  }
}
