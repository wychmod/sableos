package com.sableos.core.knowledge;

/** 显式映射的嵌入提供者；失败以异常上抛，由检索层降级、索引层留痕。 */
public interface EmbeddingProvider {

  String name();

  String model();

  int dimension();

  EmbeddingVector embed(String text);
}
