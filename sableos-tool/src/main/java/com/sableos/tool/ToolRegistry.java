package com.sableos.tool;

import com.sableos.core.profile.Profile;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;

/**
 * 工具注册表：三条注册路径（直接实现 / {@code @Tool} 注解 / MCP 适配器）在此统一为 {@link SableTool}， ReAct 循环与 ToolExecutor
 * 由此对来源无感知（技术方案 §6.2/§6.6）。
 *
 * <p>重名拒绝而非静默覆盖——两个来源打架时必须可查（US1.4）。注册表按名查、按 Profile 声明过滤， 不做任何执行与校验（执行归 ToolExecutor，校验归 Sandbox）。
 *
 * <p>021：注册 {@code @Tool} bean 时反射读取方法上的 {@link ToolAttributes} 生成 {@link
 * ToolExecutionAttributes}；运行期可禁用 / 摘除工具（{@link #setAvailable} / {@link #unregister}）， 由 {@link
 * #isAvailable} 供授权服务实时求值。
 */
public class ToolRegistry implements ToolCatalog {

  private final Map<String, SableTool> tools = new ConcurrentHashMap<>();

  /** 运行期禁用的工具名：仍可被解析（审计可区分「已禁用」与「未注册」），但授权层拒绝执行。 */
  private final Set<String> disabledTools = ConcurrentHashMap.newKeySet();

  /** 直接实现来源；重名 → {@link IllegalStateException} 点名，不覆盖。 */
  public void register(SableTool tool) {
    SableTool previous = tools.putIfAbsent(tool.getName(), tool);
    if (previous != null) {
      throw new IllegalStateException("工具重名，拒绝注册: " + tool.getName());
    }
  }

  /** {@code @Tool} 注解来源：schema 由 Spring AI 自动生成，逐方法包装为 SableTool 后注册（含 021 执行属性）。 */
  public void registerAnnotated(Object bean) {
    Map<String, ToolExecutionAttributes> attributes = attributesOf(bean);
    for (ToolCallback callback : ToolCallbacks.from(bean)) {
      String name = callback.getToolDefinition().name();
      register(
          new AnnotatedToolAdapter(
              callback, attributes.getOrDefault(name, ToolExecutionAttributes.DEFAULT_UNKNOWN)));
    }
  }

  /** 021：运行期禁用 / 恢复工具（MCP 探针失联时摘除可用性）。禁用不删除注册，审计仍可点名工具。 */
  public void setAvailable(String name, boolean available) {
    if (available) {
      disabledTools.remove(name);
    } else if (name != null) {
      disabledTools.add(name);
    }
  }

  /** 021：彻底摘除一个工具（例如 MCP server 断开）；返回是否存在过。 */
  public boolean unregister(String name) {
    disabledTools.remove(name);
    return tools.remove(name) != null;
  }

  @Override
  public boolean isAvailable(String name) {
    return tools.containsKey(name) && !disabledTools.contains(name);
  }

  public boolean contains(String name) {
    return tools.containsKey(name);
  }

  /** 当前被运行期禁用的工具名快照（诊断用）。 */
  public Set<String> disabledTools() {
    return Set.copyOf(disabledTools);
  }

  /** 只读快照（契约测试 MethodSource 遍历用）。 */
  public List<SableTool> all() {
    return List.copyOf(tools.values());
  }

  /** 按 Profile 的 tools 字段过滤：结果 = 声明列表中存在于注册表的项，不多不少；未知名跳过；顺序随声明。 */
  public List<SableTool> filterByNames(List<String> names) {
    List<SableTool> filtered = new ArrayList<>();
    for (String name : names) {
      SableTool tool = tools.get(name);
      if (tool != null) {
        filtered.add(tool);
      }
    }
    return filtered;
  }

  @Override
  public List<SableTool> toolsFor(Profile profile) {
    return filterByNames(profile.tools());
  }

  @Override
  public SableTool find(String name) {
    return tools.get(name);
  }

  /**
   * 反射读取 bean 上全部 {@code @Tool} 方法及其 {@code @ToolAttributes}。
   *
   * <p>为什么不按 {@code ToolCallback} 反查方法：Spring AI 的 callback 不携带原方法引用；按 {@code @Tool.name()}
   * 建索引是稳定的（与 schema 生成同源）。
   */
  private static Map<String, ToolExecutionAttributes> attributesOf(Object bean) {
    Map<String, ToolExecutionAttributes> result = new ConcurrentHashMap<>(16);
    for (Class<?> type = bean.getClass();
        type != null && type != Object.class;
        type = type.getSuperclass()) {
      for (Method method : type.getDeclaredMethods()) {
        Tool tool = method.getAnnotation(Tool.class);
        if (tool == null || tool.name().isBlank()) {
          continue;
        }
        ToolAttributes declared = method.getAnnotation(ToolAttributes.class);
        if (declared != null) {
          result.put(
              tool.name(),
              new ToolExecutionAttributes(
                  declared.readOnly(), declared.parallelizable(), declared.sideEffectClass()));
        }
      }
    }
    return result;
  }
}
