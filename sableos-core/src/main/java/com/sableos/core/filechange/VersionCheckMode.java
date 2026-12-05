package com.sableos.core.filechange;

/** 受保护提交的版本校验模式（025）。 */
public enum VersionCheckMode {

  /** 存量文件交互编辑与显式启用版本校验的生成路径：必须提供 {@code expectedVersion} 且与锁内实盘匹配。 */
  REQUIRE_VERSION_MATCH,

  /** 默认新建文件：锁内必须确认目标仍不存在（{@code NOFOLLOW_LINKS}），并发已创建则拒。 */
  MUST_NOT_EXIST,

  /** 无人值守 / 已配置覆盖路径（未命中显式版本校验时）：保留既有覆盖约定，仍执行沙箱与原子提交。 */
  UNATTENDED_OVERWRITE
}
