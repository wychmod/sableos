package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

/** 文件写入/编辑类工具的目标版本：路径 + 当前内容哈希（不存在记为 absent）。 */
public final class FileTargetVersionResolver implements TargetVersionResolver {

  private static final Set<String> TOOLS = Set.of("write_file", "edit_file", "multi_edit");
  private static final long MAX_HASH_BYTES = 1_048_576L;

  @Override
  public boolean supports(String toolName) {
    return TOOLS.contains(toolName);
  }

  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    JsonNode args = TargetResolverSupport.parse(rawArgumentsJson);
    String rawPath = TargetResolverSupport.text(args, "path");
    if (rawPath == null || rawPath.isBlank()) {
      return Optional.empty();
    }
    Path absolute = Path.of(rawPath).toAbsolutePath().normalize();
    String version = versionOf(absolute);
    return Optional.of(
        new ResolvedTarget(
            toolName,
            rawPath,
            absolute.toString(),
            version,
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            "写入 " + absolute,
            false));
  }

  private static String versionOf(Path path) {
    if (!Files.exists(path)) {
      return "absent";
    }
    if (!Files.isRegularFile(path)) {
      return "not-a-file";
    }
    try {
      byte[] bytes = Files.readAllBytes(path);
      if (bytes.length > MAX_HASH_BYTES) {
        return "size:" + bytes.length;
      }
      return "sha256:"
          + TargetResolverSupport.hash(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
    } catch (IOException e) {
      return "unreadable";
    }
  }
}
