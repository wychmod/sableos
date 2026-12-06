package com.sableos.core.recovery;

import com.sableos.core.run.CancellationToken;
import java.time.Duration;
import java.time.Instant;

/** 可取消的有界等待端口（解耦真实等待与测试可控时钟推进）。 */
public interface RecoverySleeper {

  /**
   * 等待至多 {@code duration}（且不超过 {@code deadlineAt}）。
   *
   * @return {@code true} 表示正常等满且未取消、未越过 {@code deadlineAt}； {@code false} 表示等待前或等待期间收到取消、线程中断或到达
   *     {@code deadlineAt}
   */
  boolean await(Duration duration, Instant deadlineAt, CancellationToken cancellationToken);
}
