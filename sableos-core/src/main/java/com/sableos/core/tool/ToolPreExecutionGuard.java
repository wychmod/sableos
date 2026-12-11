package com.sableos.core.tool;

/**
 * 工具执行的「参数级」前置守卫（043）：在授权、审批、生命周期钩子与试跑闸口之后、{@link SableTool#execute} 之前做最后一次 收窄判定。
 *
 * <p><b>为什么需要单独一个契约</b>：021 授权裁决的是「这个工具能不能用」，022 审批裁决的是「这一次动作人工批不批」，都回答
 * 不了「同一工具用<b>这组参数</b>算不算获准」。把参数判定塞进工具实现（如 {@code ShellTools}）无法满足验收口径——那时 {@code execute()}
 * 已经进入，审计只能落 {@code REAL}；放在执行器里，拒绝可以走既有的 {@link ToolExecutionMode#DENIED} 路径，{@code execute()}
 * 与进程启动都是零次。
 *
 * <p><b>只收窄不放大</b>：守卫返回 {@link Decision#allow()} 即代表「不做额外限制」，执行照旧；任何实现都不得因为守卫存在而
 * 放宽授权或审批的结论——它只在前序结论之上再加一道否决权。
 *
 * <p><b>不抛异常</b>：判定失败以 {@link Decision#deny(String)} 表达，拒绝原因直接进失败结果与审计；实现内部异常由执行器兜底为 失败，不会让一次工具调用炸穿
 * ReAct 循环。
 */
public interface ToolPreExecutionGuard {

  /**
   * 判定一次拟执行的工具调用。
   *
   * @param toolName 工具名（与 {@code ToolCallRequest.name()} 同值）
   * @param argumentsJson 模型给出的原始参数 JSON（可能为 null / 空白 / 非法 JSON，实现须自行容错）
   * @return 允许或拒绝；拒绝时 {@link Decision#reason()} 应是一条可直接展示、可直接落审计的可读原因
   */
  Decision check(String toolName, String argumentsJson);

  /**
   * 守卫裁决。
   *
   * @param allowed 是否允许执行
   * @param reason 拒绝原因（允许时为 null）；调用方原样写入失败结果与审计
   */
  record Decision(boolean allowed, String reason) {

    public static Decision allow() {
      return new Decision(true, null);
    }

    public static Decision deny(String reason) {
      return new Decision(false, reason);
    }
  }
}
