package com.sableos.core.run;

import com.sableos.core.skill.SkillSelection;
import java.time.Duration;
import java.util.List;

/**
 * 单次运行请求。
 *
 * @param agentName 目标 Agent（Profile 名）
 * @param message 非空用户输入；恢复请求下不参与（由 {@code resume} 标识）
 * @param outputFormat stdout 输出模式
 * @param timeout 总执行预算
 * @param sessionId 可选复用会话；null 表示新建独立会话
 * @param operatorId 本地操作者标识
 * @param cost 055：是否估算费用；{@code null} 表示跟随部署默认（{@code sableos.run.cost.enabled}）， {@code
 *     Boolean.TRUE} / {@code FALSE} 来自 CLI 的 {@code --cost} / {@code --no-cost}
 * @param skills 051：本轮点名的已绑定 Skill 名（绑定目录名，去重保序）；空表 = 模型自主选择
 * @param resume 057：为真表示这不是一次新任务，而是「恢复被中断的运行」——此时 {@code message} 不参与
 * @param resumeRunId 057：恢复目标（被中断的原运行标识）；{@code resume} 为假时忽略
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
    List<String> skills,
    boolean resume,
    String resumeRunId,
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
    skills = (skills == null) ? List.of() : List.copyOf(skills);
  }

  /** 033 既有 6 参兼容构造：费用跟随部署默认、不点名 Skill、不是恢复、不要求部分完成退出码。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId) {
    this(
        agentName,
        message,
        outputFormat,
        timeout,
        sessionId,
        operatorId,
        null,
        List.of(),
        false,
        null,
        null);
  }

  /** 055 的 7 参兼容构造：只给费用开关，不点名 Skill、不是恢复。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId,
      Boolean cost) {
    this(
        agentName,
        message,
        outputFormat,
        timeout,
        sessionId,
        operatorId,
        cost,
        List.of(),
        false,
        null,
        null);
  }

  /** 055 + 051 的 8 参构造：费用开关与点名 Skill 同时给出，不是恢复。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId,
      Boolean cost,
      List<String> skills) {
    this(
        agentName,
        message,
        outputFormat,
        timeout,
        sessionId,
        operatorId,
        cost,
        skills,
        false,
        null,
        null);
  }

  /** 056 的 8 参构造：费用开关与部分完成退出码同时给出，不点名 Skill、不是恢复。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId,
      Boolean cost,
      Boolean exitOnPartial) {
    this(
        agentName,
        message,
        outputFormat,
        timeout,
        sessionId,
        operatorId,
        cost,
        List.of(),
        false,
        null,
        exitOnPartial);
  }

  /** 051 的 7 参兼容构造：只点名 Skill，费用跟随部署默认、不是恢复。 */
  public SingleRunRequest(
      String agentName,
      String message,
      SingleRunOutputFormat outputFormat,
      Duration timeout,
      String sessionId,
      String operatorId,
      List<String> skills) {
    this(
        agentName,
        message,
        outputFormat,
        timeout,
        sessionId,
        operatorId,
        null,
        skills,
        false,
        null,
        null);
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
        agentName,
        null,
        outputFormat,
        DEFAULT_TIMEOUT,
        null,
        operatorId,
        null,
        List.of(),
        true,
        resumeRunId,
        null);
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
   * <p>051：点名的 Skill 名在这里只做<b>语法</b>校验（安全名、空白、数量上限、去重），不读盘——阶段 A 是零 Spring 的入口，读软链会把它变成「拉容器才能报错」。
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
    SkillSelection.Result selection = SkillSelection.normalize(skills);
    if (selection.failed()) {
      return new SingleRunError(SingleRunError.INVALID_ARGUMENT, selection.error());
    }
    if (exitOnPartialRequested() && !outputFormat.isVersion2()) {
      return new SingleRunError(
          SingleRunError.INVALID_ARGUMENT, "--exit-on-partial 只支持 json2 / jsonl2 输出");
    }
    return null;
  }
}
