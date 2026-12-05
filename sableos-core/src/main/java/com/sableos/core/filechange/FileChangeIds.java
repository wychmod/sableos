package com.sableos.core.filechange;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 变更记录 ID 生成器（025）。
 *
 * <p>用 {@link ThreadLocalRandom} 生成 24 位 hex：{@code chg_} + 24 hex。变更 ID 不是安全凭证， 与 018 {@code
 * RunIds} 同一取舍——{@code SecureRandom} 的 {@code nextBytes} 在 {@code synchronized} 内做阻塞 IO， 在 JDK 21
 * 会钉住 载体线程，而这是每次文件写入的热路径。
 */
public final class FileChangeIds {

  private static final String PREFIX = "chg_";
  private static final int HEX_LENGTH = 24;
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private FileChangeIds() {}

  /** 生成一个变更 ID。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "确认误报：变更 ID 不是安全凭证（只做审计与快照文件名，不参与鉴权或令牌），"
              + "与 018 RunIds / TraceIds 同一取舍——SecureRandom.nextBytes 在 synchronized 内做阻塞 IO，"
              + "JDK 21 会钉住载体线程，而这是每次文件写入的热路径。"
              + "撤销条件：变更 ID 被用作鉴权凭证或外部可见的能力令牌。")
  public static String newChangeId() {
    char[] out = new char[HEX_LENGTH];
    ThreadLocalRandom random = ThreadLocalRandom.current();
    for (int i = 0; i < HEX_LENGTH; i++) {
      out[i] = HEX[random.nextInt(HEX.length)];
    }
    return PREFIX + new String(out);
  }
}
