package com.sableos.core.artifact;

/** 同范围内找不到任一已选 ID 或指定批次（404）。 */
public class ArtifactNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ArtifactNotFoundException(String message) {
    super(message);
  }
}
