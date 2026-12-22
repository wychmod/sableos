package com.sableos.core.knowledge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/** 知识库标识生成器：带前缀的不可猜测性不是安全边界，入库与引用才是。 */
public final class KnowledgeIds {

  private static final String KB_PREFIX = "kb_";
  private static final String GENERATION_PREFIX = "kgen_";
  private static final String DOCUMENT_PREFIX = "kdoc_";
  private static final String CHUNK_PREFIX = "kchk_";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private KnowledgeIds() {}

  public static String newKnowledgeBaseId() {
    return KB_PREFIX + randomHex(24);
  }

  public static String newGenerationId() {
    return GENERATION_PREFIX + randomHex(24);
  }

  public static String newDocumentId() {
    return DOCUMENT_PREFIX + randomHex(24);
  }

  public static String newChunkId() {
    return CHUNK_PREFIX + randomHex(24);
  }

  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "这些标识用于本地行关联，不是访问凭证；所有读取仍以知识库/会话归属与鉴权为硬边界。"
              + "SecureRandom.nextBytes 的 synchronized 阻塞 IO 会在 JDK 21 钉住虚拟线程，"
              + "而标识生成位于摄取热路径。撤销条件：任何接口允许仅凭标识跨租户读取。")
  private static String randomHex(int length) {
    StringBuilder out = new StringBuilder(length);
    long value = 0L;
    int bits = 0;
    while (out.length() < length) {
      if (bits == 0) {
        value = ThreadLocalRandom.current().nextLong();
        bits = 64;
      }
      int nibble = (int) ((value >>> (bits - 4)) & 0x0fL);
      out.append(HEX[nibble]);
      bits -= 4;
    }
    return out.toString().toLowerCase(Locale.ROOT);
  }
}
