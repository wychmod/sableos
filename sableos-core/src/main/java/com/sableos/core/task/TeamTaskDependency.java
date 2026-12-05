package com.sableos.core.task;

import java.time.Instant;

/**
 * 任务有向依赖边（024）：{@code taskId} 必须等 {@code dependsOnTaskId} 完成后才能进入执行。
 *
 * @param taskId 依赖方任务 ID
 * @param dependsOnTaskId 被依赖的前置任务 ID
 * @param scopeId 两端任务共同所属的范围标识
 * @param createdAt 依赖建立时间
 */
public record TeamTaskDependency(
    String taskId, String dependsOnTaskId, String scopeId, Instant createdAt) {}
