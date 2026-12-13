package com.sableos.core.checkpoint;

import java.util.List;

/**
 * 恢复前的只读上下文（057 FR-007）。
 *
 * <p>刻意只带「判定需要的最小事实」：运行标识、会话标识、Agent 名、最新快照、解析后的载荷、待核对项。058 的核对想加 Git 提交、文件指纹等
 * 信息时，由它自己从各自的端口读取，不把本类变成一个大杂烩——本类只是「恢复这个动作的输入」。
 *
 * @param runId 运行标识
 * @param sessionId 所属会话
 * @param profileName Agent 名（可能为 null：运行行缺失时）
 * @param latest 最新快照（非 null）
 * @param state 可恢复状态
 * @param payload 解析后的载荷；不可解析时为 null
 * @param pendingVerificationItems 待核对项的人类可读描述
 */
public record ResumeContext(
    String runId,
    String sessionId,
    String profileName,
    RunCheckpoint latest,
    ResumeState state,
    CheckpointPayload payload,
    List<String> pendingVerificationItems) {

  public ResumeContext {
    pendingVerificationItems =
        pendingVerificationItems == null ? List.of() : List.copyOf(pendingVerificationItems);
  }
}
