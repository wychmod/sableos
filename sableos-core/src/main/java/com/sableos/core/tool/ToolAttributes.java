package com.sableos.core.tool;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注在 {@code @Tool} 方法上，供 {@code ToolRegistry.registerAnnotated} 解析为 {@link
 * ToolExecutionAttributes}。
 *
 * <p>声明贴近方法本体：工具改名或新增时，契约测试{@code ToolAttributesClassificationTest} 能一次发现漏配。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ToolAttributes {

  /** 是否只读。 */
  boolean readOnly() default false;

  /** 是否允许并发（仅只读工具可为 true）。 */
  boolean parallelizable() default false;

  /** 副作用类别。 */
  SideEffectClass sideEffectClass() default SideEffectClass.UNKNOWN;
}
