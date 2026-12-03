package com.sableos.core.prompt;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 工具结果引用标识：{@code tref_} 加 16 位小写 hex（契约 §3.1、data-model §3.1）。
 *
 * <p>与 {@code TraceIds} 同口径用 {@link ThreadLocalRandom}：refId 是关联标识而非访问凭证（每次回查都强制携带 sessionId 并由 018
 * {@code AccessAuthorizer} 鉴权），而 {@code SecureRandom.nextBytes} 的 {@code synchronized} 阻塞 IO 在 JDK
 * 21 会钉住虚拟线程载体。格式同时保证「同一条结果多轮复用同一 refId」由 {@code (session_id, message_index)}
 * 唯一约束在存储层收口，生成器只负责首次赋值。
 */
public final class ToolResultRefIds {

  /** 引用前缀。 */
  public static final String PREFIX = "tref_";

  /** hex 位宽：64 位随机数 → 16 位。 */
  public static final int HEX_LENGTH = 16;

  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private ToolResultRefIds() {}

  /** 生成一个新引用标识。 */
  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "refId 是关联标识而非凭证：所有回查都以 (sessionId, refId) 联合过滤，并先经 018 AccessAuthorizer 鉴权。"
              + "SecureRandom.nextBytes 的 synchronized 阻塞 IO 会在 JDK 21 钉住虚拟线程，而本方法位于每轮上下文组装的热路径。"
              + "撤销条件：一旦允许仅凭 refId 读取内容（不经会话归属与主体鉴权），必须改用安全随机源。")
  public static String newRefId() {
    return PREFIX + String.format("%016x", ThreadLocalRandom.current().nextLong());
  }

  /** 是否形如 {@code tref_} + 16 位小写 hex（入参校验与日志净化前的快速判断）。 */
  public static boolean isValid(String value) {
    if (value == null || value.length() != PREFIX.length() + HEX_LENGTH) {
      return false;
    }
    if (!value.startsWith(PREFIX)) {
      return false;
    }
    for (int i = PREFIX.length(); i < value.length(); i++) {
      if (Character.digit(value.charAt(i), 16) < 0 || Character.isUpperCase(value.charAt(i))) {
        return false;
      }
    }
    return true;
  }
}
