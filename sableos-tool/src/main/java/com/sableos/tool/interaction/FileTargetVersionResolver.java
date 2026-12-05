package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.filechange.ApprovalBinding;
import com.sableos.core.filechange.FileChangePolicy;
import com.sableos.core.filechange.FilePaths;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.UnifiedDiffGenerator;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.tool.builtin.FileEditTransformer;
import com.sableos.tool.builtin.FileTools;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 文件写入 / 编辑类工具的目标版本（025 升级）。
 *
 * <p>{@code targetVersion} 是 025 的规范绑定串 {@code file:<规范真实路径>@<写前哈希>#<diffSha256>}：022 在执行前用它判漂移，
 * {@code ApprovalBinding.fromTargetVersionToken} 反解后由受保护提交器在临界区锁内按最新实盘重算比对。
 *
 * <p>写后全文与 {@code FileTools} 共用 {@link FileEditTransformer}，保证审批看到的 diff 与实际写入的 diff 同一份口径。
 */
public final class FileTargetVersionResolver implements TargetVersionResolver {

  private static final String WRITE_FILE = "write_file";
  private static final String EDIT_FILE = "edit_file";
  private static final String MULTI_EDIT = "multi_edit";
  private static final Set<String> TOOLS = Set.of(WRITE_FILE, EDIT_FILE, MULTI_EDIT);
  private static final String UNRESOLVABLE = "unresolvable";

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
    Path requested = Path.of(rawPath).toAbsolutePath().normalize();
    Path real = FilePaths.resolveRealPath(requested);
    FileVersion preVersion = readVersion(real);
    if (preVersion.exists() && !FileChangePolicy.isTargetSizeAllowed(preVersion.sizeBytes())) {
      // 与提交器同一个体积上限：超限目标在提交时必然被拒，审批阶段直接标不可解析，避免「批得出来却提交不了」。
      return Optional.of(
          new ResolvedTarget(
              toolName,
              rawPath,
              FilePaths.normalize(real),
              UNRESOLVABLE,
              TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
              "写入 " + real,
              false));
    }
    String after = afterContent(toolName, args, preVersion);
    String version;
    if (after == null) {
      version = UNRESOLVABLE;
    } else {
      version =
          new ApprovalBinding(
                  null,
                  FilePaths.normalize(real),
                  preVersion.hashOrAbsent(),
                  UnifiedDiffGenerator.fingerprint(
                      displayName(requested), beforeContent(preVersion), after))
              .toTargetVersionToken();
    }
    return Optional.of(
        new ResolvedTarget(
            toolName,
            rawPath,
            FilePaths.normalize(real),
            version,
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            "写入 " + real,
            false));
  }

  /** 写后全文；入参不足以确定（或变换失败）时返回 {@code null}，由调用方标记为不可解析。 */
  private static String afterContent(String toolName, JsonNode args, FileVersion preVersion) {
    String before = beforeContent(preVersion);
    try {
      if (WRITE_FILE.equals(toolName)) {
        return FileEditTransformer.writeContent(TargetResolverSupport.text(args, "content"));
      }
      if (EDIT_FILE.equals(toolName)) {
        return FileEditTransformer.applyEdit(
            before,
            TargetResolverSupport.text(args, "oldString"),
            TargetResolverSupport.text(args, "newString"));
      }
      return FileEditTransformer.applyMultiEdit(before, edits(args)).content();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static List<FileTools.Edit> edits(JsonNode args) {
    JsonNode node = args == null ? null : args.path("edits");
    if (node == null || !node.isArray()) {
      return List.of();
    }
    List<FileTools.Edit> out = new ArrayList<>();
    for (JsonNode item : node) {
      JsonNode replaceAll = item.path("replaceAll");
      out.add(
          new FileTools.Edit(
              TargetResolverSupport.text(item, "oldString"),
              TargetResolverSupport.text(item, "newString"),
              replaceAll.isBoolean() ? replaceAll.asBoolean() : null));
    }
    return out;
  }

  private static String beforeContent(FileVersion preVersion) {
    if (!preVersion.exists()) {
      return null;
    }
    try {
      return new String(
          Files.readAllBytes(Path.of(preVersion.resolvedRealPath())), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return null;
    }
  }

  private static FileVersion readVersion(Path real) {
    String normalized = FilePaths.normalize(real);
    if (!FilePaths.existsNoFollow(real)) {
      return FileVersion.absent(normalized);
    }
    if (!Files.isRegularFile(real)) {
      return new FileVersion(normalized, true, null, -1L, null, null);
    }
    try {
      // 与提交器同一口径（流式 SHA-256 + 文件长度）。此前这里对 >1MiB 的文件返回 null 哈希，会让审批绑定在提交时
      // 必然因「写前版本变了」失败，等于大文件永远批不下来。
      return new FileVersion(
          normalized, true, FilePaths.sha256(real), Files.size(real), null, null);
    } catch (IOException e) {
      return new FileVersion(normalized, true, null, -1L, null, null);
    }
  }

  private static String displayName(Path requested) {
    Path fileName = requested.getFileName();
    return fileName == null ? FilePaths.normalize(requested) : fileName.toString();
  }
}
