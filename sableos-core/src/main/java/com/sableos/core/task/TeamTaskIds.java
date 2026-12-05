package com.sableos.core.task;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/** 共享任务标识（024）。不用 {@code UUID.randomUUID()}，避免共享 {@code SecureRandom} 钉住虚拟线程。 */
public final class TeamTaskIds {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int HEX_RADIX = 16;
  private static final int LAST_NIBBLE_INDEX = HEX_RADIX - 1;
  private static final int LOW_NIBBLES = 8;

  private TeamTaskIds() {}

  /** {@code tsk_} 加 24 位小写 hex。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "taskId 是关联标识而不是凭证（同 RunIds / TraceIds / WorkOrderIds 口径）：SecureRandom.nextBytes 在 synchronized 内做阻塞 IO，"
              + "JDK 21 虚拟线程会被钉住，而本方法在每次创建任务的热路径上。"
              + "撤销条件：一旦把 taskId 当作不可猜测的访问凭证，必须改用安全随机源。")
  public static String newTaskId() {
    long high = ThreadLocalRandom.current().nextLong();
    long low = ThreadLocalRandom.current().nextLong();
    return "tsk_" + hex(high) + hex(low).substring(0, LOW_NIBBLES);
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
