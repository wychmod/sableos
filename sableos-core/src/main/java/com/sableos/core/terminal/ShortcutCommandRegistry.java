package com.sableos.core.terminal;

import com.sableos.core.profile.Profile;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolGrant;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 内置命令 + {@code cli_commands.yaml} 自定义命令的注册表（026）。
 *
 * <p><b>三道防线</b>：未授权命令不进入补全；显式键入时仍在此实时裁决；放行后进入引擎，工具执行仍由 021 授权与沙箱兜底。 因此快捷命令永远不能扩大工具权限。
 */
public final class ShortcutCommandRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(ShortcutCommandRegistry.class);

  public static final String COMMANDS_FILE = "cli_commands.yaml";
  private static final String KEY_VERSION = "version";
  private static final String KEY_REQUIRED_TOOLS = "requiredTools";
  private static final String SLASH = "/";
  private static final String WARN_SANITIZE = "[\r\n]";

  private static final List<TerminalShortcutCommand> BUILTINS =
      List.of(
          TerminalShortcutCommand.builtin("help", "列出当前会话可用的内置与已授权快捷命令"),
          TerminalShortcutCommand.builtin("quit", "退出当前 CLI 对话循环"),
          TerminalShortcutCommand.builtin("sessions", "搜索并选择已有会话"),
          TerminalShortcutCommand.builtin("new", "在当前 Profile 下显式新开一条会话"),
          TerminalShortcutCommand.builtin("view", "切换事件展示视图（compact / detail / toggle）"),
          TerminalShortcutCommand.builtin("files", "列出当前工作区允许范围内的匹配文件"));

  private static final Set<String> RESERVED_NAMES =
      Set.of("help", "quit", "sessions", "new", "view", "files");

  private final Map<String, TerminalShortcutCommand> custom;
  private final ToolAuthorizationService authorizationService;

  public ShortcutCommandRegistry(
      List<TerminalShortcutCommand> customCommands, ToolAuthorizationService authorizationService) {
    this.authorizationService = authorizationService;
    this.custom = new LinkedHashMap<>();
    if (customCommands != null) {
      for (TerminalShortcutCommand command : customCommands) {
        if (command != null) {
          custom.putIfAbsent(command.name(), command);
        }
      }
    }
  }

  /** 当前会话可见命令：全部内置 + 已启用且所需工具全部授权的自定义命令。 */
  public List<TerminalShortcutCommand> listAvailable(Profile profile, ToolGrant grant) {
    List<TerminalShortcutCommand> result = new ArrayList<>(BUILTINS);
    for (TerminalShortcutCommand command : custom.values()) {
      if (isAuthorized(command, profile, grant)) {
        result.add(command);
      }
    }
    return List.copyOf(result);
  }

  /** 按前缀补全；未授权或禁用的自定义命令绝不出现。 */
  public List<TerminalShortcutCommand> complete(String prefix, Profile profile, ToolGrant grant) {
    String wanted = stripSlash(prefix == null ? "" : prefix.trim());
    List<TerminalShortcutCommand> result = new ArrayList<>();
    for (TerminalShortcutCommand command : listAvailable(profile, grant)) {
      if (command.name().startsWith(wanted)) {
        result.add(command);
      }
    }
    return List.copyOf(result);
  }

  /** 执行前实时裁决（跳过补全直接键入也必经此处）。 */
  public ShortcutResolution resolveForExecution(String name, Profile profile, ToolGrant grant) {
    String key = stripSlash(name == null ? "" : name.trim());
    for (TerminalShortcutCommand builtin : BUILTINS) {
      if (builtin.name().equals(key)) {
        return ShortcutResolution.allow(builtin);
      }
    }
    TerminalShortcutCommand command = custom.get(key);
    if (command == null) {
      return ShortcutResolution.deny(null, null, null, "未登记的命令：" + key);
    }
    if (!command.enabled()) {
      return ShortcutResolution.deny(command, null, null, "命令已禁用：" + key);
    }
    for (String tool : command.requiredTools()) {
      ToolAuthorizationDecision decision =
          authorizationService == null
              ? ToolAuthorizationDecision.deny(
                  com.sableos.core.tool.ToolDenialReason.UNKNOWN_TOOL,
                  "[DENIED:UNKNOWN_TOOL] 授权服务未配置")
              : authorizationService.authorizeExecution(profile, grant, tool);
      if (!decision.allowed()) {
        return ShortcutResolution.deny(command, tool, decision, decision.message());
      }
    }
    return ShortcutResolution.allow(command);
  }

  /** 原始登记只读视图（诊断用，不绕过 {@link #resolveForExecution}）。 */
  public Optional<TerminalShortcutCommand> findRegistered(String name) {
    return Optional.ofNullable(custom.get(stripSlash(name == null ? "" : name.trim())));
  }

  /** 内置命令名是否保留（自定义配置不可覆盖）。 */
  public static boolean isReservedName(String name) {
    return name != null && RESERVED_NAMES.contains(name);
  }

  /**
   * 从 {@code cli_commands.yaml} 加载自定义命令。
   *
   * <p>文件不存在、顶层非法或单条配置有问题时都降级为“忽略该部分 / 该条”，绝不阻断 {@code sableos chat} 启动。
   */
  public static ShortcutCommandRegistry load(
      Path commandsFile, ToolAuthorizationService authorizationService) {
    if (commandsFile == null || !Files.isRegularFile(commandsFile)) {
      return new ShortcutCommandRegistry(List.of(), authorizationService);
    }
    try (Reader reader = Files.newBufferedReader(commandsFile, StandardCharsets.UTF_8)) {
      Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
      Map<String, Object> root = asMap(loaded);
      if (root == null || !isVersionOne(root.get(KEY_VERSION))) {
        LOG.warn("快捷命令配置版本非法，已忽略：{}", sanitize(commandsFile.toString()));
        return new ShortcutCommandRegistry(List.of(), authorizationService);
      }
      Object commandsNode = root.get("commands");
      if (!(commandsNode instanceof List<?> commands)) {
        LOG.warn("快捷命令配置缺少 commands 列表，已忽略：{}", sanitize(commandsFile.toString()));
        return new ShortcutCommandRegistry(List.of(), authorizationService);
      }
      List<TerminalShortcutCommand> parsed = new ArrayList<>();
      Set<String> seen = new LinkedHashSet<>();
      for (Object item : commands) {
        TerminalShortcutCommand command = parse(item, seen);
        if (command != null) {
          parsed.add(command);
        }
      }
      return new ShortcutCommandRegistry(parsed, authorizationService);
    } catch (IOException | RuntimeException failure) {
      LOG.warn(
          "快捷命令配置加载失败，已降级为仅内置命令：{}（{}）",
          sanitize(commandsFile.toString()),
          sanitize(failure.getMessage()));
      return new ShortcutCommandRegistry(List.of(), authorizationService);
    }
  }

  private static TerminalShortcutCommand parse(Object item, Set<String> seen) {
    Map<String, Object> node = asMap(item);
    if (node == null) {
      return null;
    }
    String name = asString(node.get("name"));
    if (name == null || !TerminalShortcutCommand.NAME_PATTERN.matcher(name).matches()) {
      LOG.warn("跳过非法快捷命令名：{}", sanitize(name));
      return null;
    }
    if (isReservedName(name)) {
      LOG.warn("跳过与内置命令同名的快捷命令：{}", sanitize(name));
      return null;
    }
    if (!seen.add(name)) {
      LOG.warn("跳过重复声明的快捷命令：{}", sanitize(name));
      return null;
    }
    try {
      String kindText = asString(node.get("kind"));
      ShortcutKind kind =
          kindText == null
              ? ShortcutKind.CUSTOM_PROMPT
              : ShortcutKind.valueOf(kindText.toUpperCase(Locale.ROOT));
      Set<String> requiredTools = new LinkedHashSet<>();
      if (node.get(KEY_REQUIRED_TOOLS) instanceof List<?> tools) {
        for (Object tool : tools) {
          String value = asString(tool);
          if (value != null) {
            requiredTools.add(value);
          }
        }
      }
      Map<String, Object> defaultArgs = new LinkedHashMap<>();
      Map<String, Object> rawArgs = asMap(node.get("defaultArgs"));
      if (rawArgs != null) {
        defaultArgs.putAll(rawArgs);
      }
      boolean enabled = !(node.get("enabled") instanceof Boolean flag) || flag;
      return new TerminalShortcutCommand(
          name,
          asString(node.get("description")),
          kind,
          asString(node.get("promptTemplate")),
          asString(node.get("targetTool")),
          requiredTools,
          defaultArgs,
          enabled);
    } catch (IllegalArgumentException invalid) {
      LOG.warn("跳过非法快捷命令 {}：{}", sanitize(name), sanitize(invalid.getMessage()));
      return null;
    }
  }

  private boolean isAuthorized(TerminalShortcutCommand command, Profile profile, ToolGrant grant) {
    if (!command.enabled()) {
      return false;
    }
    for (String tool : command.requiredTools()) {
      if (authorizationService == null) {
        return false;
      }
      if (!authorizationService.authorizeExecution(profile, grant, tool).allowed()) {
        return false;
      }
    }
    return true;
  }

  private static String stripSlash(String value) {
    return value.startsWith(SLASH) ? value.substring(1) : value;
  }

  private static boolean isVersionOne(Object version) {
    return version instanceof Number number && number.intValue() == 1;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
  }

  private static String asString(Object value) {
    return value == null ? null : value.toString();
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll(WARN_SANITIZE, "_");
  }
}
