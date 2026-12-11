package com.sableos.tool.sandbox;

import java.util.List;

/**
 * 待校验动作的描述（技术方案 §6.7）：类型 + 目标（+ 可选的 Shell 参数）。
 *
 * <p>043 增加第三个字段 {@code arguments}：参数级授权需要在程序白名单之上再判子命令与参数范围，而 Shell 动作的「目标」仍然只有
 * 可执行文件。放成<b>可空</b>第三字段而不是新动作类型，是为了让既有 12 处 {@code new SandboxAction(type, target)} 调用点
 * 保持二参形态、行为完全不变——只有 {@link com.sableos.tool.builtin.ShellTools} 会带上参数。
 *
 * @param type 动作类型（四值定死，见 {@link ActionType}）
 * @param target 动作目标：文件路径 / 可执行文件 / URL
 * @param arguments Shell 结构化 argv（不含可执行文件本身）；{@code null} 表示「无参数信息，只比程序名」
 */
public record SandboxAction(ActionType type, String target, List<String> arguments) {

  /** 二参形态：非 Shell 动作与既有调用点用这个，参数信息为 {@code null}（不触发参数策略）。 */
  public SandboxAction(ActionType type, String target) {
    this(type, target, null);
  }

  public SandboxAction {
    arguments = (arguments == null) ? null : List.copyOf(arguments);
  }
}
