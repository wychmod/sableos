package com.sableos.persona;

/**
 * 一条坏文件隔离告警。只暴露人格 id 与稳定原因码，不回显绝对路径或文件正文。
 *
 * @param id 目录名或可解析出的 id；无法取得时为 {@code unknown}
 * @param code 稳定原因码
 * @param message 已净化的简短说明
 */
public record PersonaDiagnostic(String id, String code, String message) {}
