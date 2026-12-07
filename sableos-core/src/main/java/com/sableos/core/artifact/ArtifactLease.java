package com.sableos.core.artifact;

import java.io.IOException;
import java.io.InputStream;

/**
 * 受管文件的读取租约（契约 §1）。
 *
 * <p>租约期间至少持有一个有效保护引用；{@link #close()} 覆盖所有读流与退出路径，关闭后引用释放。
 */
public interface ArtifactLease extends AutoCloseable {

  /** 打开一条新的受管文件流；调用方负责关闭。 */
  InputStream openStream() throws IOException;

  @Override
  void close();
}
