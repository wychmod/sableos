package com.sableos.boot.eval;

import com.sableos.core.eval.EvalToolGuard;
import com.sableos.core.tool.ToolPreExecutionGuard;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 评测工具守卫的装配（059 D-02）。
 *
 * <p>为什么单独一个配置类、还要 {@code @Primary}：执行器只注入一个 {@link ToolPreExecutionGuard}，044 的 043
 * `ShellArgumentGuard` 已经占住了它。评测守卫在内部先判「本线程是不是评测运行」，不是就放行，因此把两者合成**一个** bean 语义等价，又不改动 043 的部署形态：
 *
 * <pre>
 *   评测运行 + 副作用工具 → [DENIED:EVAL]（先于 shell 参数策略）
 *   评测运行 + 只读工具   → 交给 shell 参数守卫（它只认 shell 类工具名，对只读工具直接放行）
 *   普通 / 试跑运行       → 交给 shell 参数守卫，语义与 043 完全一致
 * </pre>
 *
 * <p>「先判评测」是刻意的：评测运行里 shell 本来就是副作用工具，不该等到参数策略再被拦一次。
 */
@Configuration
public class EvalToolGuardConfiguration {

  /**
   * 组合守卫：评测拒绝在前，shell 参数策略在后。
   *
   * <p>按 <b>bean 名</b>取 043 的守卫：同一类型现在有两个 bean（本 bean 是 {@code @Primary}），只按类型注入会命中自己， 造成自引用循环。名字是
   * 043 装配里固定的 {@code shellArgumentGuard}，两边改一处即启动失败，不会静默降级。
   *
   * @param shellArgumentGuard 043 的 shell 参数守卫（由 {@code ToolConfiguration} 提供）
   * @return 组合后的唯一执行前守卫
   */
  @Bean
  @Primary
  public ToolPreExecutionGuard evalAwarePreExecutionGuard(
      @org.springframework.beans.factory.annotation.Qualifier("shellArgumentGuard")
          ToolPreExecutionGuard shellArgumentGuard) {
    EvalToolGuard evalGuard = new EvalToolGuard();
    if (shellArgumentGuard == null) {
      return evalGuard;
    }
    return (toolName, argumentsJson) -> {
      ToolPreExecutionGuard.Decision evalDecision = evalGuard.check(toolName, argumentsJson);
      if (!evalDecision.allowed()) {
        return evalDecision;
      }
      return shellArgumentGuard.check(toolName, argumentsJson);
    };
  }
}
