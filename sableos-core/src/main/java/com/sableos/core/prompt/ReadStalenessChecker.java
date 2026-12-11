package com.sableos.core.prompt;

/**
 * 组装期「旧文件读取结果 vs 当前文件内容」的核验端口（044）。
 *
 * <p>{@link PromptBuilder} 在把 {@code read_file} 结果送进模型之前，对<b>本次真正要发出的</b>结果逐条核验：文件是否已变更 / 已删除 /
 * 无法确认；结论只用于在<b>模型可见副本</b>上追加状态说明，会话原文（{@code sessions.messages_json}）与审计原文 （{@code
 * tool_invocations.result_json}）一个字都不改。
 *
 * <p><b>为什么是「取当前版本」而不是「判一条结果」</b>：同一会话可能先后读过同一文件的旧 / 新版本，两条结果要各自判断。 端口返回<b>当前磁盘版本</b>，由 {@link
 * #statusOf} 拿每条结果自带的摘要去比；同一次组装内同路径只真的读一次盘， 天然满足「同一路径一次组装只检查一次」。
 *
 * <p><b>为什么放 core</b>：core 不能依赖 {@code sableos-tool} 的 {@code Sandbox}，但可以依赖同模块的 {@code
 * com.sableos.core.filechange}（025 的 {@code FileVersion} / {@code FilePaths}）。生产实现放在 {@code
 * sableos-tool}，由装配层注入。
 */
public interface ReadStalenessChecker {

  /**
   * 读当前磁盘版本。
   *
   * @param realPath 读取时记录的规范真实路径（{@code /} 分隔的规范化文本）
   * @return 当前版本；无法核验（无权读取 / 目标不是普通文件 / IO 失败）时返回 {@link CurrentFile#unverifiable()}
   */
  CurrentFile currentFile(String realPath);

  /** 当前磁盘版本；{@code sha256} 为空表示无法核验。 */
  record CurrentFile(boolean exists, String sha256) {

    public CurrentFile {
      if (!exists) {
        sha256 = null;
      }
    }

    /** 目标已删除。 */
    public static CurrentFile deleted() {
      return new CurrentFile(false, null);
    }

    /** 当前内容可读，版本为 {@code sha256}。 */
    public static CurrentFile present(String sha256) {
      return new CurrentFile(sha256 != null && !sha256.isBlank(), sha256);
    }

    /** 无法核验（当前无权读取 / 读不到 / 不是普通文件）。 */
    public static CurrentFile unverifiable() {
      return new CurrentFile(true, null);
    }

    /** 是否拿到可比较的当前摘要。 */
    public boolean comparable() {
      return sha256 != null && !sha256.isBlank();
    }
  }

  /** 单条读取结果的核验结论。 */
  enum Verification {
    UNCHANGED,
    CHANGED,
    DELETED,
    UNVERIFIABLE
  }

  /**
   * 用「读取时记录的摘要」与「当前磁盘版本」比对。
   *
   * <p>{@code FileVersion.matches} 的权威判据是「存在性 + 真实路径 + 摘要 + 字节数」。这里只比内容三件套：路径是读取当时的
   * 记录，目标被替换成指向别处的软链属于内容漂移，应判「已变更」而不是「路径不同所以无法确认」。
   *
   * @param recordedSha256 读取时刻的 SHA-256（旧会话 / 无记录时为 null）
   * @param current 当前磁盘版本；null 表示没有核验器
   */
  static Verification statusOf(String recordedSha256, CurrentFile current) {
    if (recordedSha256 == null || recordedSha256.isBlank() || current == null) {
      return Verification.UNVERIFIABLE;
    }
    if (!current.exists()) {
      return Verification.DELETED;
    }
    if (!current.comparable()) {
      return Verification.UNVERIFIABLE;
    }
    // 摘要由 FilePaths.sha256 产出、恒为小写十六进制。用 MessageDigest.isEqual 做常量时间比较：
    // 既避开 equalsIgnoreCase 的 Unicode 大小写映射（findsecbugs IMPROPER_UNICODE），
    // 也避开普通 equals 的计时侧信道告警（UNSAFE_HASH_EQUALS）。
    boolean same =
        java.security.MessageDigest.isEqual(
            recordedSha256.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            current.sha256().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return same ? Verification.UNCHANGED : Verification.CHANGED;
  }

  /** 无核验能力：全部按「无法确认版本」处理（未装配检查器时的安全默认）。 */
  ReadStalenessChecker NONE = realPath -> CurrentFile.unverifiable();
}
