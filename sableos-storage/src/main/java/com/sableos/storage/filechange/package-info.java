/**
 * 文件变更记录与任务隔离工作区的持久化实现（025）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本 {@code
 * db/migration/{vendor}/V14__file_change_records_and_workspaces.sql}， 本包只做映射与仓储查询，禁止用 {@code
 * ddl-auto} 改结构。
 */
package com.sableos.storage.filechange;
