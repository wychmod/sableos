package com.sableos.boot.persona;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 人格库配置（{@code sableos.persona.*}）。
 *
 * <p>{@code custom-write-enabled} 使用包装类型并显式兜底：零配置部署时不得因为绑定缺省值而静默关闭写入。
 */
@ConfigurationProperties(prefix = "sableos.persona")
public record PersonaProperties(
    @DefaultValue("") String dir,
    @DefaultValue("262144") Integer maxFileBytes,
    @DefaultValue("true") Boolean customWriteEnabled) {

  public PersonaProperties {
    dir = dir == null ? "" : dir.trim();
    if (maxFileBytes == null) {
      maxFileBytes = 256 * 1024;
    }
    int limit = maxFileBytes;
    if (limit < 1) {
      throw new IllegalArgumentException("sableos.persona.max-file-bytes 必须为正数");
    }
    if (limit >= Integer.MAX_VALUE) {
      throw new IllegalArgumentException("sableos.persona.max-file-bytes 必须小于 Integer.MAX_VALUE");
    }
    customWriteEnabled = customWriteEnabled == null || customWriteEnabled;
  }

  /** 是否允许自定义人格写操作。 */
  public boolean writesEnabled() {
    return Boolean.TRUE.equals(customWriteEnabled);
  }

  /** 人格根目录；未显式配置时跟随工作区根。 */
  public Path resolveDir(String workspaceRoot) {
    if (!dir.isBlank()) {
      return Path.of(dir).toAbsolutePath().normalize();
    }
    return Path.of(workspaceRoot, "personas").toAbsolutePath().normalize();
  }
}
