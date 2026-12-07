package com.sableos.core.artifact;

import java.io.InputStream;

/**
 * 受管文件端口（契约 §2 第 3 步；实现位于 {@code sableos-tool}）。
 *
 * <p>实现必须以类别受管根、路径真实化、普通文件与登记身份（大小 + SHA-256）四重条件为前提，并在删除前后过现行 {@code
 * Sandbox.enforce(FILE_WRITE)}；任何无法核实的情形返回失败并保留目标。
 */
public interface ArtifactFileStore {

  /**
   * 核实受管文件并采集身份。
   *
   * @throws ArtifactStorageException 文件不在受管根内、不是普通文件或不可读
   */
  FileFingerprint inspect(ArtifactCategory category, String storageKey);

  /**
   * 仅用于启动对账的核实：把「确实不存在」与「无法核实」分开。
   *
   * <p>文件不存在返回空；存在但沙箱拒绝、路径越界、类型不符或不可读一律抛 {@link ArtifactStorageException}。对账不能把不可核实
   * 当成缺失——那会把仍在的文件误标成已删除并永久清掉生产端派生状态。
   */
  java.util.Optional<FileFingerprint> locate(ArtifactCategory category, String storageKey);

  /**
   * 打开受管文件；删除资格生效期间不得调用。
   *
   * @throws ArtifactStorageException 文件缺失、大小不符或沙箱拒绝读取
   */
  InputStream open(ArtifactCategory category, String storageKey, long expectedSizeBytes);

  /**
   * 受控删除：复核根、父目录链、文件类型与身份后删除单个普通文件。
   *
   * @return 删除结果与原因码
   */
  DeleteOutcome delete(
      ArtifactCategory category, String storageKey, long expectedSizeBytes, String expectedSha256);

  /** 发布一条不可变派生文件（由生产端在登记前调用），返回其身份。 */
  FileFingerprint publish(ArtifactCategory category, String storageKey, byte[] content);

  /**
   * 文件身份。
   *
   * @param sizeBytes 逻辑字节数
   * @param sha256 内容 SHA-256
   * @param storageFingerprint 内部根与物理对象身份
   */
  record FileFingerprint(long sizeBytes, String sha256, String storageFingerprint) {}

  /**
   * 删除结果。
   *
   * @param result 分类
   * @param reasonCode 失败原因码（成功为 null）
   */
  record DeleteOutcome(DeleteResult result, String reasonCode) {}

  /** 删除分类。 */
  enum DeleteResult {
    /** 由本次调用删除。 */
    DELETED,
    /** 执行时已缺失。 */
    ALREADY_ABSENT,
    /** 未删除或结果存疑。 */
    FAILED
  }
}
