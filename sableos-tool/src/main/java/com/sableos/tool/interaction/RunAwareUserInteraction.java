package com.sableos.tool.interaction;

import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.run.RunContext;
import java.util.List;

/**
 * Web 运行感知交互：无条件交互模式下，交互式运行由运行挂起层接管，其余渠道大声失败。
 *
 * <p>022 的交互挂起在 {@code ToolExecutor} 执行前拦截 ask_user，因此本实现只在绕过拦截时作为兜底。
 */
public final class RunAwareUserInteraction implements UserInteraction {

  @Override
  public String ask(String question) {
    return askStructured(new InteractionQuestionPayload(question, List.of(), true, null));
  }

  @Override
  public String askStructured(InteractionQuestionPayload payload) {
    RunContext context = RunContext.current();
    if (context != null && context.interactiveEnabled()) {
      throw new UnsupportedOperationException("交互式提问应由运行挂起层处理");
    }
    throw new UnsupportedOperationException("当前渠道不支持向用户提问；请使用交互模式运行");
  }
}
