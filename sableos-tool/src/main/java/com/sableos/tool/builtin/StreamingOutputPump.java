package com.sableos.tool.builtin;

import com.sableos.core.tool.ToolOutputPublisher;
import com.sableos.core.tool.ToolOutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一路命令输出（stdout 或 stderr）的增量发布泵（045）。
 *
 * <p><b>为什么按行切</b>：跨块凭据是逐块脱敏的经典漏洞——{@code token: sk-} 与 {@code abcdefghijklmnop} 分属两块时，
 * 任何一块单独看都匹配不上 {@code sk-[A-Za-z0-9_\-]{12,}}。行是「凭据通常不会跨过」的最小自然边界，因此这里 先在 {@code \n}
 * 处整行交给发布口，整行一次脱敏。
 *
 * <p><b>超长行怎么办</b>：单行超过发布上限时，按「已缓冲字节 - {@link #CARRY}」切块发布，尾部保留 {@code CARRY}
 * 字节留给下一次，覆盖全部内置模式的最长可能匹配（均 &lt; 128 字节）。单行超过 「发布上限 + carry」时切点仍可能把凭据拦腰截断——这是规格里写明的已知限制，不夸大。
 *
 * <p><b>发布上限</b>：每通道独立计数，超限后只发一条 {@code truncated=true} 的提示段，之后<b>丢弃后续输出</b> （不发布也不再缓冲），但<b>不影响 039
 * 的有界保留</b>——读取照常进行，命令照常排空。
 *
 * <p><b>尾段只发一次</b>：读到 EOF 或调用方显式收尾时调 {@link #close()}，把缓冲剩余字节发布一次； {@code close()} 幂等。锁是 {@link
 * ReentrantLock} 而非 {@code synchronized}——发布可能触发 SSE 的阻塞写， 在 JDK 21 上会钉住载体线程（AGENTS §5.2）。
 */
final class StreamingOutputPump {

  /** 超长行切块时留到下一次的尾部字节数：覆盖内置凭据模式的最长可能匹配。 */
  static final int CARRY = 256;

  /** 超长行一次发布的块大小：够大只发几次，够小不至于让单条事件撑爆订阅队列。 */
  static final int LONG_LINE_BLOCK = 4096;

  /** 超限提示段的文本；与工具结果里的「保留量有界」是两个独立的界。 */
  static final String TRUNCATION_NOTICE = "（后续输出不再发布）";

  private static final byte NEWLINE = (byte) '\n';

  private final ToolOutputStream stream;
  private final ToolOutputPublisher publisher;
  private final Charset charset;
  private final int publishLimit;
  private final ReentrantLock lock = new ReentrantLock();

  /** 尚未遇到换行的当前行（按字节）；只在锁内读写。超限后清空且不再写入。 */
  private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

  private long seq;
  private long publishedBytes;
  private boolean limitNotified;
  private boolean publishFailed;
  private boolean closed;

  /**
   * @param stream 通道
   * @param publisher 发布口（非 null；null 时代码根本不建 pump，见 {@code ShellTools}）
   * @param charset 与 039 同源的解码字符集
   * @param publishLimit 每通道发布上限（字节）
   */
  StreamingOutputPump(
      ToolOutputStream stream, ToolOutputPublisher publisher, Charset charset, int publishLimit) {
    this.stream = stream;
    this.publisher = publisher;
    this.charset = charset;
    this.publishLimit = publishLimit;
  }

  /** 当前通道已发布的字节数（测试与诊断用）。 */
  long publishedBytes() {
    lock.lock();
    try {
      return publishedBytes;
    } finally {
      lock.unlock();
    }
  }

  /** 当前通道已发布的事件条数（测试与诊断用）。 */
  long publishedCount() {
    lock.lock();
    try {
      return seq;
    } finally {
      lock.unlock();
    }
  }

  /** 是否已因超限停止发布（此后不再缓冲、不再发事件）。 */
  boolean limitReached() {
    lock.lock();
    try {
      return limitNotified;
    } finally {
      lock.unlock();
    }
  }

  /**
   * 喂入一段刚读到的字节（{@code buffer[offset, offset+length)}）。
   *
   * <p>只做内存拷贝与按行切分，不触碰流；发布在锁内完成，保证同一通道的事件严格有序。
   */
  void accept(byte[] buffer, int offset, int length) {
    if (length <= 0) {
      return;
    }
    lock.lock();
    try {
      feedLocked(buffer, offset, length);
    } finally {
      lock.unlock();
    }
  }

  /** 收尾：把缓冲里剩下的字节（无换行尾段）发布一次。幂等。 */
  void close() {
    lock.lock();
    try {
      if (closed) {
        return;
      }
      closed = true;
      if (pending.size() == 0) {
        return;
      }
      String tail = pending.toString(charset);
      pending.reset();
      publishLineLocked(tail);
    } finally {
      lock.unlock();
    }
  }

  /** 仍在缓冲并发布（未收尾、未超限）。为假时后续字节一律丢弃。 */
  private boolean accepting() {
    return !closed && !limitNotified;
  }

  private void feedLocked(byte[] buffer, int offset, int length) {
    if (!accepting()) {
      return;
    }
    int lineStart = offset;
    int end = offset + length;
    for (int i = offset; i < end; i++) {
      if (buffer[i] != NEWLINE) {
        continue;
      }
      if (pending.size() == 0) {
        // 常见路径：整行就在本次读到的 buffer 里，不必先拷贝进缓冲再解码。
        publishLineLocked(new String(buffer, lineStart, i - lineStart + 1, charset));
      } else {
        pending.write(buffer, lineStart, i - lineStart + 1);
        String line = pending.toString(charset);
        pending.reset();
        publishLineLocked(line);
      }
      lineStart = i + 1;
      if (!accepting()) {
        return;
      }
    }
    int rest = end - lineStart;
    if (rest <= 0 || !accepting()) {
      return;
    }
    pending.write(buffer, lineStart, rest);
    // 超长行：在「不越过发布上限」的前提下按块先发出去，尾部始终留下 CARRY 字节，
    // 覆盖内置凭据模式的最长可能匹配；预算用尽才发截断提示。
    flushLongLineLocked();
  }

  /**
   * 超长行的分块发布。
   *
   * <p>缓冲超过「发布上限 + CARRY」才切：一次发 {@link #LONG_LINE_BLOCK} 字节（不超过「缓冲 - CARRY」与「剩余预算」的较小者），
   * 既不让无换行输出在内存里无界堆积，也不至于每个读循环都刷一条小事件。
   */
  private void flushLongLineLocked() {
    while (accepting() && pending.size() > publishLimit + CARRY) {
      long remaining = publishLimit - publishedBytes;
      if (remaining <= 0) {
        truncateLocked();
        return;
      }
      int allowed = pending.size() - CARRY;
      int block = (int) Math.min(Math.min(allowed, remaining), LONG_LINE_BLOCK);
      if (block <= 0) {
        return;
      }
      byte[] all = pending.toByteArray();
      pending.reset();
      pending.write(all, block, all.length - block);
      emitLocked(new String(all, 0, block, charset), false, block);
    }
  }

  /** 整行发布：装得下就发，装不下就发截断提示。 */
  private void publishLineLocked(String text) {
    if (limitNotified || text.isEmpty()) {
      return;
    }
    long bytes = text.getBytes(charset).length;
    if (publishedBytes + bytes > publishLimit) {
      truncateLocked();
      return;
    }
    emitLocked(text, false, bytes);
  }

  /** 发布上限耗尽：只发一条提示，之后丢弃后续输出（仍在 039 的排空路径上读，只是不再发布）。 */
  private void truncateLocked() {
    if (limitNotified) {
      return;
    }
    limitNotified = true;
    pending.reset();
    long bytes = TRUNCATION_NOTICE.getBytes(charset).length;
    emitLocked(TRUNCATION_NOTICE, true, bytes);
  }

  /** 真正调发布口。异常一律吞掉并停用本通道——发布是旁路，不能让排空线程带着异常结束、 把工具结果变成「命令输出读取失败」。 */
  private void emitLocked(String text, boolean truncated, long bytes) {
    if (publishFailed) {
      return;
    }
    seq++;
    try {
      publisher.publish(stream, seq, text, truncated);
      publishedBytes += bytes;
    } catch (RuntimeException ignored) {
      publishFailed = true;
      limitNotified = true;
      pending.reset();
    }
  }
}
