package com.sableos.core.skill;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * 受控相对软链接绑定扫描（028）。
 *
 * <p>绑定唯一事实源是 {@code <agentsDir>/<agent>/skills/<skillName>} 下的相对软链接，本类只读扫描，绝不修改磁盘：
 *
 * <ul>
 *   <li>有效绑定：软链存在、可解析、真实路径落在 {@code skillsRoot} 内且目标目录含 {@code SKILL.md}；
 *   <li>断链：软链存在但无法解析（目标已删），或目标落在 {@code skillsRoot} 外；
 *   <li>非法绑定：同名条目是普通文件 / 目录而非软链（不视为有效绑定）。
 * </ul>
 */
public class SkillBindingScanner {

  private static final String SKILLS_DIR = "skills";
  private static final String SKILL_FILE = "SKILL.md";

  private final Path agentsDir;
  private final Path skillsRoot;

  public SkillBindingScanner(Path agentsDir, Path skillsRoot) {
    this.agentsDir = agentsDir;
    this.skillsRoot = skillsRoot;
  }

  /**
   * 扫描全部 Agent 的 skills 目录，统计指定 Skill 名的绑定情况。
   *
   * @param skillName 目标 Skill 名
   * @return 有效绑定与断链影响（均按 Agent 名字典序）
   */
  public SkillBindingImpact scan(String skillName, String currentVersion) {
    TreeSet<String> boundAgents = new TreeSet<>();
    TreeSet<String> brokenAgents = new TreeSet<>();
    if (!Files.isDirectory(agentsDir)) {
      return new SkillBindingImpact(skillName, currentVersion, List.of(), false, List.of());
    }
    Path realRoot = realRootOrNull();
    try (Stream<Path> agents = Files.list(agentsDir)) {
      for (Path agentDir : agents.filter(Files::isDirectory).sorted().toList()) {
        Path link = agentDir.resolve(SKILLS_DIR).resolve(skillName);
        if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
          continue;
        }
        String agentName = agentDirName(agentDir);
        if (!Files.isSymbolicLink(link)) {
          // 普通文件 / 目录不是合法绑定，不计入有效也不计入断链。
          continue;
        }
        if (isResolvableInside(link, realRoot)) {
          boundAgents.add(agentName);
        } else {
          brokenAgents.add(agentName);
        }
      }
    } catch (IOException e) {
      return new SkillBindingImpact(skillName, currentVersion, List.of(), false, List.of());
    }
    return new SkillBindingImpact(
        skillName,
        currentVersion,
        List.copyOf(boundAgents),
        !brokenAgents.isEmpty(),
        List.copyOf(brokenAgents));
  }

  /** 列出 agents 目录下全部 Agent 名（字典序）。 */
  public List<String> listAgentNames() {
    if (!Files.isDirectory(agentsDir)) {
      return List.of();
    }
    try (Stream<Path> agents = Files.list(agentsDir)) {
      List<String> names = new ArrayList<>();
      for (Path dir : agents.filter(Files::isDirectory).sorted().toList()) {
        names.add(agentDirName(dir));
      }
      return List.copyOf(names);
    } catch (IOException e) {
      return List.of();
    }
  }

  private boolean isResolvableInside(Path link, Path realRoot) {
    if (realRoot == null) {
      return false;
    }
    try {
      Path resolved = link.toRealPath();
      return resolved.startsWith(realRoot) && Files.isRegularFile(resolved.resolve(SKILL_FILE));
    } catch (IOException e) {
      return false;
    }
  }

  private Path realRootOrNull() {
    try {
      return skillsRoot.toRealPath();
    } catch (IOException e) {
      return null;
    }
  }

  private static String agentDirName(Path dir) {
    Path fileName = dir.getFileName();
    return (fileName == null) ? String.valueOf(dir) : fileName.toString();
  }
}
