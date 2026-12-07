package com.sableos.core.artifact;

/** 产物不在受管位置、身份不符或无法读取（登记端内部错误，不对外暴露路径）。 */
public class ArtifactStorageException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ArtifactStorageException(String message) {
    super(message);
  }

  public ArtifactStorageException(String message, Throwable cause) {
    super(message, cause);
  }
}
