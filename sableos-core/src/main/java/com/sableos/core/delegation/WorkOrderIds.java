package com.sableos.core.delegation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/** 工单标识。不用 {@code UUID.randomUUID()}，避免共享 {@code SecureRandom} 钉住虚拟线程。 */
public final class WorkOrderIds {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int HEX_RADIX = 16;
  private static final int LAST_NIBBLE_INDEX = HEX_RADIX - 1;

  private WorkOrderIds() {}

  /** {@code wo_} 加 32 位小写 hex。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "workOrderId 是关联标识而不是凭证（同 RunIds / TraceIds 口径）：SecureRandom.nextBytes 在 synchronized 内做阻塞 IO，"
              + "JDK 21 虚拟线程会被钉住，而本方法在每次派工的热路径上。"
              + "撤销条件：一旦把 workOrderId 当作不可猜测的访问凭证，必须改用安全随机源。")
  public static String newWorkOrderId() {
    return "wo_"
        + hex(ThreadLocalRandom.current().nextLong())
        + hex(ThreadLocalRandom.current().nextLong());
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
