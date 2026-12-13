package com.sableos.core.eval;

/**
 * 评测的前置条件（059 D-04）：不满足时整集记 {@code ERROR}，而不是让每道题各自「莫名其妙地失败」。
 *
 * <p>目前唯一的前置条件是「评测工作区根必须落在沙箱文件白名单内」。不满足时 {@code read_file} 会在工具入口被 {@code Sandbox.enforce}
 * 直接拒绝，二十道题会得到二十个「缺读取证据」，看起来像模型能力问题。
 *
 * @param errorCode 稳定原因码（成功时为 null）
 * @param message 人类可读原因（成功时为 null）
 */
public record EvalPrecondition(String errorCode, String message) {

  /** 工作区未被沙箱白名单覆盖。 */
  public static final String EVAL_WORKSPACE_NOT_IN_SANDBOX = "EVAL_WORKSPACE_NOT_IN_SANDBOX";

  /** 全部条件满足。 */
  public static final EvalPrecondition OK = new EvalPrecondition(null, null);

  public EvalPrecondition {
    errorCode = (errorCode == null || errorCode.isBlank()) ? null : errorCode.trim();
    message = message == null ? null : message.replaceAll("[\r\n]", "_");
  }

  /** 是否不满足。 */
  public boolean failed() {
    return errorCode != null;
  }

  /** 不满足时的统一构造。 */
  public static EvalPrecondition workspaceNotInSandbox(String workspaceRoot) {
    return new EvalPrecondition(
        EVAL_WORKSPACE_NOT_IN_SANDBOX, "评测工作区根未纳入沙箱文件白名单，read_file 会被沙箱拒绝：" + workspaceRoot);
  }
}
