package com.sableos.core.run;

import com.sableos.core.skill.SkillSelection;
import java.time.Duration;
import java.util.List;

/**
 * 单次运行请求。
 *
 * @param agentName 目标 Agent（Profile 名）
 * @param message 非空用户输入
 * @param outputFormat stdout 输出模式
 * @param timeout 总执行预算
 * @param sessionId 可选复用会话；null 表示新建独立会话
 * @param operatorId 本地操作者标识
 * @param skills 051：本轮点名的已绑定 Skill 名（绑定目录名，去重保序）；空表 = 模型自主选择
 */
public record SingleRunRequest(
    String agentName,
    String message,
    SingleRunOutputFormat outputFormat,
    Duration timeout,
    String sessionId,
    String operatorId,
    List<String> skills) {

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
    skills = (skills == null) ? List.of() : List.copyOf(skills);
  }

  /** 051 之前的 6 参兼容构造：不点名任何 Skill（既有调用方零改动）。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId) {
    this(agentName, message, outputFormat, timeout, sessionId, operatorId, List.of());
  }

  /**
   * stage A 输入校验结果。
   *
   * <p>051：点名的 Skill 名在这里只做<b>语法</b>校验（安全名、空白、数量上限、去重），不读盘——阶段 A 是零 Spring 的入口，读软链会把它变成「拉容器才能报错」。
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
    SkillSelection.Result selection = SkillSelection.normalize(skills);
    if (selection.failed()) {
      return new SingleRunError(SingleRunError.INVALID_ARGUMENT, selection.error());
    }
    return null;
  }
}
