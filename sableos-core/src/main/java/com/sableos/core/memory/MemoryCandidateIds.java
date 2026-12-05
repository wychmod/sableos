package com.sableos.core.memory;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 候选标识生成（027）。
 *
 * <p>与 {@code RunIds} 同口径：用 {@link ThreadLocalRandom} 生成 {@code mc_} 前缀的 24 位小写 hex， 不用 {@code
 * UUID.randomUUID()}（其共享静态 {@code SecureRandom} 在 synchronized 内做阻塞 IO，会钉住 JDK 21 虚拟线程）。 候选 ID
 * 是关联标识而非凭证，可预测性不构成安全问题。
 */
public final class MemoryCandidateIds {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int HEX_RADIX = 16;
  private static final String PREFIX = "mc_";
  private static final int LOW_BITS = 8;

  private MemoryCandidateIds() {}

  /** {@code mc_} 加 24 位小写 hex。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "candidateId 是关联标识而不是凭证。SecureRandom.nextBytes 在 synchronized 里做阻塞 IO，"
              + "JDK 21 虚拟线程会被钉住。撤销条件：一旦把 candidateId 当作不可猜测的访问凭证，必须改用安全随机源。")
  public static String newCandidateId() {
    long high = ThreadLocalRandom.current().nextLong();
    long low = ThreadLocalRandom.current().nextLong();
    return PREFIX + hex(high) + hex(low).substring(0, LOW_BITS);
  }

  private static String hex(long value) {
    char[] chars = new char[16];
    for (int i = HEX_RADIX - 1; i >= 0; i--) {
      chars[i] = HEX[(int) (value & 0xF)];
      value >>>= 4;
    }
    return new String(chars);
  }
}
