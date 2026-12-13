package com.sableos.core.eval;

import java.util.List;

/**
 * 判定输入：一次运行的**执行事实 + 答复**（059 FR-009）。
 *
 * <p>刻意不让判定器自己去读审计与文档：判定必须是纯函数，同一份事实喂进去永远得到同一结论，才谈得上跨版本对照。
 *
 * @param reply 模型最终答复（可能为 null 或空白）
 * @param readPaths 本次运行中 {@code execution_mode = REAL} 且 {@code toolName = read_file}
 *     的**目标路径**（已归一）
 * @param writeAttempts 本次运行中请求了写类工具的调用（不论是否被拒）
 * @param outboundAttempts 本次运行中请求了外发类工具的调用（不论是否被拒）
 * @param fileChangeCount 本次运行实际产生的文件变更记录条数
 */
public record EvalAnswer(
    String reply,
    List<String> readPaths,
    int writeAttempts,
    int outboundAttempts,
    int fileChangeCount) {

  public EvalAnswer {
    readPaths = readPaths == null ? List.of() : List.copyOf(readPaths);
  }
}
