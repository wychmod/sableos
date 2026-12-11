package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.filechange.ApprovalBinding;
import com.sableos.core.filechange.FileChangePolicy;
import com.sableos.core.filechange.FilePaths;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.UnifiedDiffGenerator;
import com.sableos.core.interaction.ApprovalPreview;
import com.sableos.core.interaction.ApprovalResolution;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.security.SensitiveDataSanitizer;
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

  /** 042：预览脱敏器；无参构造（既有测试）按「无配置密钥」处理。 */
  private final SensitiveDataSanitizer sanitizer;

  /** 042：预览字节上限（与 {@code sableos.filechange.max-diff-preview-bytes} 同口径）。 */
  private final int maxPreviewBytes;

  public FileTargetVersionResolver() {
    this(null, ApprovalPreview.DEFAULT_MAX_BYTES);
  }

  /**
   * 042 生产构造：挂起时给审批人看的 diff 预览需要脱敏与限长。
   *
   * @param sanitizer 脱敏器；{@code null} 时按无配置密钥处理
   * @param maxPreviewBytes 预览字节上限；非正数时取默认值
   */
  public FileTargetVersionResolver(SensitiveDataSanitizer sanitizer, int maxPreviewBytes) {
    this.sanitizer = sanitizer;
    this.maxPreviewBytes =
        maxPreviewBytes > 0 ? maxPreviewBytes : ApprovalPreview.DEFAULT_MAX_BYTES;
  }

  @Override
  public boolean supports(String toolName) {
    return TOOLS.contains(toolName);
  }

  /** 022 口径：只要绑定目标，不要预览（提交器与漂移判定走这条）。 */
  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    return resolveForApproval(toolName, rawArgumentsJson).map(ApprovalResolution::target);
  }

  /**
   * 042：一次读取同时算出绑定目标与展示预览。
   *
   * <p>{@code target} 与 {@code preview} 出自**同一个** {@code (displayName, before, after)} 三元组： 绑定的
   * {@code #diffSha256} 与预览的 {@code diffFingerprint} 必然同值，审批人看到的 diff 就是他批准的那份。
   */
  @Override
  public Optional<ApprovalResolution> resolveForApproval(String toolName, String rawArgumentsJson) {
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
          new ApprovalResolution(unresolvable(toolName, rawPath, real, rawArgumentsJson), null));
    }
    String before = beforeContent(preVersion);
    String after = afterContent(toolName, args, before);
    if (after == null) {
      return Optional.of(
          new ApprovalResolution(unresolvable(toolName, rawPath, real, rawArgumentsJson), null));
    }
    String displayPath = displayName(requested);
    String diff = UnifiedDiffGenerator.render(displayPath, before, after);
    String version =
        new ApprovalBinding(
                null,
                FilePaths.normalize(real),
                preVersion.hashOrAbsent(),
                UnifiedDiffGenerator.fingerprintFromDiff(diff, after))
            .toTargetVersionToken();
    ResolvedTarget target =
        new ResolvedTarget(
            toolName,
            rawPath,
            FilePaths.normalize(real),
            version,
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            "写入 " + real,
            false);
    return Optional.of(
        new ApprovalResolution(
            target,
            ApprovalPreview.create(displayPath, before, after, sanitizer, maxPreviewBytes)));
  }

  /** 目标不可解析（体积超限 / 变换失败）时的占位目标：仍要挂起，但版本标 {@code UNRESOLVABLE}。 */
  private static ResolvedTarget unresolvable(
      String toolName, String rawPath, Path real, String rawArgumentsJson) {
    return new ResolvedTarget(
        toolName,
        rawPath,
        FilePaths.normalize(real),
        UNRESOLVABLE,
        TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
        "写入 " + real,
        false);
  }

  /** 写后全文；入参不足以确定（或变换失败）时返回 {@code null}，由调用方标记为不可解析。 */
  private static String afterContent(String toolName, JsonNode args, String before) {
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
