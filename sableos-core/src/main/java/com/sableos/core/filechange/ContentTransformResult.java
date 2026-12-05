package com.sableos.core.filechange;

/**
 * 纯内存内容转换结果（025）：{@code edit_file} / {@code multi_edit} 在写盘前全有或全无执行。
 *
 * @param newContent 转换后的完整文件内容
 * @param summaryMessage 面向用户的简短结果说明
 */
public record ContentTransformResult(String newContent, String summaryMessage) {}
