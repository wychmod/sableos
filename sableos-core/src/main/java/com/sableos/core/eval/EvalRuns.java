package com.sableos.core.eval;

import com.sableos.core.run.RunContext;

/**
 * 评测运行在 {@code runs.entry_point} / {@code RunContext#entryPoint()} 里的固定取值（059）。
 *
 * <p>评测复用 030 的 {@link com.sableos.core.run.RunMode#PREFLIGHT} 运行语义（记忆提取硬排除、Hook 外发不落地、
 * 运行级访问收窄），但<b>不复用试跑策略</b>：试跑按部署配置裁决工具，评测要的是「题目自己指定允许工具 + 写 / 外发一律拒绝」。 两处按<b>入口名</b>区分：
 *
 * <ul>
 *   <li>{@code PreflightToolGate} 遇到本入口名直接放行，不套试跑白名单；
 *   <li>{@link EvalToolGuard} 只对本入口名的运行做副作用类工具拒绝。
 * </ul>
 *
 * <p>用入口名而不是新增 {@code RunMode} 枚举值：新值会让三处生产分支各加一条，且历史 {@code runs.mode} 数据要兼容。 入口名落在既有 {@code
 * runs.entry_point} 列，零迁移。
 */
public final class EvalRuns {

  /** 评测运行的入口名。 */
  public static final String ENTRY_POINT = "eval";

  /** 评测临时会话的渠道名（{@code session_id} 的第一段）。 */
  public static final String CHANNEL = "eval";

  private EvalRuns() {}

  /** 当前线程是否正在跑评测运行。 */
  public static boolean current() {
    return isEval(RunContext.current());
  }

  /** 给定运行上下文是否属于评测运行。 */
  public static boolean isEval(RunContext context) {
    return context != null && ENTRY_POINT.equals(context.entryPoint());
  }
}
