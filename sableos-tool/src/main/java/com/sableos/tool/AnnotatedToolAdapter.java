package com.sableos.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.ai.tool.ToolCallback;

/**
 * {@code @Tool} 注解管道的机制本体：把 Spring AI 扫描出的 {@link ToolCallback}（schema 已自动生成）包装成 {@link
 * SableTool}——内置工具与业务方方式三共用这条管道（技术方案 §6.5/§6.6）。
 *
 * <p>宪法 III：这里只借 Spring AI 的 schema 生成与方法反射调用；执行的发起方是 ToolExecutor，
 * 不存在框架自动执行路径。未声明的异常不捕获——ToolExecutor 统一转失败结果并落审计。{@link ToolFailureException} 是唯一的例外：{@code @Tool}
 * 方法的返回值只能表达成功，需要区分「不可重试 / 可重试」时抛它，这里还原成 {@link ToolResult#failure}。其它异常仍原样上抛。
 *
 * <p>021：构造时接收 {@link ToolExecutionAttributes}（由 {@code ToolRegistry.registerAnnotated} 从
 * {@code @ToolAttributes} 解析），供并行调度判定只读可并行。
 */
public class AnnotatedToolAdapter implements SableTool {

  private final ToolCallback callback;
  private final ToolExecutionAttributes executionAttributes;

  public AnnotatedToolAdapter(ToolCallback callback) {
    this(callback, ToolExecutionAttributes.DEFAULT_UNKNOWN);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ToolCallback 是 Spring AI 提供的无状态调用句柄（接口），构造注入即依赖注入本就必须持有协作者引用，"
              + "并非把可变内部表示暴露出去（本类无返回该字段的 getter，execute 只在方法栈内使用）。"
              + "撤销条件：一旦本类新增暴露 callback 的 getter，或对其做原地可变配置，须重新评估并移除本抑制。")
  public AnnotatedToolAdapter(ToolCallback callback, ToolExecutionAttributes executionAttributes) {
    this.callback = callback;
    this.executionAttributes =
        (executionAttributes == null)
            ? ToolExecutionAttributes.DEFAULT_UNKNOWN
            : executionAttributes;
  }

  @Override
  public ToolExecutionAttributes executionAttributes() {
    return executionAttributes;
  }

  @Override
  public String getName() {
    return callback.getToolDefinition().name();
  }

  @Override
  public String getDescription() {
    return callback.getToolDefinition().description();
  }

  @Override
  public String getInputSchema() {
    return callback.getToolDefinition().inputSchema();
  }

  @Override
  public ToolResult execute(JsonNode input) {
    // 037 US2：先按注册的 schema 校验必填与结构类型，把「工具执行异常：null」变成可定位的
    // 「缺少必填参数：path」。框架自己不强制 required，这一步是模型侧错误反馈的唯一定点。
    var contractProblem = ToolArgumentValidator.validate(getName(), getInputSchema(), input);
    if (contractProblem.isPresent()) {
      return ToolResult.failure(contractProblem.get(), false);
    }
    try {
      String output = callback.call(input == null ? "{}" : input.toString());
      return ToolResult.success(output);
    } catch (RuntimeException ex) {
      ToolFailureException signal = signalOf(ex);
      if (signal == null) {
        throw ex;
      }
      return ToolResult.failure(signal.getMessage(), signal.isRetryable());
    }
  }

  /** Spring AI 会把工具方法抛出的异常包进 {@code ToolExecutionException}，沿 cause 链找回信号。 */
  private static ToolFailureException signalOf(Throwable error) {
    Throwable current = error;
    while (current != null) {
      if (current instanceof ToolFailureException signal) {
        return signal;
      }
      current = current.getCause();
    }
    return null;
  }
}
