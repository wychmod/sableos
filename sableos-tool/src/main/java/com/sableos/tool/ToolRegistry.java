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
 *
 * <p>028：MCP 工具按服务维度同步（{@link #registerMcpTools} / {@link #markServerUnavailable} / {@link
 * #unregisterServerTools}）；{@code toolsFor} 与 {@code findAll} 只返回可用工具（不向模型广告失联服务的工具）， 而 {@link
 * #find} 仍返回注册项，让授权层能精准判 {@code TOOL_UNAVAILABLE} 而不是 {@code UNKNOWN_TOOL}。
 */
public class ToolRegistry implements ToolCatalog {

  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ToolRegistry.class);

  private final Map<String, SableTool> tools = new ConcurrentHashMap<>();

  /** 运行期禁用的工具名：仍可被解析（审计可区分「已禁用」与「未注册」），但授权层拒绝执行。 */
  private final Set<String> disabledTools = ConcurrentHashMap.newKeySet();

  /** 028：工具 → 归属 MCP 服务名。非 MCP 工具不在表内。 */
  private final Map<String, String> toolOwners = new ConcurrentHashMap<>();

  /** 028：MCP 工具集合同步的互斥锁（纯内存操作，不用 {@code synchronized} 以免与虚拟线程纪律混淆）。 */
  private final java.util.concurrent.locks.ReentrantLock mcpSyncLock =
      new java.util.concurrent.locks.ReentrantLock();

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
    toolOwners.remove(name);
    return tools.remove(name) != null;
  }

  /**
   * 028：以 MCP 服务为维度原子同步工具集合。
   *
   * <p>规则：
   *
   * <ul>
   *   <li>本服务新增的工具注册进来，并从不可用集合移除；
   *   <li>本服务仍存在的工具刷新适配器引用（远端可能更新了 schema / 描述）；
   *   <li>本服务上次注册过、这次远端已删除的工具物理摘除；
   *   <li><b>不覆盖其他来源</b>的同名工具（内置工具或其他服务的工具），记 WARN 后跳过该条。
   * </ul>
   *
   * @param serverName 服务名
   * @param serverTools 本次 tools/list 结果对应的适配器
   * @return 实际可用（成功注册且未被禁用）的工具名列表
   */
  public List<String> registerMcpTools(String serverName, List<SableTool> serverTools) {
    mcpSyncLock.lock();
    try {
      return syncMcpTools(serverName, serverTools);
    } finally {
      mcpSyncLock.unlock();
    }
  }

  private List<String> syncMcpTools(String serverName, List<SableTool> serverTools) {
    java.util.Set<String> incoming = new java.util.HashSet<>();
    List<String> available = new ArrayList<>();
    for (SableTool tool : serverTools) {
      String name = tool.getName();
      String owner = toolOwners.get(name);
      if (owner != null && !owner.equals(serverName)) {
        LOG.warn(
            "MCP 工具重名，跳过该条：server={} tool={} owner={}", safe(serverName), safe(name), safe(owner));
        continue;
      }
      if (owner == null && tools.containsKey(name)) {
        // 内置 / 其他来源已占用该名：不覆盖。
        LOG.warn("MCP 工具与既有注册工具重名，跳过该条：server={} tool={}", safe(serverName), safe(name));
        continue;
      }
      tools.put(name, tool);
      toolOwners.put(name, serverName);
      disabledTools.remove(name);
      incoming.add(name);
      available.add(name);
    }
    // 摘除本服务上次注册、这次远端已不再提供的工具。
    for (String existing : List.copyOf(toolOwners.keySet())) {
      if (serverName.equals(toolOwners.get(existing)) && !incoming.contains(existing)) {
        tools.remove(existing);
        toolOwners.remove(existing);
        disabledTools.remove(existing);
      }
    }
    return List.copyOf(available);
  }

  /** 028：把某服务归属的全部工具标记为不可用（保留归属，便于授权层给出 TOOL_UNAVAILABLE）。 */
  public void markServerUnavailable(String serverName) {
    for (Map.Entry<String, String> entry : toolOwners.entrySet()) {
      if (serverName.equals(entry.getValue())) {
        disabledTools.add(entry.getKey());
      }
    }
  }

  /** 028：物理移除某服务归属的全部工具（用于 removeServer）。 */
  public void unregisterServerTools(String serverName) {
    for (String name : List.copyOf(toolOwners.keySet())) {
      if (serverName.equals(toolOwners.get(name))) {
        tools.remove(name);
        toolOwners.remove(name);
        disabledTools.remove(name);
      }
    }
  }

  /** 028：反查工具归属的 MCP 服务名（非 MCP 工具返回 empty）。 */
  public java.util.Optional<String> ownerServerOf(String toolName) {
    return java.util.Optional.ofNullable(toolOwners.get(toolName));
  }

  /** 028：某服务当前已注册的全部工具名（含已标记不可用的）。 */
  public List<String> toolsOfServer(String serverName) {
    List<String> names = new ArrayList<>();
    for (Map.Entry<String, String> entry : toolOwners.entrySet()) {
      if (serverName.equals(entry.getValue())) {
        names.add(entry.getKey());
      }
    }
    names.sort(java.util.Comparator.naturalOrder());
    return List.copyOf(names);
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

  /** 按 Profile 的 tools 字段过滤：结果 = 声明列表中存在于注册表且当前可用的项；未知名与不可用项跳过；顺序随声明。 */
  public List<SableTool> filterByNames(List<String> names) {
    List<SableTool> filtered = new ArrayList<>();
    for (String name : names) {
      SableTool tool = tools.get(name);
      if (tool != null && !disabledTools.contains(name)) {
        filtered.add(tool);
      }
    }
    return filtered;
  }

  /** 028：按名集合解析，只返回可用工具（不向模型广告失联服务工具）。 */
  @Override
  public List<SableTool> findAll(java.util.Collection<String> names) {
    if (names == null || names.isEmpty()) {
      return List.of();
    }
    List<SableTool> result = new ArrayList<>(names.size());
    for (String name : names) {
      // 单次 get + 判空：拆成 isAvailable(name) 再 get(name) 时，两步之间被并发 unregister 会塞进 null。
      SableTool tool = tools.get(name);
      if (tool != null && isAvailable(name)) {
        result.add(tool);
      }
    }
    return List.copyOf(result);
  }

  @Override
  public List<SableTool> toolsFor(Profile profile) {
    return filterByNames(profile.tools());
  }

  @Override
  public SableTool find(String name) {
    return tools.get(name);
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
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
