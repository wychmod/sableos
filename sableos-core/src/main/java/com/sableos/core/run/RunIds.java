package com.sableos.core.run;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/** 运行和事件标识。不用 {@code UUID.randomUUID()}，避免共享 {@code SecureRandom} 钉住虚拟线程。 */
public final class RunIds {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int HEX_RADIX = 16;
  private static final int LAST_NIBBLE_INDEX = HEX_RADIX - 1;

  private RunIds() {}

  /** {@code run_} 加 32 位小写 hex。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "runId 是关联标识而不是凭证。SecureRandom.nextBytes 在 synchronized 里做阻塞 IO，"
              + "JDK 21 虚拟线程会被钉住，而本方法在每次受理的热路径上。"
              + "撤销条件：一旦把 runId 当作不可猜测的访问凭证，必须改用安全随机源。")
  public static String newRunId() {
    return "run_"
        + hex(ThreadLocalRandom.current().nextLong())
        + hex(ThreadLocalRandom.current().nextLong());
  }

  /** {@code evt_} 加 24 位小写 hex。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification = "同 newRunId：事件标识只用于同一次运行内的排序关联，不作为安全凭证。")
  public static String newEventId() {
    long high = ThreadLocalRandom.current().nextLong();
    long low = ThreadLocalRandom.current().nextLong();
    return "evt_" + hex(high) + hex(low).substring(0, 8);
  }

  private static String hex(long value) {
    char[] chars = new char[16];
    for (int i = LAST_NIBBLE_INDEX; i >= 0; i--) {
      chars[i] = HEX[(int) (value & 0xF)];
      value >>>= 4;
    }
    return new String(chars);
  }
}
