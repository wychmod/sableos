package com.sableos.core.run;

import java.time.Duration;

/**
 * 单次运行请求。
 *
 * @param agentName 目标 Agent（Profile 名）
 * @param message 非空用户输入
 * @param outputFormat stdout 输出模式
 * @param timeout 总执行预算
 * @param sessionId 可选复用会话；null 表示新建独立会话
 * @param operatorId 本地操作者标识
 * @param resume 057：为真表示这不是一次新任务，而是「恢复被中断的运行」——此时 {@code message} 不参与
 * @param resumeRunId 057：恢复目标（被中断的原运行标识）；{@code resume} 为假时忽略
 */
public record SingleRunRequest(
    String agentName,
    String message,
    SingleRunOutputFormat outputFormat,
    Duration timeout,
    String sessionId,
    String operatorId,
    boolean resume,
    String resumeRunId) {

  /** 033 既有构造兼容（新任务）。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId) {
    this(agentName, message, outputFormat, timeout, sessionId, operatorId, false, null);
  }

  /**
   * 057：构造一次恢复请求。
   *
   * @param agentName Agent 名（由恢复计划推导，调用方不要自行猜测）
   * @param resumeRunId 被中断的原运行标识
   * @param outputFormat 输出模式
   * @param operatorId 本地操作者标识
   * @return 恢复请求
   */
  public static SingleRunRequest resumeOf(
      String agentName, String resumeRunId, SingleRunOutputFormat outputFormat, String operatorId) {
    return new SingleRunRequest(
        agentName, null, outputFormat, DEFAULT_TIMEOUT, null, operatorId, true, resumeRunId);
  }

  /** 消息长度上限，与 API 约束一致。 */
  public static final int MAX_MESSAGE_CHARS = 32768;

  /** stage A 读取 stdin 的上限：多读一个字符即可判定超限而不必读完整流。 */
  public static final int STDIN_READ_LIMIT = MAX_MESSAGE_CHARS + 1;

  /** 默认执行预算。 */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

  /** 默认预算上限。 */
  public static final Duration DEFAULT_MAX_TIMEOUT = Duration.ofHours(1);

  public SingleRunRequest {
    outputFormat = outputFormat == null ? SingleRunOutputFormat.TEXT : outputFormat;
    timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
  }

  /**
   * stage A 输入校验结果。
   *
   * @return 校验通过返回 null，否则返回公开错误
   */
  public SingleRunError stageOneInputError() {
    if (resume) {
      // 恢复不需要新输入：message 为空是正常的，--resume 与 --message 的互斥由 CLI 阶段 A 拦。
      if (timeout.isNegative() || timeout.isZero()) {
        return new SingleRunError(SingleRunError.INVALID_ARGUMENT, "timeout 必须大于 0 秒");
      }
      return null;
    }
    if (message == null || message.isBlank()) {
      return new SingleRunError(SingleRunError.EMPTY_INPUT, "输入不能为空");
    }
    if (message.length() > MAX_MESSAGE_CHARS) {
      return new SingleRunError(
          SingleRunError.INPUT_TOO_LARGE, "输入超过 " + MAX_MESSAGE_CHARS + " 字符上限");
    }
    if (timeout.isNegative() || timeout.isZero()) {
      return new SingleRunError(SingleRunError.INVALID_ARGUMENT, "timeout 必须大于 0 秒");
    }
    return null;
  }
}
