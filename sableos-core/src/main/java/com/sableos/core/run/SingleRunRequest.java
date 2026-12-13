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
 * @param cost 055：是否估算费用；{@code null} 表示跟随部署默认（{@code sableos.run.cost.enabled}）， {@code
 *     Boolean.TRUE} / {@code FALSE} 来自 CLI 的 {@code --cost} / {@code --no-cost}
 * @param exitOnPartial 056：v2 格式下是否把 {@code PARTIAL} 映射为退出码 3；{@code null} / {@code false} 保持 0。
 *     与旧格式同用属非法组合，由 CLI 阶段 A 拒绝
 */
public record SingleRunRequest(
    String agentName,
    String message,
    SingleRunOutputFormat outputFormat,
    Duration timeout,
    String sessionId,
    String operatorId,
    Boolean cost,
    Boolean exitOnPartial) {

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

  /** 033 既有 6 参兼容构造：费用开关跟随部署默认、不要求部分完成退出码。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId) {
    this(agentName, message, outputFormat, timeout, sessionId, operatorId, null, null);
  }

  /** 055 的 7 参兼容构造：费用开关显式、不要求部分完成退出码。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId,
      Boolean cost) {
    this(agentName, message, outputFormat, timeout, sessionId, operatorId, cost, null);
  }

  /** 本次请求是否要估算费用：显式值优先，未指定时为 {@code false}（由装配层用部署默认补齐）。 */
  public boolean costRequested() {
    return Boolean.TRUE.equals(cost);
  }

  /** 056：是否把 {@code PARTIAL} 映射为退出码 3。 */
  public boolean exitOnPartialRequested() {
    return Boolean.TRUE.equals(exitOnPartial);
  }

  /**
   * stage A 输入校验结果。
   *
   * @return 校验通过返回 null，否则返回公开错误
   */
  public SingleRunError stageOneInputError() {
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
    if (exitOnPartialRequested() && !outputFormat.isVersion2()) {
      return new SingleRunError(
          SingleRunError.INVALID_ARGUMENT, "--exit-on-partial 只支持 json2 / jsonl2 输出");
    }
    return null;
  }
}
