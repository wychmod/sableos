package com.sableos.core.filechange;

/** 一次受保护提交的操作类型（025）。 */
public enum FileOperationType {
  CREATE,
  WRITE,
  EDIT,
  MULTI_EDIT,
  ROLLBACK_RESTORE,
  ROLLBACK_DELETE;

  /** 是否属于回退写入（回退与编辑共用同一受保护提交约定，但审计上要能区分）。 */
  public boolean isRollback() {
    return this == ROLLBACK_RESTORE || this == ROLLBACK_DELETE;
  }
}
