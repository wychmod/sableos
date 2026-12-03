package com.sableos.tool.builtin;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SessionToolDiscoveryState;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置按需发现工具 {@code discover_tools}（021）：按名称 / 描述关键词检索当前运行已获准且可用的延迟工具， 命中后只写入当前会话的 {@link
 * SessionToolDiscoveryState}，下一轮其定义才进入模型可见列表。
 *
 * <p>安全边界：候选集只来自 {@link ToolAuthorizationService#discoverableTools}（已完成 Profile 声明、
 * 运行授权、可发现目录与注册表可用性的四重交集）；全局注册表中未授权的工具绝不会出现在结果里，防止枚举探测。
 *
 * <p>本工具不碰文件、进程或网络，因此没有 {@code Sandbox} 目标（与 {@code TodoTools} 同口径，见 {@code
 * ToolSandboxWiringTest.EXEMPTIONS}）。
 */
public class DiscoveryTools {

  /** 默认返回条数。 */
  static final int DEFAULT_LIMIT = 10;

  /** 返回条数上限。 */
  static final int MAX_LIMIT = 20;

  private static final String EMPTY_REPLY = "未找到匹配的已授权按需工具";

  private static final String FOUND_HEADER = "以下工具定义将在下一轮可见：";

  private static final String CAPACITY_REPLY = "本会话已发现工具数达到上限，未能再加入新的工具定义";

  /** 查询分词分隔符（空白）。 */
  private static final String KEYWORD_SEPARATOR = "\\s+";

  private final ToolAuthorizationService authorizationService;

  private final SessionToolDiscoveryState discoveryState;

  /**
   * @param authorizationService 授权过滤（候选集唯一来源）
   * @param discoveryState 当前会话发现状态
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：两个协作者均为注入的共享服务（授权过滤与按会话分桶的状态表），本类不返回它们、" + "也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter。")
  public DiscoveryTools(
      ToolAuthorizationService authorizationService, SessionToolDiscoveryState discoveryState) {
    this.authorizationService = authorizationService;
    this.discoveryState = discoveryState;
  }

  @Tool(name = "discover_tools", description = "按名称或描述关键词查找当前会话已获准的按需工具，命中后其定义将在下一轮可用")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String discoverTools(
      @ToolParam(required = true, description = "用于匹配工具名称或描述的关键词") String query,
      @ToolParam(required = false, description = "最多返回条数，默认 10，上限 20") Integer limit) {
    Profile profile = ProfileContext.current();
    String sessionId = TraceContext.business(TraceContext.MDC_SESSION_ID);
    if (profile == null || sessionId == null || sessionId.isBlank()) {
      throw new IllegalStateException("拿不到当前会话与 Profile，拒绝执行按需发现");
    }
    if (query == null || query.isBlank()) {
      throw new IllegalArgumentException("query 不能为空");
    }
    int effectiveLimit = clampLimit(limit);
    ToolGrant grant = ToolGrant.effectiveFor(profile);
    List<SableTool> candidates = authorizationService.discoverableTools(profile, grant);
    List<SableTool> matched = match(candidates, query, effectiveLimit);
    if (matched.isEmpty()) {
      return EMPTY_REPLY;
    }
    List<String> names = new ArrayList<>(matched.size());
    for (SableTool tool : matched) {
      names.add(tool.getName());
    }
    discoveryState.markDiscovered(sessionId, names);
    // 容量上限可能只接纳了部分命中；只宣告真正已进入会话可见集的定义，避免承诺下一轮不可见的工具。
    Set<String> visibleNames = discoveryState.discoveredTools(sessionId);
    List<SableTool> visible = new ArrayList<>(matched.size());
    for (SableTool tool : matched) {
      if (visibleNames.contains(tool.getName())) {
        visible.add(tool);
      }
    }
    if (visible.isEmpty()) {
      return CAPACITY_REPLY;
    }
    return render(visible);
  }

  /** 按空白分词，大小写不敏感；名称或描述命中任一关键词即算匹配。全词命中优先，其余按原声明顺序。 */
  private static List<SableTool> match(List<SableTool> candidates, String query, int limit) {
    List<String> keywords = new ArrayList<>();
    for (String token : query.trim().toLowerCase(Locale.ROOT).split(KEYWORD_SEPARATOR)) {
      if (!token.isBlank()) {
        keywords.add(token);
      }
    }
    Set<SableTool> matched = new LinkedHashSet<>();
    for (String keyword : keywords) {
      for (SableTool tool : candidates) {
        if (matches(tool, keyword) && matched.size() < limit) {
          matched.add(tool);
        }
      }
    }
    return List.copyOf(matched);
  }

  private static boolean matches(SableTool tool, String keyword) {
    String name = tool.getName() == null ? "" : tool.getName().toLowerCase(Locale.ROOT);
    String description =
        tool.getDescription() == null ? "" : tool.getDescription().toLowerCase(Locale.ROOT);
    return name.contains(keyword) || description.contains(keyword);
  }

  private static int clampLimit(Integer limit) {
    if (limit == null) {
      return DEFAULT_LIMIT;
    }
    if (limit < 1) {
      throw new IllegalArgumentException("limit 必须 ≥ 1");
    }
    return Math.min(limit, MAX_LIMIT);
  }

  private static String render(List<SableTool> matched) {
    StringBuilder text = new StringBuilder(FOUND_HEADER);
    for (SableTool tool : matched) {
      text.append('\n').append("- ").append(tool.getName()).append(": ");
      text.append(tool.getDescription() == null ? "" : tool.getDescription());
    }
    return text.toString();
  }
}
