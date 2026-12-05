package com.sableos.core.skill;

import com.sableos.core.security.Principal;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Skill 分发核心编排契约（028）。
 *
 * <p><b>零脚本执行</b>：导入 / 注册 / 读取过程只做静态解析与文件复制，绝不调用 {@code ProcessBuilder}、 脚本引擎或给文件加可执行位。
 */
public interface SkillDistributionService {

  /**
   * 018 管理员鉴权（未认证 401 / 非管理员 403）。
   *
   * <p>Web 入口必须在解析请求体之前先调本方法，否则未授权调用方会因参数错误先拿到 400， 违反「入口先鉴权」的契约。
   */
  Principal requireAdmin(Principal actor);

  /** 管理员提交 zip 压缩包：先 401/403 鉴权，再隔离暂存、校验、影响分析、原子切换生效目录并落库。 */
  SkillImportResult importZip(
      Principal actor,
      String expectedName,
      String version,
      String sourceRef,
      InputStream zipStream);

  /** 管理员提交相对路径文件映射（JSON 导入或单测夹具共用同一校验与原子切换链）。 */
  SkillImportResult importFiles(
      Principal actor,
      String expectedName,
      String version,
      String sourceRef,
      Map<String, byte[]> files);

  /** 列出全部已登记生效的 Skill 及其当前绑定 Agent 列表。 */
  List<SkillPackageDetail> listSkills(Principal actor);

  /** 查询单个 Skill 的生效版本、历史版本与绑定影响。 */
  Optional<SkillPackageDetail> getSkill(Principal actor, String name);

  /** 实时扫描相对软链接，返回绑定与断链影响（只读，不修改磁盘）。 */
  SkillBindingImpact inspectBindings(Principal actor, String name);

  /** 移除零引用的 Skill；若存在任一 Agent 相对软链接引用则抛 {@link SkillInUseException}（409）。 */
  void deleteSkill(Principal actor, String name);
}
