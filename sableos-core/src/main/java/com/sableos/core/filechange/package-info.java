/**
 * 文件编辑保护、预览与回退（025）。
 *
 * <p>本包零依赖其他 {@code com.sableos.*} 模块：沙箱边界通过 {@link
 * com.sableos.core.filechange.PathBoundaryChecker} 依赖倒置，存储通过 {@link
 * com.sableos.core.filechange.FileChangeStore} / {@link
 * com.sableos.core.filechange.TaskWorkspaceStore} 依赖倒置， 034 保留期治理通过窄端口 {@link
 * com.sableos.core.filechange.SnapshotArtifactRegistry} 接入。
 *
 * <p>全链路锁一律 {@code ReentrantLock} + {@code FileChannel.lock()}，<b>严禁</b> {@code synchronized} 包
 * I/O（JDK 21 虚拟线程钉住红线）；{@link com.sableos.core.filechange.TaskWorkspaceContext} 用普通 {@code
 * ThreadLocal}，跨线程由 018 {@code RuntimeContextSnapshot} 显式传播。
 */
package com.sableos.core.filechange;
