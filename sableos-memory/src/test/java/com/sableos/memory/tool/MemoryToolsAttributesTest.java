package com.sableos.memory.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolExecutionAttributes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;

/**
 * 021：长期记忆工具的执行属性契约——{@code recall_memory} 只读可并行，{@code save_memory} 写串行屏障。
 *
 * <p>注解在 {@code sableos-memory} 模块，无法从 {@code sableos-tool} 的契约测试覆盖（模块依赖方向不可反转： memory 不依赖
 * tool），故在归属模块内直接反射断言，解析路径由 core 的 {@link ToolAttributes} 契约保证。
 */
class MemoryToolsAttributesTest {

  @Test
  @DisplayName("recall_memory 只读可并行；save_memory 写串行（注解与 @Tool 同方法）")
  void memoryToolAttributes() throws Exception {
    ToolAttributes recall =
        MemoryTools.class
            .getDeclaredMethod("recallMemory", String.class)
            .getAnnotation(ToolAttributes.class);
    ToolAttributes save =
        MemoryTools.class
            .getDeclaredMethod("saveMemory", String.class, String.class)
            .getAnnotation(ToolAttributes.class);

    assertThat(recall).isNotNull();
    assertThat(
            new ToolExecutionAttributes(
                    recall.readOnly(), recall.parallelizable(), recall.sideEffectClass())
                .isParallelReadOnly())
        .isTrue();
    assertThat(save).isNotNull();
    assertThat(save.sideEffectClass()).isEqualTo(SideEffectClass.WRITE);
    assertThat(save.parallelizable()).isFalse();
  }

  @Test
  @DisplayName("@Tool 与 @ToolAttributes 成对出现（防止改方法名后注解失配）")
  void annotationsPairWithTool() throws Exception {
    for (String method : new String[] {"saveMemory", "recallMemory"}) {
      java.lang.reflect.Method target =
          (method.equals("saveMemory"))
              ? MemoryTools.class.getDeclaredMethod(method, String.class, String.class)
              : MemoryTools.class.getDeclaredMethod(method, String.class);
      assertThat(target.getAnnotation(Tool.class)).as("%s 的 @Tool", method).isNotNull();
      assertThat(target.getAnnotation(ToolAttributes.class))
          .as("%s 的 @ToolAttributes", method)
          .isNotNull();
    }
  }
}
