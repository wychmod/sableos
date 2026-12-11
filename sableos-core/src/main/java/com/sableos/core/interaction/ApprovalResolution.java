package com.sableos.core.interaction;

/**
 * 042：一次目标解析的完整产物——绑定目标 + 展示预览。
 *
 * <p><b>为什么绑在一起返回</b>：预览的 diff 指纹必须与 {@code targetVersion} 的 {@code #diffSha256} 同源。 若让调用方先 {@code
 * resolve()} 再 {@code preview()}，两次调用之间文件可以被改，审批人看到的 diff 与批准绑定的 diff 就是两份不同的东西——恰恰是 022 / 025
 * 要堵的那个时间窗。解析器内部一次读取、一次计算、一并返回，才谈得上同源。
 *
 * @param target 审批绑定的目标（022 五字段口径）
 * @param preview 限长 + 脱敏的 diff 预览；该工具没有行级 diff 时为 {@code null}
 */
public record ApprovalResolution(ResolvedTarget target, ApprovalPreview preview) {}
