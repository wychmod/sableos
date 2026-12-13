package com.sableos.core.checkpoint;

/**
 * 恢复前的现场校验端口（057 FR-007；058 的真正实现在此换掉默认值）。
 *
 * <p><b>为什么本 feature 只给默认实现</b>：058 负责校验快照版本、会话归属、当前权限、Agent 与模型配置、工作目录、Git 提交与文件指纹、
 * 子任务状态，并结合工具审计核对写入 / 通知 / 外部调用。这些判定需要 058 的现场信息，本 feature 拿不到；把「默认全部通过」写死在这里、 让 058
 * 用同签名替换，恢复链路今天就是完整可跑的，而核对强度可以独立演进。
 *
 * <p>实现必须是**只读且快速**的：它在恢复受理之前同步执行，任何 IO 失败都应当返回 {@link Decision#blocked} 而不是抛异常——
 * 恢复被拦下是安全结论，恢复因为异常崩掉则不可诊断。
 */
public interface ResumePreflight {

  /**
   * 校验一次恢复是否允许。
   *
   * @param context 恢复上下文（运行、会话、快照、待核对项）
   * @return 校验结论
   */
  Decision check(ResumeContext context);

  /**
   * 校验结论。
   *
   * @param passed 是否通过
   * @param reasonCode 未通过时的稳定原因码（通过时为 null）
   * @param detail 未通过时的人类可读说明（通过时为 null）
   * @param pendingVerificationCount 需要人工核对的在外操作数（通过时也如实给出，供界面展示）
   */
  record Decision(boolean passed, String reasonCode, String detail, int pendingVerificationCount) {

    /** 通过：默认实现的返回值，也用于「尚无核对实现」的部署。 */
    public static Decision pass(int pendingVerificationCount) {
      return new Decision(true, null, null, pendingVerificationCount);
    }

    /**
     * 拦截。
     *
     * @param reasonCode 稳定原因码（058 定义具体取值）
     * @param detail 可读说明
     * @param pendingVerificationCount 待核对项数
     * @return 未通过的结论
     */
    public static Decision blocked(String reasonCode, String detail, int pendingVerificationCount) {
      return new Decision(false, reasonCode, detail, pendingVerificationCount);
    }
  }
}
