package com.sableos.core.skill;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Skill 包静态校验与解压（028）。
 *
 * <p><b>零脚本执行</b>：全程只用 {@code java.io} / {@code java.util.zip} / UTF-8 文本解析； 脚本文件只做路径清单与字节计入，绝不调用
 * {@code ProcessBuilder}、脚本引擎或赋可执行位。
 *
 * <p><b>防 Zip Slip / Zip Bomb / 软链逃逸</b>：逐条目校验相对路径，按实际读到的字节计数（不信任 {@code ZipEntry.getSize()}
 * 声明值），遇到符号链接条目直接拒绝。
 *
 * <p>校验失败抛 {@link SkillValidationException}，调用方保证此时磁盘与库中既有 {@code ACTIVE} 版本零变更。
 */
public class SkillStagingValidator {

  /** Skill / MCP 服务名统一格式。 */
  static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");

  /** 版本格式。 */
  static final Pattern VERSION_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}");

  private static final String SKILL_FILE = "SKILL.md";
  private static final String SCRIPTS_DIR_PREFIX = "scripts/";
  private static final char NULL_CHAR = '\0';
  private static final int HEX_MASK = 0xF;
  private static final int HEX_SHIFT = 4;
  private static final String PATH_SEPARATOR = "/";
  private static final String BACKSLASH = "\\";
  private static final String DRIVE_SEPARATOR = ":";
  private static final int DRIVE_LETTER_INDEX = 2;
  private static final String FRONTMATTER_FENCE = "---";
  private static final String CRLF = "\r\n";
  private static final String LINE_BREAK = "\n";
  private static final int CENTRAL_HEADER_MIN = 46;
  private static final int EOCD_MIN = 22;
  private static final long CENTRAL_HEADER_SIGNATURE = 0x02014b50L;
  private static final long EOCD_SIGNATURE = 0x06054b50L;
  private static final int HOST_UNIX = 3;
  private static final int UNIX_FILE_TYPE_MASK = 0xF000;
  private static final int UNIX_SYMLINK = 0xA000;
  private static final int ZIP64_ENTRY_COUNT_MARKER = 0xFFFF;
  private static final long ZIP64_OFFSET_MARKER = 0xFFFFFFFFL;

  private final long maxFileBytes;
  private final long maxPackageBytes;
  private final int maxFileCount;
  private final long maxZipBytes;

  public SkillStagingValidator() {
    this(DEFAULT_MAX_FILE_BYTES, DEFAULT_MAX_PACKAGE_BYTES, DEFAULT_MAX_FILE_COUNT);
  }

  public SkillStagingValidator(long maxFileBytes, long maxPackageBytes, int maxFileCount) {
    this.maxFileBytes = maxFileBytes;
    this.maxPackageBytes = maxPackageBytes;
    this.maxFileCount = maxFileCount;
    // 压缩体上限放宽到整包上限的 2 倍：高压缩率合法包也装得下，同时挡住超大上传。
    this.maxZipBytes = maxPackageBytes * 2L;
  }

  /** 单文件上限默认 1 MiB。 */
  public static final long DEFAULT_MAX_FILE_BYTES = 1024L * 1024L;

  /** 整包上限默认 5 MiB。 */
  public static final long DEFAULT_MAX_PACKAGE_BYTES = 5L * 1024L * 1024L;

  /** 文件数上限默认 100。 */
  public static final int DEFAULT_MAX_FILE_COUNT = 100;

  /**
   * 展开 zip 并静态校验，返回通过校验的文件映射（相对路径 → 字节）。
   *
   * @param expectedName 期望 Skill 名（可空，非空时须与 frontmatter 一致）
   * @param zipStream zip 输入流（由调用方负责关闭）
   */
  public ValidatedSkill validateZip(String expectedName, String version, InputStream zipStream) {
    byte[] raw = readAllBounded(zipStream);
    rejectSymlinkEntries(raw);
    Map<String, byte[]> files = unzip(new ByteArrayInputStream(raw));
    return validate(expectedName, version, files);
  }

  /** 读入全部 zip 原始字节，并对压缩体设上限（防「解压前就撑爆内存」）。 */
  private byte[] readAllBounded(InputStream in) {
    try {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] chunk = new byte[8 * 1024];
      long count = 0L;
      int read;
      while ((read = in.read(chunk)) > 0) {
        count += read;
        if (count > maxZipBytes) {
          throw validationFailure("OVERSIZE_PACKAGE", "", "压缩包本身超过体积上限");
        }
        out.write(chunk, 0, read);
      }
      return out.toByteArray();
    } catch (IOException e) {
      throw new SkillValidationException(
          "Skill 包读取失败",
          new SkillValidationReport(false, null, null, "", 0, 0, List.of(), List.of()));
    }
  }

  /**
   * 扫描 zip 中央目录，拒绝 POSIX 符号链接条目。
   *
   * <p>JDK 的 {@code ZipEntry} 不暴露外部属性，因此直接解析中央目录：偏移 4 的高字节是 host OS（3 = Unix）， 偏移 38 的 4 字节是外部属性，其高
   * 16 位的文件类型 {@code 0xA000} 即符号链接。
   */
  private static void rejectSymlinkEntries(byte[] raw) {
    int eocd = findEndOfCentralDirectory(raw);
    if (eocd < 0) {
      return;
    }
    int entryCount = readUnsignedShort16(raw, eocd + 10);
    long offset = readUnsignedInt32(raw, eocd + 16);
    // zip64 / 越界：中央目录不可信时放弃软链扫描。安全性不因此降低——展开走 ZipInputStream，
    // 条目一律按普通文件写入，绝不会创建符号链接；这里只是「能判则拒绝」的额外门。
    if (entryCount == ZIP64_ENTRY_COUNT_MARKER
        || offset == ZIP64_OFFSET_MARKER
        || offset < 0
        || offset > raw.length - CENTRAL_HEADER_MIN) {
      return;
    }
    int cursor = (int) offset;
    for (int i = 0; i < entryCount; i++) {
      if (cursor < 0 || cursor + CENTRAL_HEADER_MIN > raw.length) {
        return;
      }
      if (readUnsignedInt32(raw, cursor) != CENTRAL_HEADER_SIGNATURE) {
        return;
      }
      int hostOs = (readUnsignedShort16(raw, cursor + 4) >> 8) & 0xFF;
      int externalAttrs = (int) readUnsignedInt32(raw, cursor + 38);
      int nameLen = readUnsignedShort16(raw, cursor + 28);
      int extraLen = readUnsignedShort16(raw, cursor + 30);
      int commentLen = readUnsignedShort16(raw, cursor + 32);
      if (hostOs == HOST_UNIX && ((externalAttrs >>> 16) & UNIX_FILE_TYPE_MASK) == UNIX_SYMLINK) {
        int nameStart = cursor + CENTRAL_HEADER_MIN;
        String name =
            new String(
                raw, nameStart, Math.min(nameLen, raw.length - nameStart), StandardCharsets.UTF_8);
        throw validationFailure("SYMLINK_ESCAPE", name, "包内禁止符号链接条目");
      }
      long next = (long) cursor + CENTRAL_HEADER_MIN + nameLen + extraLen + commentLen;
      if (next > raw.length) {
        return;
      }
      cursor = (int) next;
    }
  }

  /** 从尾部精确匹配 EOCD：除签名外还要求「偏移 + 22 + 注释长度 == 文件长度」，避免命中压缩注释里的伪造签名。 */
  private static int findEndOfCentralDirectory(byte[] raw) {
    for (int i = raw.length - EOCD_MIN; i >= 0; i--) {
      if (readUnsignedInt32(raw, i) != EOCD_SIGNATURE) {
        continue;
      }
      int commentLen = readUnsignedShort16(raw, i + 20);
      if ((long) i + EOCD_MIN + commentLen == raw.length) {
        return i;
      }
    }
    return -1;
  }

  private static int readUnsignedShort16(byte[] data, int offset) {
    return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
  }

  private static long readUnsignedInt32(byte[] data, int offset) {
    return ((long) (data[offset] & 0xFF))
        | ((long) (data[offset + 1] & 0xFF) << 8)
        | ((long) (data[offset + 2] & 0xFF) << 16)
        | ((long) (data[offset + 3] & 0xFF) << 24);
  }

  /** 校验一组已展开的相对路径 → 字节映射。 */
  public ValidatedSkill validate(
      String expectedName, String version, Map<String, byte[]> rawFiles) {
    List<SkillValidationIssue> issues = new ArrayList<>();
    Map<String, byte[]> files = new TreeMap<>();
    List<String> scriptPaths = new ArrayList<>();
    long totalBytes = collectEntries(rawFiles, issues, files, scriptPaths);
    checkPackageLimits(files, totalBytes, issues);

    // 若所有条目都在同一个顶层目录下，剥离这层前缀（常见打包方式）。
    Map<String, byte[]> stripped = stripSingleTopDirectory(files);
    String[] nameAndDescription = new String[2];
    validateSkillMd(stripped, expectedName, issues, nameAndDescription);
    if (version == null || !VERSION_PATTERN.matcher(version).matches()) {
      issues.add(new SkillValidationIssue("INVALID_VERSION", "", "版本标识格式非法"));
    }

    SkillValidationReport report =
        new SkillValidationReport(
            issues.isEmpty(),
            nameAndDescription[0],
            version,
            sha256Of(stripped),
            totalBytes,
            files.size(),
            List.copyOf(scriptPaths),
            List.copyOf(issues));
    if (!report.valid()) {
      throw new SkillValidationException(firstIssueMessage(report), report);
    }
    return new ValidatedSkill(
        report, Map.copyOf(stripped), nameAndDescription[0], nameAndDescription[1]);
  }

  /** 逐条目做路径 / 单文件体积校验并收集；返回总字节数。 */
  private long collectEntries(
      Map<String, byte[]> rawFiles,
      List<SkillValidationIssue> issues,
      Map<String, byte[]> files,
      List<String> scriptPaths) {
    long totalBytes = 0L;
    for (Map.Entry<String, byte[]> entry : rawFiles.entrySet()) {
      String path = normalizeEntryName(entry.getKey());
      if (path == null || path.isEmpty()) {
        issues.add(
            new SkillValidationIssue("INVALID_PATH", String.valueOf(entry.getKey()), "包内存在空路径条目"));
        continue;
      }
      if (!isSafeRelativePath(path)) {
        issues.add(new SkillValidationIssue("PATH_TRAVERSAL", path, "检测到越界路径"));
        continue;
      }
      byte[] content = entry.getValue() == null ? new byte[0] : entry.getValue();
      if (content.length > maxFileBytes) {
        issues.add(new SkillValidationIssue("OVERSIZE_FILE", path, "单文件超过体积上限"));
        continue;
      }
      totalBytes += content.length;
      files.put(path, content);
      if (path.startsWith(SCRIPTS_DIR_PREFIX) || looksLikeScript(path)) {
        scriptPaths.add(path);
      }
    }
    return totalBytes;
  }

  /** 整包文件数与总字节上限。 */
  private void checkPackageLimits(
      Map<String, byte[]> files, long totalBytes, List<SkillValidationIssue> issues) {
    if (files.size() > maxFileCount) {
      issues.add(new SkillValidationIssue("TOO_MANY_FILES", "", "包内文件数超过上限"));
    }
    if (totalBytes > maxPackageBytes) {
      issues.add(new SkillValidationIssue("OVERSIZE_PACKAGE", "", "包体总大小超过上限"));
    }
  }

  /** SKILL.md 存在性、frontmatter 与期望名一致性；结果写入 {@code nameAndDescription[0..1]}。 */
  private void validateSkillMd(
      Map<String, byte[]> stripped,
      String expectedName,
      List<SkillValidationIssue> issues,
      String[] nameAndDescription) {
    byte[] skillMd = stripped.get(SKILL_FILE);
    if (skillMd == null) {
      issues.add(new SkillValidationIssue("MISSING_SKILL_MD", SKILL_FILE, "根目录缺少 SKILL.md"));
      return;
    }
    Map<String, Object> frontmatter;
    try {
      frontmatter = parseFrontmatter(new String(skillMd, StandardCharsets.UTF_8));
    } catch (RuntimeException parseError) {
      // SnakeYAML 语法错误 / 非映射结构：契约要求 400 + INVALID_FRONTMATTER，不能漏成 500。
      issues.add(
          new SkillValidationIssue("INVALID_FRONTMATTER", SKILL_FILE, "SKILL.md frontmatter 无法解析"));
      return;
    }
    String skillName = asText(frontmatter.get("name"));
    String description = asText(frontmatter.get("description"));
    nameAndDescription[0] = skillName;
    nameAndDescription[1] = description;
    boolean frontmatterMissing = skillName == null || description == null;
    if (frontmatterMissing) {
      issues.add(
          new SkillValidationIssue(
              "INVALID_FRONTMATTER", SKILL_FILE, "SKILL.md frontmatter 必须含非空 name 与 description"));
      return;
    }
    if (!NAME_PATTERN.matcher(skillName).matches()) {
      issues.add(new SkillValidationIssue("INVALID_NAME", SKILL_FILE, "SKILL.md name 格式非法"));
    }
    boolean expectedProvided = expectedName != null && !expectedName.isBlank();
    if (expectedProvided && !expectedName.equals(skillName)) {
      issues.add(
          new SkillValidationIssue(
              "NAME_MISMATCH", SKILL_FILE, "请求的 Skill 名与 SKILL.md frontmatter 不一致"));
    }
  }

  /** 解压 zip 为相对路径 → 字节；拒绝符号链接条目与越界条目。 */
  private Map<String, byte[]> unzip(InputStream zipStream) {
    Map<String, byte[]> files = new LinkedHashMap<>();
    long totalBytes = 0L;
    try (ZipInputStream zip = new ZipInputStream(zipStream, StandardCharsets.UTF_8)) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if (entry.isDirectory()) {
          continue;
        }
        String name = normalizeEntryName(entry.getName());
        if (name == null || !isSafeRelativePath(name)) {
          throw validationFailure("PATH_TRAVERSAL", String.valueOf(name), "检测到越界路径");
        }
        byte[] content = readBounded(zip, name);
        totalBytes += content.length;
        if (totalBytes > maxPackageBytes) {
          throw validationFailure("OVERSIZE_PACKAGE", name, "包体总大小超过上限");
        }
        if (files.size() >= maxFileCount) {
          throw validationFailure("TOO_MANY_FILES", name, "包内文件数超过上限");
        }
        files.put(name, content);
      }
    } catch (IOException e) {
      throw new SkillValidationException(
          "Skill 包解压失败",
          new SkillValidationReport(false, null, null, "", 0, 0, List.of(), List.of()));
    }
    return files;
  }

  /** 逐块读取单条目，强制单文件上限（不信任 ZipEntry 声明的大小）。 */
  private byte[] readBounded(InputStream in, String name) throws IOException {
    java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
    byte[] chunk = new byte[8 * 1024];
    long count = 0L;
    int read;
    while ((read = in.read(chunk)) > 0) {
      count += read;
      if (count > maxFileBytes) {
        throw validationFailure("OVERSIZE_FILE", name, "单文件超过体积上限");
      }
      buffer.write(chunk, 0, read);
    }
    return buffer.toByteArray();
  }

  private static String normalizeEntryName(String raw) {
    if (raw == null) {
      return null;
    }
    return raw.replace('\\', '/').strip();
  }

  /** 安全相对路径：非空、无前导分隔符 / 盘符、无 {@code ..} 段、无空字符。 */
  static boolean isSafeRelativePath(String path) {
    if (path == null || path.isBlank() || path.indexOf(NULL_CHAR) >= 0) {
      return false;
    }
    if (path.startsWith(PATH_SEPARATOR) || path.startsWith(BACKSLASH)) {
      return false;
    }
    if (path.length() >= DRIVE_LETTER_INDEX && path.charAt(1) == DRIVE_SEPARATOR.charAt(0)) {
      return false;
    }
    for (String segment : path.split(PATH_SEPARATOR)) {
      if ("..".equals(segment)) {
        return false;
      }
    }
    return true;
  }

  /** 若全部条目共处同一个顶层目录，剥离该前缀；否则原样返回。 */
  private static Map<String, byte[]> stripSingleTopDirectory(Map<String, byte[]> files) {
    if (files.isEmpty()) {
      return files;
    }
    String top = null;
    for (String path : files.keySet()) {
      int slash = path.indexOf(PATH_SEPARATOR.charAt(0));
      if (slash <= 0) {
        return files;
      }
      String prefix = path.substring(0, slash);
      if (top == null) {
        top = prefix;
      } else if (!top.equals(prefix)) {
        return files;
      }
    }
    if (files.containsKey(SKILL_FILE)) {
      return files;
    }
    Map<String, byte[]> stripped = new TreeMap<>();
    int offset = top.length() + 1;
    for (Map.Entry<String, byte[]> entry : files.entrySet()) {
      stripped.put(entry.getKey().substring(offset), entry.getValue());
    }
    return stripped;
  }

  private static boolean looksLikeScript(String path) {
    String lower = path.toLowerCase(Locale.ROOT);
    return lower.endsWith(".sh") || lower.endsWith(".bat") || lower.endsWith(".ps1");
  }

  static Map<String, Object> parseFrontmatter(String markdown) {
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

  /** 内容 SHA-256：按路径排序后逐条累计「路径 + 字节」，保证同内容不同顺序也稳定。 */
  static String sha256Of(Map<String, byte[]> files) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      Set<String> sorted = new TreeSet<>(files.keySet());
      for (String path : sorted) {
        digest.update(path.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(files.get(path));
        digest.update((byte) 0);
      }
      byte[] hash = digest.digest();
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte value : hash) {
        hex.append(Character.forDigit((value >> HEX_SHIFT) & HEX_MASK, 16));
        hex.append(Character.forDigit(value & HEX_MASK, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  private static SkillValidationException validationFailure(
      String code, String path, String message) {
    SkillValidationIssue issue = new SkillValidationIssue(code, path, message);
    return new SkillValidationException(
        "Skill 包校验失败 [" + code + "]: " + message,
        new SkillValidationReport(false, null, null, "", 0, 0, List.of(), List.of(issue)));
  }

  private static String firstIssueMessage(SkillValidationReport report) {
    if (report.issues().isEmpty()) {
      return "Skill 包校验失败";
    }
    SkillValidationIssue first = report.issues().get(0);
    return "Skill 包校验失败 [" + first.code() + "]: " + first.message();
  }

  private static String asText(Object value) {
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value).strip();
    return text.isEmpty() ? null : text;
  }

  /** 校验通过的 Skill：报告 + 已剥离顶层目录的文件映射 + 解析出的元信息。 */
  public record ValidatedSkill(
      SkillValidationReport report,
      Map<String, byte[]> files,
      String skillName,
      String description) {

    public ValidatedSkill {
      files = (files == null) ? Map.of() : Map.copyOf(files);
    }
  }

  /** 便于单元测试构造 zip。 */
  public static InputStream zipOf(Map<String, byte[]> files) {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> entry : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    } catch (IOException e) {
      throw new IllegalStateException("构造测试 zip 失败", e);
    }
    return new ByteArrayInputStream(out.toByteArray());
  }
}
