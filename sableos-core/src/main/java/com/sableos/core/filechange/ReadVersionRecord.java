package com.sableos.core.filechange;

import java.time.Instant;

/**
 * 一次成功的 {@code read_file} 所读内容的版本记录（044）。
 *
 * <p>与 025 的会话级 {@link FileVersionTracker} 分开：tracker 只保存「本会话最后一次看到的版本」，会被后续读取覆盖；
 * 本记录<b>绑定到单次读取结果</b>（按 {@code toolCallId} 关联），因此同一会话先后读同一文件的旧 / 新版本可以各自标记。
 *
 * @param path 模型请求的路径原文（用于模型可见的说明与诊断，可含相对路径）
 * @param realPath 解析后的规范真实路径（{@link FilePaths#normalize} 口径，用于去重与核验）
 * @param startLine 本次返回的首行行号（1 起算）
 * @param endLine 本次返回的末行行号（含；与 {@code startLine} 一起构成行范围）
 * @param sha256 读取时刻文件内容的 SHA-256（{@link FilePaths#sha256} 口径）；为空表示没有版本记录
 * @param sizeBytes 读取时刻的字节数（只用于诊断，不参与匹配）
 * @param readAt 读取时刻
 * @param toolCallId 本次读取对应的工具调用标识；直接调用工具（无执行器上下文）时为 {@code null}
 */
public record ReadVersionRecord(
    String path,
    String realPath,
    int startLine,
    int endLine,
    String sha256,
    long sizeBytes,
    Instant readAt,
    String toolCallId) {

  /** 是否有可核验的内容版本（旧会话 / 无受保护装配时为 false）。 */
  public boolean hasVersion() {
    return sha256 != null && !sha256.isBlank();
  }
}
