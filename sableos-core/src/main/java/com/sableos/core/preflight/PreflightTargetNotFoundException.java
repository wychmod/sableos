package com.sableos.core.preflight;

/**
 * 404 — 试跑目标（Agent）不存在。
 *
 * <p>授权先于目标查找：调用方已具备目标范围时才可能看到本异常；无权访问时仍是 403。
 */
public class PreflightTargetNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String profileName;

  public PreflightTargetNotFoundException(String profileName) {
    super("试跑目标不存在");
    this.profileName = profileName;
  }

  public String profileName() {
    return profileName;
  }
}
