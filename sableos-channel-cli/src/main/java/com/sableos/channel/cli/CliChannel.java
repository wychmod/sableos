package com.sableos.channel.cli;

import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunEventSubscriber;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.Principal;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.session.SessionQuery;
import com.sableos.core.terminal.InputRole;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.ShortcutCommandRegistry;
import com.sableos.core.terminal.ShortcutResolution;
import com.sableos.core.terminal.TerminalInputArbiter;
import com.sableos.core.terminal.TerminalShortcutCommand;
import com.sableos.core.terminal.TerminalViewMode;
import com.sableos.core.terminal.WorkspacePathCompleter;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.trace.TraceContext;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * {@code sableos chat} 的交互通道（技术方案 §8.4）：读 stdin、写 stdout，维护当前 Session，每行交给引擎，{@code /quit} 退出。
 *
 * <p>CLI 是消息进出的门，不是干活的人——本类没有任何 Agent 智能，就是"读—转交—打印"的壳（课件骨架）： 想、调模型、执行工具全在 {@link AgentService}
 * 里。channel 字面量 {@code "cli"} 只作为三元组参数提供， session_id 拼接在 {@link SessionManager} 内部（不变量 H4④）。
 *
 * <p>框架无关（只依赖 core），可写纯单测：{@link #run(String, String, BufferedReader, PrintStream)} 供测试注入脚本化
 * stdin/stdout。026 起新增增强入口，保留全部旧构造器与旧重载的既有行为。
 */
public class CliChannel {

  private static final String QUIT = "/quit";
  private static final Duration CLI_RUN_TIMEOUT = Duration.ofHours(1);
  private static final String ENTRY_POINT_CLI = "cli";
  private static final String VIEW_DETAIL = "detail";
  private static final String VIEW_COMPACT = "compact";
  private static final String ARG_SEPARATOR = "\\s+";

  private final AgentService agentService;
  private final SessionManager sessionManager;
  private final CliChannelDependencies dependencies;

  public CliChannel(AgentService agentService, SessionManager sessionManager) {
    this(agentService, sessionManager, CliChannelDependencies.minimal());
  }

  /** 026 增强构造：注入运行事件、补全、快捷命令与主体等可选协作者。 */
  public CliChannel(
      AgentService agentService,
      SessionManager sessionManager,
      CliChannelDependencies dependencies) {
    this.agentService = agentService;
    this.sessionManager = sessionManager;
    this.dependencies = dependencies == null ? CliChannelDependencies.minimal() : dependencies;
  }

  /** 从终端进入交互对话，直到 {@code /quit} 或 EOF。不新开时走使用面默认。 */
  public void run(String profileName, String userId) {
    run(profileName, userId, false, null, stdinReader(), System.out);
  }

  /**
   * 从终端进入交互对话。
   *
   * @param profileName Agent 运行配置名
   * @param userId 用户标识
   * @param startNew 为 true 时新开一条，不接着粘性会话
   * @param sessionId 非空时只继续这一条；不存在则退出且不新建
   */
  public void run(String profileName, String userId, boolean startNew, String sessionId) {
    run(profileName, userId, startNew, sessionId, stdinReader(), System.out);
  }

  /**
   * 交互循环（可见给单测）：维护一个当前会话，逐行读入、交给引擎、打印回复。
   *
   * @param profileName Agent 运行配置名
   * @param userId 用户标识（三元组之一；session_id 由 SessionManager 拼接）
   * @param in 输入源
   * @param out 输出目标
   */
  void run(String profileName, String userId, BufferedReader in, PrintStream out) {
    run(profileName, userId, false, null, in, out);
  }

  /**
   * 交互循环（可见给单测）。先按意图打开会话，再逐行转交。
   *
   * @param profileName Agent 运行配置名
   * @param userId 用户标识
   * @param startNew 为 true 时新开一条
   * @param sessionId 指定已有会话；与 {@code startNew} 同时给出，或标识不存在时，不新建
   * @param in 输入源
   * @param out 输出目标
   */
  public void run(
      String profileName,
      String userId,
      boolean startNew,
      String sessionId,
      BufferedReader in,
      PrintStream out) {
    Session session = openConversation(profileName, userId, startNew, sessionId, out);
    if (session == null) {
      return;
    }
    out.printf("已连接 Agent [%s]，输入 %s 退出。%n", profileName, QUIT);
    while (true) {
      out.print("> ");
      String line = readLine(in);
      // EOF（Ctrl-D / 管道结束）等同退出——不抛堆栈
      if (line == null || QUIT.equals(line.trim())) {
        out.println("再见。");
        return;
      }
      if (line.isBlank()) {
        continue;
      }
      // 关键一步：把这句话连同 Session 交给引擎（里面跑 ReAct 循环），CLI 到此撒手等结果
      try {
        String reply = agentService.process(session, line);
        out.println(reply);
      } catch (com.sableos.core.interaction.SessionBusyException busy) {
        out.println(
            "会话正在等待交互响应，暂不可发送新消息（runId="
                + busy.waitingRunId()
                + "，requestId="
                + busy.waitingRequestId()
                + "）。请先在 Web 管理台完成答复或审批。");
      }
    }
  }

  /**
   * 026 增强交互入口：共享单读端、事件渲染、会话选择、文件补全与受控快捷命令。
   *
   * @param options 启动参数
   * @param arbiter 与 {@code ask_user} 共享的终端输入仲裁器；为空时用本方法自建一个
   * @param out 输出目标
   */
  public void run(CliChatOptions options, TerminalInputArbiter arbiter, PrintStream out) {
    CliChatOptions effective =
        options == null ? CliChatOptions.of("default", "unknown", false, null) : options;
    TerminalInputArbiter input =
        arbiter == null ? new SequentialTerminalInputArbiter(stdinReader(), out) : arbiter;
    RunEventRenderer renderer = new RunEventRenderer(out, effective.renderMode());
    input.setViewSwitchHandler(
        control -> {
          TerminalViewMode next = applyViewCommand(renderer, viewArgument(control));
          out.println("视图切换为 " + next.name().toLowerCase(Locale.ROOT));
        });

    // 051：点名 Skill 的绑定校验必须先于任何会话创建（`--session` 只读探测，不新建）。
    SkillSelectionResult skillSelection = resolveInitialSkills(effective, out);
    if (skillSelection.failed()) {
      out.println(skillSelection.error());
      return;
    }
    SkillTurnState skills = new SkillTurnState(skillSelection.skills());

    Session session = openInitialSession(effective, input, out);
    if (session == null) {
      return;
    }
    out.printf("已连接 Agent [%s]，会话 %s。输入 %s 退出。%n", session.profileName(), session.id(), QUIT);
    while (true) {
      String line = input.readLine(InputRole.CHAT_LOOP, "> ");
      if (line == null || QUIT.equals(line.trim())) {
        out.println("再见。");
        return;
      }
      if (line.isBlank()) {
        // 空行不触发运行，因此也不消费 --skill：它留给下一条真实输入（规格的 Edge Case）。
        continue;
      }
      String trimmed = line.trim();
      if (trimmed.startsWith("/")) {
        Session next = handleCommand(trimmed, session, effective, renderer, input, out);
        if (next == null) {
          return;
        }
        session = next;
        continue;
      }
      runTurn(session, line, skills.consume(), renderer, out);
    }
  }

  /**
   * 051：启动前的 Skill 绑定校验。
   *
   * <p>目标 Agent 的取法：{@code --session} 用只读 {@code SessionManager.get} 取该会话所属 Agent（不存在即报「会话不存在」， 与后续
   * {@code openConversation} 的口径一致，且不会新建）；否则取 {@code --profile}。校验失败时**不创建任何会话**。
   */
  private SkillSelectionResult resolveInitialSkills(CliChatOptions options, PrintStream out) {
    if (options.skills().isEmpty()) {
      return SkillSelectionResult.ok(List.of());
    }
    String agentName = options.profileName();
    if (options.sessionId() != null) {
      Optional<Session> existing = sessionManager.get(options.sessionId());
      if (existing.isEmpty()) {
        return SkillSelectionResult.failed("会话不存在: " + safeDetail(options.sessionId()));
      }
      agentName = existing.get().profileName();
    }
    com.sableos.core.skill.SkillSelection.Result checked =
        com.sableos.core.skill.SkillSelection.checkBindings(
            dependencies.contextLoader(), agentName, options.skills());
    if (checked.failed()) {
      return SkillSelectionResult.failed(safeDetail(checked.error()));
    }
    out.printf("本轮点名 Skill：%s（仅对启动后的第一轮输入生效）%n", String.join(", ", checked.skills()));
    return SkillSelectionResult.ok(checked.skills());
  }

  private static String safeDetail(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  /**
   * 051：启动参数里点名集合的**本轮**载体。
   *
   * <p>刻意用局部对象而不是字段 / {@code ThreadLocal}：`sableos chat` 一次进程只有一个对话循环，`consume()` 在第一次
   * 真实输入时取走并清空，之后的轮次自然拿到空列表——「只对当前任务有效」由结构保证，而不是靠每个分支记得清理。
   */
  private static final class SkillTurnState {

    private List<String> pending;

    private SkillTurnState(List<String> pending) {
      this.pending = pending == null ? List.of() : List.copyOf(pending);
    }

    /** 取走本轮点名集合；第二次及以后调用返回空列表。 */
    private List<String> consume() {
      List<String> current = pending;
      pending = List.of();
      return current;
    }
  }

  /** 启动前校验收敛结果（失败时已带好人类可读消息）。 */
  private record SkillSelectionResult(List<String> skills, String error) {

    private static SkillSelectionResult ok(List<String> skills) {
      return new SkillSelectionResult(skills, null);
    }

    private static SkillSelectionResult failed(String error) {
      return new SkillSelectionResult(List.of(), error);
    }

    private boolean failed() {
      return error != null;
    }
  }

  private Session openInitialSession(
      CliChatOptions options, TerminalInputArbiter input, PrintStream out) {
    if (!options.select()) {
      return openConversation(
          options.profileName(), options.userId(), options.startNew(), options.sessionId(), out);
    }
    SessionQuery query =
        new SessionQuery(
            options.filterKeyword(),
            options.filterAgent(),
            options.filterStatus(),
            null,
            null,
            null,
            options.pageSize());
    Optional<SessionListItem> selected =
        new InteractiveSessionSelector(sessionManager)
            .select(query, dependencies.principal(), input, out);
    if (selected.isEmpty()) {
      out.println("未选择会话。");
      return null;
    }
    // 选中后复用 --session 的显式继续路径，失败绝不隐式新建。
    return openConversation(
        selected.get().profileName(), options.userId(), false, selected.get().id(), out);
  }

  /**
   * @return 下一轮使用的会话；{@code null} 表示退出
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只对固定 ASCII 枚举名做小写化后展示；Locale.ROOT 已固定规则，非自然语言大小写映射。")
  private Session handleCommand(
      String command,
      Session session,
      CliChatOptions options,
      RunEventRenderer renderer,
      TerminalInputArbiter input,
      PrintStream out) {
    int space = command.indexOf(' ');
    String name = space < 0 ? command : command.substring(0, space);
    String args = space < 0 ? "" : command.substring(space + 1).trim();
    switch (name) {
      case QUIT:
        out.println("再见。");
        return null;
      case "/help":
        printHelp(session, out);
        return session;
      case "/sessions":
        return selectAndContinue(session, options, args, input, out);
      case "/new":
        Session fresh = openConversation(session.profileName(), options.userId(), true, null, out);
        return fresh == null ? session : fresh;
      case "/view":
        TerminalViewMode next = applyViewCommand(renderer, args);
        out.println("当前视图：" + next.name().toLowerCase(Locale.ROOT));
        return session;
      case "/files":
        listFiles(args, out);
        return session;
      default:
        return runShortcut(name, args, session, renderer, out);
    }
  }

  private Session runShortcut(
      String name, String args, Session session, RunEventRenderer renderer, PrintStream out) {
    ShortcutCommandRegistry registry = dependencies.shortcutCommandRegistry();
    if (registry == null) {
      out.println("未知命令：" + name);
      return session;
    }
    Profile profile = resolveProfile(session);
    ToolGrant grant = ToolGrant.effectiveFor(profile);
    ShortcutResolution resolution = registry.resolveForExecution(name, profile, grant);
    if (!resolution.allowed()) {
      recordDeniedShortcut(session, resolution);
      out.println("命令被拒绝：" + resolution.message());
      return session;
    }
    TerminalShortcutCommand command = resolution.command();
    if (command == null || command.kind() == com.sableos.core.terminal.ShortcutKind.BUILTIN) {
      out.println("内部命令处理异常：" + name);
      return session;
    }
    runTurn(session, expandCommand(command, args), renderer, out);
    return session;
  }

  private Session selectAndContinue(
      Session current,
      CliChatOptions options,
      String keyword,
      TerminalInputArbiter input,
      PrintStream out) {
    // /sessions 后的非空词是本次搜索关键词，覆盖启动时 --keyword；其余筛选保持启动口径。
    String effectiveKeyword =
        keyword == null || keyword.isBlank() ? options.filterKeyword() : keyword.trim();
    SessionQuery query =
        new SessionQuery(
            effectiveKeyword,
            options.filterAgent(),
            options.filterStatus(),
            null,
            null,
            null,
            options.pageSize());
    Optional<SessionListItem> selected =
        new InteractiveSessionSelector(sessionManager)
            .select(query, dependencies.principal(), input, out);
    if (selected.isEmpty()) {
      out.println("已取消会话切换。");
      return current;
    }
    Session next =
        openConversation(
            selected.get().profileName(), options.userId(), false, selected.get().id(), out);
    return next == null ? current : next;
  }

  private void printHelp(Session session, PrintStream out) {
    out.println("可用命令：");
    ShortcutCommandRegistry registry = dependencies.shortcutCommandRegistry();
    if (registry == null) {
      out.println("  /quit      退出");
      out.println("  /sessions  搜索并选择会话");
      out.println("  /new       新开会话");
      out.println("  /view      切换视图");
      out.println("  /files     列出允许范围内的文件");
      return;
    }
    Profile profile = resolveProfile(session);
    for (TerminalShortcutCommand command :
        registry.listAvailable(profile, ToolGrant.effectiveFor(profile))) {
      out.printf("  /%-12s %s%n", command.name(), command.description());
    }
  }

  private void listFiles(String prefix, PrintStream out) {
    WorkspacePathCompleter completer = dependencies.workspacePathCompleter();
    if (completer == null) {
      out.println("当前环境未启用工作区文件补全。");
      return;
    }
    List<String> matches = completer.complete(prefix);
    if (matches.isEmpty()) {
      out.println("当前工作区允许范围内未找到匹配文件。");
      return;
    }
    for (String match : matches) {
      out.println("  " + match);
    }
  }

  private void recordDeniedShortcut(Session session, ShortcutResolution resolution) {
    if (dependencies.toolInvocationAuditor() == null || resolution.deniedToolName() == null) {
      return;
    }
    String tool = resolution.deniedToolName();
    String commandName = resolution.command() == null ? "unknown" : resolution.command().name();
    String error =
        resolution.denialDecision() == null
            ? resolution.message()
            : resolution.denialDecision().message();
    dependencies
        .toolInvocationAuditor()
        .record(
            session.id(),
            RunContext.currentRunId(),
            "shortcut:" + commandName + ":" + tool,
            tool,
            null,
            null,
            false,
            error,
            ToolExecutionMode.DENIED,
            0L);
  }

  /** 026 既有入口：本轮不点名任何 Skill。 */
  private void runTurn(
      Session session, String message, RunEventRenderer renderer, PrintStream out) {
    runTurn(session, message, List.of(), renderer, out);
  }

  /**
   * 051：带本轮点名集合的一轮对话。
   *
   * <p>点名集合只写在本轮 {@link RunContext} 上，运行结束随作用域失效；{@code Session} 与持久化历史一字不动。 没有运行协调器（无法承载本轮上下文）时
   * fail-closed 拒绝，绝不「静默忽略点名」——那会让用户以为 Skill 生效了。
   */
  private void runTurn(
      Session session,
      String message,
      List<String> skills,
      RunEventRenderer renderer,
      PrintStream out) {
    RunCoordinator coordinator = dependencies.runCoordinator();
    RunEventBus bus = dependencies.runEventBus();
    if (coordinator == null || bus == null) {
      if (skills != null && !skills.isEmpty()) {
        out.println("当前环境无法承载本轮 Skill 点名（缺少运行协调器），本轮未发送。");
        return;
      }
      String reply = agentService.process(session, message);
      if (reply != null && !reply.isEmpty()) {
        out.println(reply);
      }
      return;
    }
    Principal principal = dependencies.principal();
    String owner = principal != null && principal.isAuthenticated() ? principal.id() : null;
    var waiting = coordinator.waitingForSession(session.id());
    if (waiting.isPresent()) {
      out.println("会话正在等待交互响应，暂不可发送新消息（runId=" + waiting.get().runId() + "）。请先在 Web 管理台完成答复或审批。");
      return;
    }
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                ENTRY_POINT_CLI,
                RunMode.NORMAL,
                owner,
                TraceContext.traceId(),
                CLI_RUN_TIMEOUT,
                null));
    try (AutoCloseable ignored = bus.subscribe(runId, new RendererSubscriber(renderer))) {
      coordinator.publishAccepted(runId);
      try (RunContext.Scope scope = RunContext.open(coordinator.context(runId))) {
        // 051：点名挂到本次运行的上下文上（运行结束即失效，下一轮自然回到自动选择）。
        if (skills != null && !skills.isEmpty()) {
          RunContext.current().selectedSkills(skills);
        }
        agentService.process(session, message);
      }
      completeIfStillActive(coordinator, runId);
    } catch (RuntimeException failure) {
      out.println("运行失败：" + failure.getMessage());
      failIfStillActive(coordinator, runId, failure);
    } catch (Exception closeFailure) {
      // 订阅关闭失败不影响对话主流程；运行终态已由协调器落库。
    }
  }

  private static void completeIfStillActive(RunCoordinator coordinator, String runId) {
    boolean active =
        coordinator.find(runId).map(record -> !record.status().isTerminal()).orElse(false);
    if (active) {
      coordinator.complete(runId);
    }
  }

  private static void failIfStillActive(
      RunCoordinator coordinator, String runId, RuntimeException failure) {
    boolean active =
        coordinator.find(runId).map(record -> !record.status().isTerminal()).orElse(false);
    if (active) {
      coordinator.fail(runId, failure);
    }
  }

  private Profile resolveProfile(Session session) {
    ProfileRegistry registry = dependencies.profileRegistry();
    return registry == null ? null : registry.get(session.profileName());
  }

  private static String expandCommand(TerminalShortcutCommand command, String args) {
    String argument = args == null ? "" : args;
    if (command.kind() == com.sableos.core.terminal.ShortcutKind.CUSTOM_TOOL) {
      return expandCustomTool(command, argument);
    }
    String template = command.promptTemplate() == null ? argument : command.promptTemplate();
    return template.replace("{args}", argument).replace("{files}", "");
  }

  private static String expandCustomTool(TerminalShortcutCommand command, String argument) {
    Map<String, Object> defaults = command.defaultArgs();
    if (defaults == null || defaults.isEmpty()) {
      return "请使用工具 " + command.targetTool() + " 完成以下请求：" + argument;
    }
    Map<String, Object> merged = new TreeMap<>(defaults);
    String instruction = applyShortcutOverrides(merged, argument);
    StringBuilder request =
        new StringBuilder("请使用工具 ")
            .append(command.targetTool())
            .append(" 完成以下请求：参数：")
            .append(renderShortcutArgs(merged));
    if (!instruction.isBlank()) {
      request.append("；补充说明：").append(instruction);
    }
    return request.toString();
  }

  /** 用户参数中的 {@code key=value} 覆盖同名默认值；其余词按自由说明保留。 */
  private static String applyShortcutOverrides(Map<String, Object> merged, String argument) {
    StringBuilder instruction = new StringBuilder();
    for (String token : argument.split(ARG_SEPARATOR)) {
      if (token.isBlank()) {
        continue;
      }
      int separator = token.indexOf('=');
      if (separator > 0) {
        String key = token.substring(0, separator).trim();
        if (!key.isEmpty()) {
          merged.put(key, token.substring(separator + 1).trim());
          continue;
        }
      }
      if (instruction.length() > 0) {
        instruction.append(' ');
      }
      instruction.append(token);
    }
    return instruction.toString();
  }

  /** 键排序后再渲染，避免 Map.copyOf 的迭代顺序让同一配置产生不同提示。 */
  private static String renderShortcutArgs(Map<String, Object> args) {
    StringBuilder rendered = new StringBuilder();
    for (Map.Entry<String, Object> entry : args.entrySet()) {
      if (rendered.length() > 0) {
        rendered.append(", ");
      }
      rendered.append(entry.getKey()).append('=').append(renderArgValue(entry.getValue()));
    }
    return rendered.toString();
  }

  private static String renderArgValue(Object value) {
    if (value == null) {
      return "null";
    }
    String text = String.valueOf(value);
    boolean needsQuote =
        text.isEmpty() || text.chars().anyMatch(Character::isWhitespace) || text.indexOf(',') >= 0;
    if (!needsQuote) {
      return text;
    }
    return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只匹配固定 ASCII 视图名 detail/compact；Locale.ROOT 已固定规则，非安全比较。")
  private static TerminalViewMode applyViewCommand(RunEventRenderer renderer, String argument) {
    if (argument == null || argument.isBlank()) {
      return renderer.toggleView();
    }
    String normalized = argument.trim().toLowerCase(Locale.ROOT);
    if (VIEW_DETAIL.equals(normalized)) {
      return renderer.switchView(TerminalViewMode.DETAIL);
    }
    if (VIEW_COMPACT.equals(normalized)) {
      return renderer.switchView(TerminalViewMode.COMPACT);
    }
    return renderer.toggleView();
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只定位固定 ASCII 控制前缀 :view；Locale.ROOT 已固定规则，非自然语言处理。")
  private static String viewArgument(String control) {
    int index = control.toLowerCase(Locale.ROOT).indexOf(":view");
    return index < 0 ? "" : control.substring(index + ":view".length()).trim();
  }

  /**
   * 按命令行意图打开会话。失败时已经向 {@code out} 写过原因，并保证没有新建行。
   *
   * @param profileName Agent 运行配置名
   * @param userId 用户标识
   * @param startNew 是否新开
   * @param sessionId 已有标识；null 表示不指定
   * @param out 失败原因的输出
   * @return 打开到的会话；拒绝或标识不存在时为 null
   */
  public Session openConversation(
      String profileName, String userId, boolean startNew, String sessionId, PrintStream out) {
    if (sessionId != null) {
      if (startNew) {
        out.println("不能同时新开并指定会话。");
        return null;
      }
      Session existing = sessionManager.get(sessionId).orElse(null);
      if (existing == null) {
        out.println("会话不存在: " + sessionId);
        return null;
      }
      if (dependencies.profileRegistry() != null
          && dependencies.profileRegistry().get(existing.profileName()) == null) {
        out.println("会话对应的 Agent 未注册，请检查 AGENT.md 和 Provider 配置。");
        return null;
      }
      return existing;
    }
    OpenIntent intent = startNew ? OpenIntent.NEW : OpenIntent.USAGE;
    return sessionManager.open(TraceContext.CHANNEL_CLI, userId, profileName, intent);
  }

  /** stdin 的 reader：有 console 用 console reader，否则跟 JVM 默认编码（不硬编码 UTF-8）。 */
  public static BufferedReader stdinReader() {
    java.io.Console console = System.console();
    if (console != null) {
      return new BufferedReader(console.reader());
    }
    return new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
  }

  private static String readLine(BufferedReader in) {
    try {
      return in.readLine();
    } catch (IOException e) {
      throw new UncheckedIOException("读取终端输入失败", e);
    }
  }

  /** 把每个运行事件同步交给渲染器；事件在发布线程上按序到达。 */
  private static final class RendererSubscriber implements RunEventSubscriber {

    private final RunEventRenderer renderer;

    private RendererSubscriber(RunEventRenderer renderer) {
      this.renderer = renderer;
    }

    @Override
    public boolean offer(RunEvent event) {
      renderer.onEvent(event);
      return true;
    }

    @Override
    public void closeOnOverflow() {
      // 同步渲染不排队，不存在溢出。
    }

    @Override
    public void close() {
      // 无需清理。
    }
  }
}
