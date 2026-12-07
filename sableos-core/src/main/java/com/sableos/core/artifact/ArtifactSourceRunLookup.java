package com.sableos.core.artifact;

/**
 * 来源运行推进状态查询（018 适配口）。
 *
 * <p>来源运行处于 {@code ACCEPTED} / {@code RUNNING} / {@code WAITING_INPUT} 时产物受保护。<b>未知运行按受保护处理</b>：
 * 无法证明运行已收敛时宁可不删。
 */
@FunctionalInterface
public interface ArtifactSourceRunLookup {

  /** 来源运行是否仍可推进。 */
  boolean isActive(String runId);

  /** 没有运行存储时的兜底：一律按受保护处理（fail-closed）。 */
  ArtifactSourceRunLookup PROTECT_ALL = runId -> true;
}
