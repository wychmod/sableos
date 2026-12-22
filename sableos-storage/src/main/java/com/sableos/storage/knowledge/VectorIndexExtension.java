package com.sableos.storage.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.EmbeddingVector;
import java.util.List;

/** 可选向量索引 SPI（例如 pgvector）；默认实现是库内 BLOB/BYTEA 精确余弦扫描。 */
public interface VectorIndexExtension {

  boolean supports(String kbId);

  List<ChunkStore.VectorMatch> search(
      String kbId, String generationId, EmbeddingVector query, int limit);
}
