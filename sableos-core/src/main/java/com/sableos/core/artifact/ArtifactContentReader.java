package com.sableos.core.artifact;

import java.util.Optional;

/**
 * 派生缓存读取口（019 回查外置产物）。
 *
 * <p>实现先用 {@link TemporaryArtifactRegistry#acquire} 取得读取权（持久化 {@code READ} 引用），读取后立即释放；清理中或已过期
 * 返回空，由 019 自行回退原始记录。
 */
@FunctionalInterface
public interface ArtifactContentReader {

  /** 读取外置派生内容；不可读时返回空。 */
  Optional<String> read(String artifactId, ArtifactReference reference);

  /** 无外置缓存时的兜底。 */
  ArtifactContentReader NONE = (artifactId, reference) -> Optional.empty();
}
