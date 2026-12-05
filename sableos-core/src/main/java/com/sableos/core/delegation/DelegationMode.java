package com.sableos.core.delegation;

/** 委派模式。v1 仅 {@link #SYNC} 可用；{@link #ASYNC} 需 {@code sableos.delegation.async-enabled=true}。 */
public enum DelegationMode {
  SYNC,
  ASYNC
}
