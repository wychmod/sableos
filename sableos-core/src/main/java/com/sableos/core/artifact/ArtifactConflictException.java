package com.sableos.core.artifact;

/** 批次、产物或幂等键冲突（409）。 */
public class ArtifactConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ArtifactConflictException(String message) {
    super(message);
  }
}
