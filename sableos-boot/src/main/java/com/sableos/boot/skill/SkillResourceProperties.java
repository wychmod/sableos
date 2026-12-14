package com.sableos.boot.skill;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Skill 包内参考资料读取的配置（{@code sableos.skills.resource.*}，050）。
 *
 * <p>与 046 的 {@code sableos.context.rules.max-file-bytes} 是两个独立的界：前者管「按需读取的 Skill 参考资料」（结果进工具结果），
 * 后者管「系统消息来源文件」（读了就进提示词）。合成一个键会让 Skill 里放一份正常大小的参考文档被规则文件上限误伤。
 *
 * <p><b>启动期 fail-fast</b>：非正值与 {@link Integer#MAX_VALUE} 一律在绑定期失败，不静默回落——上限配错时症状会延迟到某次读取才暴露，
 * 而那时模型已经拿到了半份资料。
 */
@ConfigurationProperties(prefix = "sableos.skills")
public record SkillResourceProperties(@DefaultValue Resource resource) {

  public SkillResourceProperties {
    resource = resource == null ? new Resource(null) : resource;
  }

  /** 单资源字节上限（供装配复用同一口径）。 */
  public int maxResourceBytes() {
    return resource.maxBytes();
  }

  /**
   * 单个 Skill 包内参考资料的字节上限（{@code sableos.skills.resource.max-bytes}）。
   *
   * @param maxBytes 上限字节数，默认 256 KiB（262144）
   */
  public record Resource(@DefaultValue("262144") Integer maxBytes) {

    /** 单资源字节上限的默认值（256 KiB）。 */
    public static final int DEFAULT_MAX_BYTES = 256 * 1024;

    public Resource {
      if (maxBytes == null) {
        maxBytes = DEFAULT_MAX_BYTES;
      }
      // 解包装成原始 int 再判定：Integer 的 == 会被 PMD WrapperTypeEqualityRule 判违规。
      int limit = maxBytes;
      if (limit <= 0) {
        throw new IllegalArgumentException("sableos.skills.resource.max-bytes 必须为正数，实际为 " + limit);
      }
      if (limit >= Integer.MAX_VALUE) {
        // 读取侧按「上限 + 1」探测越界，取 Integer.MAX_VALUE 会让探测溢出。
        throw new IllegalArgumentException(
            "sableos.skills.resource.max-bytes 必须小于 " + Integer.MAX_VALUE);
      }
    }
  }
}
