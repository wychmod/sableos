package com.sableos.core.run;

/**
 * 脱敏后的公开错误。
 *
 * @param code 稳定机器错误码
 * @param message 人类可读摘要（不含密钥、凭据或堆栈）
 */
public record SingleRunError(String code, String message) {

  public static final String INVALID_ARGUMENT = "INVALID_ARGUMENT";
  public static final String EMPTY_INPUT = "EMPTY_INPUT";
  public static final String INPUT_TOO_LARGE = "INPUT_TOO_LARGE";
  public static final String AGENT_NOT_FOUND = "AGENT_NOT_FOUND";
  public static final String SESSION_NOT_FOUND = "SESSION_NOT_FOUND";
  public static final String SESSION_AGENT_MISMATCH = "SESSION_AGENT_MISMATCH";

  /** 051：点名的 Skill 不在当前 Agent 的绑定集合内（受理前拒绝，零模型调用）。 */
  public static final String SKILL_NOT_BOUND = "SKILL_NOT_BOUND";

  public static final String SESSION_BUSY = "SESSION_BUSY";
  public static final String UNATTENDED_INTERACTION_UNSUPPORTED =
      "UNATTENDED_INTERACTION_UNSUPPORTED";
  public static final String PROVIDER_FAILURE = "PROVIDER_FAILURE";
  public static final String MODEL_CAPABILITY_VIOLATION = "MODEL_CAPABILITY_VIOLATION";
  public static final String EXECUTION_FAILED = "EXECUTION_FAILED";
  public static final String RUN_TIMED_OUT = "RUN_TIMED_OUT";
  public static final String RUN_CANCELLED = "RUN_CANCELLED";

  /** 057：恢复相关。{@code RESUME_UNAVAILABLE} 表示本次部署未启用断点续执行。 */
  public static final String RESUME_UNAVAILABLE = "RESUME_UNAVAILABLE";

  /** 057：恢复被现场校验拦下（原因码见 message 前缀）。 */
  public static final String RESUME_BLOCKED = "RESUME_BLOCKED";

  /** 057：恢复目标运行不存在。 */
  public static final String RUN_NOT_FOUND = "RUN_NOT_FOUND";

  /** 057：会话里找不到可续跑的原任务消息。 */
  public static final String RESUME_NO_USER_MESSAGE = "RESUME_NO_USER_MESSAGE";

  /** 057：原运行的剩余预算已耗尽，恢复不得重新给满默认预算。 */
  public static final String RESUME_BUDGET_EXHAUSTED = "RESUME_BUDGET_EXHAUSTED";
}
