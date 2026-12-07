package com.sableos.boot.tool;

import com.sableos.tool.ToolRegistry;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * 业务 {@code @Tool} Bean 的显式 opt-in 发现（独立 Java 工具扩展）。
 *
 * <p><b>为什么在 boot 而不是 sableos-tool</b>：扫描是容器级装配行为，依赖 Spring 的 Bean 枚举；{@code sableos-tool}
 * 只提供注册表本身。扫描结果全部经 {@link ToolRegistry#registerAnnotated(Object)} 登记，与内置工具走同一条反射解析
 * {@code @ToolAttributes} 的路径，不另写分类逻辑。
 *
 * <p><b>时序</b>：实现 {@link SmartInitializingSingleton}，在容器内全部单例实例化完成后执行，因此内置工具（{@code
 * ToolConfiguration} 里 {@code new} 出来的，不走 Bean）一定先于扫描结果登记，既有工具的可见顺序不变。
 *
 * <p><b>范围</b>：只扫 {@code base-packages} 命中的 Bean（空列表 = 不扫），且默认总开关关闭。内置工具不走 Bean，天然隔离； {@code
 * memoryTools} / {@code skillTools} 等既有工具 Bean 由装配层按实例身份排除，防止把已注册的内置工具再登记一遍。
 *
 * <p><b>冲突</b>：同名工具已存在时直接抛 {@link IllegalStateException} 拒绝启动，消息含工具名与新旧两个来源，绝不静默覆盖。
 *
 * <p><b>不启用 Spring AI 自动 tool 执行</b>：这里只复用 {@code ToolCallbacks} 的 schema 生成与 {@link ToolRegistry}
 * 的适配层，工具的调度仍然只归 {@code ReActLoop} + {@code ToolExecutor}（AGENTS §5.1 第 4 条）。
 */
public class ToolBeanScanner implements SmartInitializingSingleton {

  private static final Logger LOG = LoggerFactory.getLogger(ToolBeanScanner.class);

  private static final String CONFLICT_PREFIX = "业务 @Tool Bean 扫描失败：工具重名，拒绝启动: ";

  private final ListableBeanFactory beanFactory;

  private final ToolRegistry toolRegistry;

  /** 总开关；false 时连 Bean 枚举都不做。 */
  private final boolean enabled;

  /** 扫描的包前缀（含子包）；空列表 = 不扫任何包。 */
  private final List<String> basePackages;

  /** 装配层已注册的工具 Bean（按实例身份比较），扫描时跳过，避免重复登记内置工具。 */
  private final List<Object> excludedBeans;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ListableBeanFactory 与 ToolRegistry 都是注入的共享协作者（容器与注册表本就该是单例），"
              + "本类不返回它们、也不暴露其内部状态。撤销条件：新增返回其中任一字段的 getter。")
  public ToolBeanScanner(
      ListableBeanFactory beanFactory,
      ToolRegistry toolRegistry,
      boolean enabled,
      List<String> basePackages,
      List<Object> excludedBeans) {
    this.beanFactory = beanFactory;
    this.toolRegistry = toolRegistry;
    this.enabled = enabled;
    this.basePackages = basePackages == null ? List.of() : normalized(basePackages);
    this.excludedBeans = excludedBeans == null ? List.of() : List.copyOf(excludedBeans);
  }

  /** 容器刷新完成所有单例后自动扫描。 */
  @Override
  public void afterSingletonsInstantiated() {
    scan();
  }

  /**
   * 执行一次扫描并登记，返回本次新登记的工具名（按发现顺序）。
   *
   * @return 新登记的工具名；未启用或未配置包前缀时为空列表
   * @throws IllegalStateException 任一工具名与既有注册或同批扫描结果冲突
   */
  public List<String> scan() {
    if (!enabled) {
      return List.of();
    }
    if (basePackages.isEmpty()) {
      LOG.warn(
          "sableos.tools.bean-scan.enabled=true 但 sableos.tools.bean-scan.base-packages 为空，未扫描任何 Bean");
      return List.of();
    }

    List<String> registered = new ArrayList<>();
    Map<String, String> claimedInThisScan = new LinkedHashMap<>();
    for (String beanName : beanFactory.getBeanNamesForType(Object.class, false, false)) {
      // 只扫单例：原型 Bean 每次 getBean 都造新实例，扫描它们没有运行时意义，还会白白实例化一次。
      if (!beanFactory.isSingleton(beanName)) {
        continue;
      }
      Optional<Class<?>> candidate = candidateClass(beanName);
      if (candidate.isEmpty()) {
        continue;
      }
      Object bean = beanFactory.getBean(beanName);
      if (isExcluded(bean)) {
        LOG.debug("业务 @Tool Bean 扫描跳过装配层已注册的 Bean: bean={}", safe(beanName));
        continue;
      }
      Class<?> beanClass = candidate.get();
      List<String> names = namesOf(ToolCallbacks.from(bean));
      for (String name : names) {
        assertNoConflict(name, beanName, beanClass, claimedInThisScan);
      }
      claimedInThisScan.putAll(describe(names, beanName, beanClass));
      toolRegistry.registerAnnotated(bean);
      registered.addAll(names);
    }
    if (!registered.isEmpty()) {
      // 工具名来自业务方注解，入日志前必须净化；findsecbugs 只认方法体里的字面量写法（AGENTS §5.3）。
      LOG.info(
          "业务 @Tool Bean 扫描登记 {} 个工具: {}",
          registered.size(),
          registered.toString().replaceAll("[\r\n]", "_"));
    }
    return List.copyOf(registered);
  }

  /** 命中包前缀且至少声明一个 {@code @Tool} 方法时返回其用户类（剥掉 CGLIB 代理壳）。 */
  private Optional<Class<?>> candidateClass(String beanName) {
    Class<?> type = beanFactory.getType(beanName);
    if (type == null) {
      return Optional.empty();
    }
    Class<?> userClass = ClassUtils.getUserClass(type);
    if (!inBasePackages(userClass.getPackageName()) || !hasToolMethod(userClass)) {
      return Optional.empty();
    }
    return Optional.of(userClass);
  }

  private boolean inBasePackages(String packageName) {
    for (String prefix : basePackages) {
      // 前缀按包边界匹配：com.example.foo 不得命中 com.example.foobar
      if (packageName.equals(prefix) || packageName.startsWith(prefix + ".")) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasToolMethod(Class<?> type) {
    for (Method method : ReflectionUtils.getDeclaredMethods(type)) {
      if (method.isAnnotationPresent(Tool.class)) {
        return true;
      }
    }
    return false;
  }

  private boolean isExcluded(Object bean) {
    for (Object excluded : excludedBeans) {
      if (excluded == bean) {
        return true;
      }
    }
    return false;
  }

  private static List<String> namesOf(ToolCallback[] callbacks) {
    List<String> names = new ArrayList<>(callbacks.length);
    for (ToolCallback callback : callbacks) {
      names.add(callback.getToolDefinition().name());
    }
    return names;
  }

  private static Map<String, String> describe(
      List<String> names, String beanName, Class<?> beanClass) {
    Map<String, String> result = new LinkedHashMap<>();
    String source = "@Tool Bean " + beanClass.getName() + "（bean=" + beanName + "）";
    for (String name : names) {
      result.put(name, source);
    }
    return result;
  }

  /**
   * 启动期冲突判定：同批两个 Bean 撞名，或与内置 / MCP 装配期注册撞名，都直接失败。
   *
   * <p>先查本批已占用的名字再查注册表：前一个 Bean 已经登记进注册表，若顺序反了会把「两个业务 Bean 撞名」误报成「与内置工具撞名」。
   */
  private void assertNoConflict(
      String name, String beanName, Class<?> beanClass, Map<String, String> claimedInThisScan) {
    String previous = claimedInThisScan.get(name);
    if (previous != null) {
      throw new IllegalStateException(
          CONFLICT_PREFIX
              + name
              + "；已存在来源="
              + previous
              + "，新来源=@Tool Bean "
              + beanClass.getName()
              + "（bean="
              + beanName
              + "）");
    }
    if (toolRegistry.contains(name)) {
      throw new IllegalStateException(
          CONFLICT_PREFIX
              + name
              + "；已存在来源=内置工具或 MCP 工具（ToolConfiguration 装配期注册），新来源=@Tool Bean "
              + beanClass.getName()
              + "（bean="
              + beanName
              + "）");
    }
  }

  private static List<String> normalized(List<String> packages) {
    Set<String> values = new LinkedHashSet<>();
    for (String candidate : packages) {
      if (candidate != null && !candidate.isBlank()) {
        values.add(candidate.trim());
      }
    }
    return Collections.unmodifiableList(new ArrayList<>(values));
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
