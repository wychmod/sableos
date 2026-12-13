package com.sableos.core.context;

import com.sableos.core.agent.AgentDefinitionFile;
import com.sableos.core.profile.Profile;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 上下文来源加载（技术方案 §8.3）：把 Agent 定义正文、启动信息（Bootstrap）与绑定的 Skill 说明拼成 system prompt。
 *
 * <p><b>每次调用现读文件、不缓存</b>（FR-013）：改文件后下一次组装立即读到新内容。缺失处理分两档——Agent 正文与 Bootstrap 文件缺失记 WARN
 * 后跳过（不静默），显式绑定的 Skill 软连接断裂或缺 {@code SKILL.md} 则报错点名（FR-014）。
 *
 * <p>本类只剥离 {@code AGENT.md} 的 {@code ---} frontmatter 围栏（不解析 YAML、不调 {@code AgentLoader}
 * 私有方法，research D-11）；{@code SKILL.md} 需读其 frontmatter 的 {@code name}/{@code description}，故对该文件做
 * YAML 解析。
 *
 * <p><b>去重只按相对路径文本</b>（049 / N-7，046 的已知取舍）：{@link #mergedBootstrap} 的去重键是 {@link
 * #normalizedRelativePath} 的结果——{@code Path.normalize()} + 分隔符统一为 {@code '/'}。 因此 {@code AGENTS.md}
 * 与 {@code /abs/ws/AGENTS.md}（写成绝对路径的同一文件）<b>不会</b>被判成同一份， 会各加载一次、prompt 里出现两份正文。同理，大小写、8.3
 * 短名、软链接别名也都按不同键处理。
 *
 * <p>为什么不做真实路径判等：规则文件不跟随软链，一次组装现读全部 bootstrap 文件，{@code toRealPath} 会在热路径上 产生额外的文件 IO（046
 * Assumptions 的同一理由）。代价是「同一文件两种写法重复加载」——它只影响 token 用量， 不改变加载内容的正确性，属于有意为之的取舍。
 */
public final class ContextLoader {

  private static final Logger LOG = LoggerFactory.getLogger(ContextLoader.class);

  private static final String SKILL_FILE_NAME = "SKILL.md";
  private static final String SKILLS_DIR_NAME = "skills";
  private static final String FRONTMATTER_FENCE = "---";
  private static final String LINE_BREAK = "\n";
  private static final String CRLF = "\r\n";
  private static final String SECTION_SEPARATOR = "\n\n";
  private static final String SKILLS_HEADING = "## Skills";

  /** 031：Skill 绑定问题码（固定值，诊断报告与固定中文文案一一对应）。 */
  public static final String ISSUE_BROKEN_LINK = "BROKEN_LINK";

  public static final String ISSUE_MISSING_SKILL_FILE = "MISSING_SKILL_FILE";
  public static final String ISSUE_BINDING_OUTSIDE_ROOT = "BINDING_OUTSIDE_ROOT";
  public static final String ISSUE_INVALID_SKILL_METADATA = "INVALID_SKILL_METADATA";
  public static final String ISSUE_BINDING_UNREADABLE = "BINDING_UNREADABLE";

  /** 046：单文件字节上限的默认值（1 MiB）。 */
  public static final int DEFAULT_MAX_RULE_FILE_BYTES = 1024 * 1024;

  private final Path agentsDir;
  private final Path bootstrapDir;
  private final Path skillsRoot;

  /** 046：工作区级 bootstrap 默认清单（先于 Agent 自己的 bootstrap 加载）。 */
  private final List<String> workspaceBootstrapDefaults;

  /** 046：单个规则文件（{@code AGENT.md} 正文来源与每个 bootstrap 文件）的字节上限。 */
  private final int maxRuleFileBytes;

  /**
   * 046 之前的装配形态：无工作区默认清单，单文件上限取 {@link #DEFAULT_MAX_RULE_FILE_BYTES}。
   *
   * @param agentsDir Agent 目录根（其下 {@code <name>/AGENT.md}）
   * @param bootstrapDir Bootstrap 文件的定位根（{@code Profile.bootstrap()} 的相对路径基准，也是工作区根）
   * @param skillsRoot 公共 Skill 根（软连接目标必须落其内，防越界）
   */
  public ContextLoader(Path agentsDir, Path bootstrapDir, Path skillsRoot) {
    this(agentsDir, bootstrapDir, skillsRoot, List.of(), DEFAULT_MAX_RULE_FILE_BYTES);
  }

  /**
   * 046 完整装配：工作区级 bootstrap 默认清单 + 单文件字节上限。
   *
   * <p>默认清单的定位根与 {@code Profile.bootstrap()} 完全一致（都是 {@code bootstrapDir}，即工作区根），
   * 因此它可以使用工作区内的子目录相对路径（如 {@code docs/AGENTS.md}），语义与 {@code sableos.root} 一一对应—— 不另起一套根目录。
   *
   * <p>合并顺序固定为「工作区默认清单 → Agent 自己的 bootstrap」，同一文件（按规范化路径判等）只加载一次。 默认清单为空时，加载顺序与输出与 046 之前完全一致。
   *
   * @param agentsDir Agent 目录根
   * @param bootstrapDir Bootstrap 文件的定位根（工作区根）
   * @param skillsRoot 公共 Skill 根
   * @param workspaceBootstrapDefaults 工作区级默认清单（按配置顺序；null 视为空）
   * @param maxRuleFileBytes 单个规则文件字节上限，必须为正
   * @throws IllegalArgumentException 上限非正
   */
  public ContextLoader(
      Path agentsDir,
      Path bootstrapDir,
      Path skillsRoot,
      List<String> workspaceBootstrapDefaults,
      int maxRuleFileBytes) {
    if (maxRuleFileBytes <= 0) {
      throw new IllegalArgumentException(
          "sableos.context.rules.max-file-bytes 必须为正数，实际为 " + maxRuleFileBytes);
    }
    if (maxRuleFileBytes == Integer.MAX_VALUE) {
      // 读取时按「上限 + 1」探测越界，上限取 Integer.MAX_VALUE 会让探测溢出、越界文件被当成恰好达标。
      throw new IllegalArgumentException(
          "sableos.context.rules.max-file-bytes 必须小于 " + Integer.MAX_VALUE);
    }
    this.agentsDir = agentsDir;
    this.bootstrapDir = bootstrapDir;
    this.skillsRoot = skillsRoot;
    this.workspaceBootstrapDefaults =
        (workspaceBootstrapDefaults == null) ? List.of() : List.copyOf(workspaceBootstrapDefaults);
    this.maxRuleFileBytes = maxRuleFileBytes;
  }

  /** 本次生效的单文件字节上限（供装配与诊断复用同一口径）。 */
  public int maxRuleFileBytes() {
    return maxRuleFileBytes;
  }

  /**
   * 组装本次 Profile 的 system prompt（角色设定 + Agent 正文 + Bootstrap + Skill 说明）；每次调用重新读文件。
   *
   * <p>046：Bootstrap 段按「工作区默认清单 → Agent 自己的 bootstrap」合并并按规范化相对路径去重。
   *
   * @param profile 本次处理的 Agent 运行配置
   * @return system prompt 文本（各段以空行分隔；无内容段整段省略）
   * @throws ContextRuleFileTooLargeException {@code AGENT.md} 正文或任一 bootstrap 文件超过单文件上限
   */
  public String systemPrompt(Profile profile) {
    StringBuilder prompt = new StringBuilder();
    appendSection(prompt, identityPrompt(profile));
    appendSection(prompt, agentBody(profile.name()));
    for (String bootstrapFile : mergedBootstrap(profile.bootstrap())) {
      appendSection(prompt, bootstrapContent(bootstrapFile));
    }
    appendSkills(prompt, profile.name());
    return prompt.toString().strip();
  }

  /** 046：合并工作区默认清单与 Agent 自己的 bootstrap，先默认后 Agent，按规范化相对路径去重。 */
  private List<String> mergedBootstrap(List<String> agentBootstrap) {
    List<String> merged =
        new ArrayList<>(workspaceBootstrapDefaults.size() + agentBootstrap.size());
    Set<String> seen = new LinkedHashSet<>();
    for (String entry : workspaceBootstrapDefaults) {
      appendBootstrapEntry(merged, seen, entry);
    }
    for (String entry : agentBootstrap) {
      appendBootstrapEntry(merged, seen, entry);
    }
    return merged;
  }

  private static void appendBootstrapEntry(List<String> merged, Set<String> seen, String entry) {
    if (entry == null || entry.isBlank()) {
      return;
    }
    String key = normalizedRelativePath(entry);
    if (seen.add(key)) {
      merged.add(entry);
    }
  }

  /**
   * 去重键：{@code Path.normalize()} 之后再统一分隔符为 {@code '/'}，让 {@code ./AGENTS.md} 与 {@code AGENTS.md}
   * 视为同一文件。
   *
   * <p>只做字符串层面的规范化，不碰真实路径（`toRealPath`）——规则文件不跟随软链语义，去重不该在热路径上产生文件 IO。
   * 平台不肯解析的怪异条目（非法字符）退回原文判等，绝不因此让一次组装失败。
   */
  private static String normalizedRelativePath(String relative) {
    try {
      return Path.of(relative).normalize().toString().replace('\\', '/');
    } catch (java.nio.file.InvalidPathException invalid) {
      return relative.replace('\\', '/');
    }
  }

  private static String identityPrompt(Profile profile) {
    Profile.Identity identity = profile.identity();
    return (identity == null) ? null : identity.prompt();
  }

  private String agentBody(String agentName) {
    Path agentDir = agentsDir.resolve(agentName);
    Path agentFile;
    try {
      agentFile = AgentDefinitionFile.locate(agentDir).orElse(null);
    } catch (IOException e) {
      agentFile = null;
    }
    if (agentFile == null) {
      LOG.warn(
          "Agent 定义正文缺失，已跳过：name={} file={}",
          safe(agentName),
          safe(agentDir.resolve(AgentDefinitionFile.FILE_NAME).toString()));
      return null;
    }
    return stripFrontmatter(readRuleFile(agentFile));
  }

  private String bootstrapContent(String bootstrapFile) {
    Path file = bootstrapDir.resolve(bootstrapFile);
    if (!Files.isRegularFile(file)) {
      LOG.warn("Bootstrap 文件缺失，已跳过：file={}", safe(file.toString()));
      return null;
    }
    return readRuleFile(file);
  }

  /**
   * 046：按字节上限读取规则文件；超限即抛出 {@link ContextRuleFileTooLargeException}，绝不返回截断内容。
   *
   * <p>按「上限 + 1 字节」读取（{@code InputStream.readNBytes}），先超限判定再解码 UTF-8：中文等多字节字符按
   * <b>字节数</b>计上限，恰好等于上限的文件可完整加载，没有任何编码层面的截断点。
   */
  private String readRuleFile(Path file) {
    byte[] data;
    try (InputStream in = Files.newInputStream(file)) {
      data = in.readNBytes(maxRuleFileBytes + 1);
    } catch (IOException e) {
      throw new UncheckedIOException("文件读取失败：" + safe(file.toString()), e);
    }
    if (data.length > maxRuleFileBytes) {
      throw new ContextRuleFileTooLargeException(displayPath(file), maxRuleFileBytes);
    }
    return new String(data, StandardCharsets.UTF_8);
  }

  /**
   * 046：错误消息里的文件定位标识——优先给「相对工作区根」的路径，其次是相对 Agent 根父目录的路径。
   *
   * <p>生产装配下 {@code bootstrapDir} 即工作区根，两种情形都得到形如 {@code AGENTS.md} / {@code
   * agents/<name>/AGENT.md} 的相对路径；完全不相关的目录（单测的临时根）退回绝对路径，仍能唯一定位文件。
   */
  private String displayPath(Path file) {
    Path relative = relativizeOrNull(bootstrapDir, file);
    if (relative != null) {
      return relative.toString().replace('\\', '/');
    }
    Path agentsParent = agentsDir.getParent();
    relative = (agentsParent == null) ? null : relativizeOrNull(agentsParent, file);
    return (relative == null) ? file.toString() : relative.toString().replace('\\', '/');
  }

  private static Path relativizeOrNull(Path root, Path file) {
    if (root == null || file == null) {
      return null;
    }
    Path normalizedRoot = root.toAbsolutePath().normalize();
    Path normalizedFile = file.toAbsolutePath().normalize();
    return normalizedFile.startsWith(normalizedRoot)
        ? normalizedRoot.relativize(normalizedFile)
        : null;
  }

  private void appendSkills(StringBuilder prompt, String agentName) {
    Path skillsDir = agentsDir.resolve(agentName).resolve(SKILLS_DIR_NAME);
    if (!Files.isDirectory(skillsDir)) {
      return;
    }
    List<Path> entries = listSorted(skillsDir);
    if (entries.isEmpty()) {
      return;
    }
    StringBuilder block = new StringBuilder(SKILLS_HEADING);
    for (Path entry : entries) {
      block.append(LINE_BREAK).append(renderSkill(entry));
    }
    prompt.append(SECTION_SEPARATOR).append(block);
  }

  private String renderSkill(Path entry) {
    ResolvedSkillBinding binding = resolveSkillBinding(entry);
    if (binding.issueCode() != null) {
      throw binding.failure();
    }
    String displayName =
        (binding.declaredName() == null) ? binding.bindingName() : binding.declaredName();
    return "- "
        + displayName
        + ": "
        + (binding.description() == null ? "" : binding.description())
        + " (path: "
        + binding.resolvedPath()
        + ")";
  }

  /**
   * 031：逐绑定只读解析，供诊断复用运行提示词同一套规则。
   *
   * <p>每个绑定依次校验受控相对软链接、真实根边界与 {@code SKILL.md} 可解析性；失败不抛出， 而是返回固定问题码。整个目录不可检查时返回一条 {@code
   * bindingName == null} 的目录级问题。
   *
   * <p>入口先校验 Agent 名与目录归属：Agent 目录必须是真实 Agent 根的直接子目录且不能是软链接，否则整个目录按不可读处理， 避免通过跨 Agent 软链读到他人的
   * Skill 绑定名。
   *
   * @param agentName 当前 Agent 名
   * @return 不可变的问题列表；不存在 skills 目录时为空
   */
  public List<SkillBindingInspection> inspectSkillBindings(String agentName) {
    if (!com.sableos.core.agent.AgentStore.isValidName(agentName)) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    Path agentDir = agentsDir.resolve(agentName);
    if (!Files.exists(agentDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }
    if (Files.isSymbolicLink(agentDir)) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    Path realRoot;
    Path realAgentDir;
    try {
      realRoot = agentsDir.toRealPath();
      realAgentDir = agentDir.toRealPath();
    } catch (IOException e) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    Path parent = realAgentDir.getParent();
    Path directoryName = realAgentDir.getFileName();
    if (parent == null
        || directoryName == null
        || !parent.equals(realRoot)
        || !agentName.equals(directoryName.toString())) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    Path skillsDir = realAgentDir.resolve(SKILLS_DIR_NAME);
    if (!Files.exists(skillsDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }
    if (Files.isSymbolicLink(skillsDir)
        || !Files.isDirectory(skillsDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    List<Path> entries;
    try {
      entries = listSorted(skillsDir);
    } catch (RuntimeException e) {
      return List.of(new SkillBindingInspection(null, null, ISSUE_BINDING_UNREADABLE));
    }
    List<SkillBindingInspection> result = new ArrayList<>(entries.size());
    for (Path entry : entries) {
      ResolvedSkillBinding resolved = resolveSkillBinding(entry);
      result.add(
          new SkillBindingInspection(
              resolved.bindingName(), resolved.declaredName(), resolved.issueCode()));
    }
    return List.copyOf(result);
  }

  /**
   * 051：按当前 Agent 的有效绑定，返回绑定目录名（字典序）。
   *
   * <p>解析规则与 {@link #inspectSkillBindings(String)} 完全同源（软链 + 真实根边界 + {@code SKILL.md}），只是
   * 只保留有效绑定、丢弃问题码与声明名。它服务两件事：{@code --skill} 的绑定校验（未绑定即拒绝）与错误消息里的 「已绑定的 Skill 有：…」清单——两处必须与运行期
   * {@link #readBoundSkillBody} 看到同一批名字，否则会出现 「校验通过但读不到」或「明明绑定了却报未绑定」。
   *
   * <p>只读、不抛：目录读不出来时按 {@link #inspectSkillBindings(String)} 的既有语义返回可读到的部分（目录级 问题不产生名字）。调用方据此
   * fail-closed（拒绝点名），绝不把「读不到」当「没绑定」再放行。
   *
   * @param agentName 当前 Agent 名
   * @return 有效绑定的目录名（字典序）；无绑定或目录不可读时为空
   */
  public List<String> boundSkillNames(String agentName) {
    List<String> names = new ArrayList<>();
    for (SkillBindingInspection inspection : inspectSkillBindings(agentName)) {
      if (inspection.issueCode() == null && inspection.bindingName() != null) {
        names.add(inspection.bindingName());
      }
    }
    return List.copyOf(names);
  }

  /**
   * 解析单个绑定：真实路径、根边界与 {@code SKILL.md} 元信息。
   *
   * <p>运行提示词与诊断共用本方法；运行路径在失败时抛回原异常，保持既有报错行为不变。
   */
  private ResolvedSkillBinding resolveSkillBinding(Path entry) {
    String bindingName = skillName(entry);
    Path resolved;
    try {
      resolved = entry.toRealPath();
    } catch (IOException e) {
      return new ResolvedSkillBinding(
          bindingName,
          null,
          null,
          null,
          ISSUE_BROKEN_LINK,
          new IllegalArgumentException("Skill 软连接断裂或不可读：" + safe(bindingName), e));
    }
    Path root;
    try {
      root = skillsRoot.toRealPath();
    } catch (IOException e) {
      return new ResolvedSkillBinding(
          bindingName,
          null,
          null,
          null,
          ISSUE_BINDING_UNREADABLE,
          new IllegalStateException("Skill 根目录不可读：" + safe(skillsRoot.toString()), e));
    }
    if (!resolved.startsWith(root)) {
      return new ResolvedSkillBinding(
          bindingName,
          null,
          null,
          null,
          ISSUE_BINDING_OUTSIDE_ROOT,
          new IllegalArgumentException("Skill 绑定越界（目标不在 Skill 根目录内）：" + safe(bindingName)));
    }
    Path skillFile = resolved.resolve(SKILL_FILE_NAME);
    if (!Files.isRegularFile(skillFile)) {
      return new ResolvedSkillBinding(
          bindingName,
          null,
          null,
          null,
          ISSUE_MISSING_SKILL_FILE,
          new IllegalArgumentException("Skill 绑定缺失 " + SKILL_FILE_NAME + "：" + safe(bindingName)));
    }
    String markdown;
    try {
      markdown = readFile(skillFile);
    } catch (RuntimeException e) {
      return new ResolvedSkillBinding(bindingName, null, null, null, ISSUE_BINDING_UNREADABLE, e);
    }
    Map<String, Object> frontmatter;
    try {
      frontmatter = parseFrontmatter(markdown);
    } catch (RuntimeException e) {
      return new ResolvedSkillBinding(
          bindingName, null, null, null, ISSUE_INVALID_SKILL_METADATA, e);
    }
    return new ResolvedSkillBinding(
        bindingName,
        asText(frontmatter.get("name")),
        asText(frontmatter.get("description")),
        resolved.toString(),
        null,
        null);
  }

  private static String skillName(Path entry) {
    Path fileName = entry.getFileName();
    return (fileName == null) ? String.valueOf(entry) : fileName.toString();
  }

  /**
   * 028：按需读取「当前 Agent 已绑定」的 Skill 正文（渐进式披露的第二段）。
   *
   * <p><b>强制规则</b>：Skill 名须为合法目录段；`<agentsDir>/<agentName>/skills/<skillName>` 必须是符号链接； 其真实路径须落在
   * {@code skillsRoot} 内且目标目录含 {@code SKILL.md}。任何一项不满足即抛 {@link
   * com.sableos.core.skill.SkillNotBoundException}。全程只读 UTF-8 文本，<b>绝不执行</b>目录内任何脚本。
   *
   * @param agentName 当前 Agent 名（来自 {@code ProfileContext}）
   * @param skillName 已绑定的 Skill 名
   * @return 剥离 frontmatter 后的正文与元信息
   * @throws com.sableos.core.skill.SkillNotBoundException 未绑定 / 断链 / 越界 / 缺 SKILL.md
   */
  public com.sableos.core.skill.BoundSkillContent readBoundSkillBody(
      String agentName, String skillName) {
    if (!com.sableos.core.agent.AgentStore.isValidName(agentName)
        || skillName == null
        || !com.sableos.core.agent.AgentStore.isValidName(skillName)) {
      throw new com.sableos.core.skill.SkillNotBoundException(agentName, skillName);
    }
    Path link = agentsDir.resolve(agentName).resolve(SKILLS_DIR_NAME).resolve(skillName);
    if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        || !Files.isSymbolicLink(link)) {
      throw new com.sableos.core.skill.SkillNotBoundException(agentName, skillName);
    }
    Path resolved;
    Path root;
    try {
      resolved = link.toRealPath();
      root = skillsRoot.toRealPath();
    } catch (IOException e) {
      throw new com.sableos.core.skill.SkillNotBoundException(agentName, skillName);
    }
    Path skillFile = resolved.resolve(SKILL_FILE_NAME);
    if (!resolved.startsWith(root) || !Files.isRegularFile(skillFile)) {
      throw new com.sableos.core.skill.SkillNotBoundException(agentName, skillName);
    }
    String markdown = readFile(skillFile);
    Map<String, Object> frontmatter = parseFrontmatter(markdown);
    String declaredName = asText(frontmatter.get("name"));
    return new com.sableos.core.skill.BoundSkillContent(
        agentName,
        declaredName == null ? skillName : declaredName,
        asText(frontmatter.get("description")),
        stripFrontmatter(markdown),
        resolved.toString());
  }

  private static List<Path> listSorted(Path dir) {
    try (Stream<Path> stream = Files.list(dir)) {
      return stream.sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException("目录扫描失败：" + safe(dir.toString()), e);
    }
  }

  private static void appendSection(StringBuilder prompt, String section) {
    if (section == null || section.isBlank()) {
      return;
    }
    if (prompt.length() > 0) {
      prompt.append(SECTION_SEPARATOR);
    }
    prompt.append(section.strip());
  }

  /** 剥离 {@code ---} frontmatter 围栏，返回正文；无围栏或围栏未闭合时按原文返回（不解析 YAML）。 */
  static String stripFrontmatter(String markdown) {
    String normalized = markdown.replace(CRLF, LINE_BREAK);
    if (!normalized.startsWith(FRONTMATTER_FENCE + LINE_BREAK)) {
      return normalized.strip();
    }
    int cursor = FRONTMATTER_FENCE.length() + 1;
    while (cursor < normalized.length()) {
      int lineEnd = normalized.indexOf('\n', cursor);
      int end = (lineEnd < 0) ? normalized.length() : lineEnd;
      if (FRONTMATTER_FENCE.equals(normalized.substring(cursor, end).trim())) {
        return normalized.substring(end).strip();
      }
      cursor = end + 1;
    }
    return normalized.strip();
  }

  private static Map<String, Object> parseFrontmatter(String markdown) {
    String normalized = markdown.replace(CRLF, LINE_BREAK);
    if (!normalized.startsWith(FRONTMATTER_FENCE + LINE_BREAK)) {
      return Map.of();
    }
    int closingStart = -1;
    int cursor = FRONTMATTER_FENCE.length() + 1;
    while (cursor < normalized.length()) {
      int lineEnd = normalized.indexOf('\n', cursor);
      int end = (lineEnd < 0) ? normalized.length() : lineEnd;
      if (FRONTMATTER_FENCE.equals(normalized.substring(cursor, end).trim())) {
        closingStart = cursor;
        break;
      }
      cursor = end + 1;
    }
    if (closingStart < 0) {
      return Map.of();
    }
    String yamlText = normalized.substring(FRONTMATTER_FENCE.length() + 1, closingStart);
    Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yamlText);
    if (!(loaded instanceof Map<?, ?> map)) {
      return Map.of();
    }
    Map<String, Object> result = new LinkedHashMap<>();
    map.forEach((key, value) -> result.put(String.valueOf(key), value));
    return result;
  }

  private static String readFile(Path file) {
    try {
      return Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("文件读取失败：" + safe(file.toString()), e);
    }
  }

  private static String asText(Object value) {
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value).strip();
    return text.isEmpty() ? null : text;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  /**
   * 单条 Skill 绑定的只读检查结果（031）。
   *
   * @param bindingName 绑定目录名；目录级问题为 {@code null}
   * @param declaredName {@code SKILL.md} 里声明的名字；不可用时为 {@code null}
   * @param issueCode 固定问题码；有效绑定为 {@code null}
   */
  public record SkillBindingInspection(String bindingName, String declaredName, String issueCode) {}

  /** 运行提示词与诊断共用的内部解析结果；{@code failure} 只用于运行路径原样重抛。 */
  private record ResolvedSkillBinding(
      String bindingName,
      String declaredName,
      String description,
      String resolvedPath,
      String issueCode,
      RuntimeException failure) {}
}
