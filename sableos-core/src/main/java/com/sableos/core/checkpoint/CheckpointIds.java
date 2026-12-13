package com.sableos.core.checkpoint;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 快照标识生成（057）。
 *
 * <p>与 {@code RunIds} 同一取舍：快照标识是关联标识而不是凭证，用 {@link ThreadLocalRandom} 生成，避免 {@code
 * SecureRandom.nextBytes} 在 {@code synchronized} 里做阻塞 IO 而钉住虚拟线程（AGENTS.md §5.2）。
 */
public final class CheckpointIds {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int NIBBLES = 16;

  private CheckpointIds() {}

  /**
   * {@code ckp_} 加 24 位小写 hex。
   *
   * @return 新的快照标识
   */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "快照标识只用于同一次运行内的版本关联，不是访问凭证；SecureRandom.nextBytes 会在 synchronized 内做阻塞 IO，"
              + "JDK 21 下钉住虚拟线程，而本方法在每次工具调用的热路径上。"
              + "撤销条件：一旦把快照标识当作不可猜测的访问凭证或幂等键使用，必须改用安全随机源。")
  public static String newCheckpointId() {
    long high = ThreadLocalRandom.current().nextLong();
    long low = ThreadLocalRandom.current().nextLong();
    return "ckp_" + hex(high) + hex(low).substring(0, 8);
  }

  private static String hex(long value) {
    char[] chars = new char[NIBBLES];
    for (int i = NIBBLES - 1; i >= 0; i--) {
      chars[i] = HEX[(int) (value & 0xF)];
      value >>>= 4;
    }
    return new String(chars);
  }
}
