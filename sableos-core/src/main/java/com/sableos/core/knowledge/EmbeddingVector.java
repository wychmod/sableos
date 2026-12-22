package com.sableos.core.knowledge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** 不可变嵌入向量：外部只能拿到副本，避免 BLOB 解码后数组被调用方原地修改。 */
public final class EmbeddingVector {

  private static final double ZERO_NORM_EPSILON = 1.0e-12d;

  private final float[] values;

  public EmbeddingVector(float[] source) {
    if (source == null || source.length == 0) {
      throw new IllegalArgumentException("嵌入向量不能为空");
    }
    this.values = source.clone();
    for (float value : values) {
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException("嵌入向量包含非有限值");
      }
    }
  }

  public int dimension() {
    return values.length;
  }

  /** 返回独立副本；调用方修改不会影响本向量。 */
  public float[] copyValues() {
    return values.clone();
  }

  /** 余弦相似度；任一向量零范数时返回 0，不产生 NaN。 */
  public double cosine(EmbeddingVector other) {
    if (other == null || other.dimension() != dimension()) {
      return 0.0d;
    }
    double dot = 0.0d;
    double left = 0.0d;
    double right = 0.0d;
    for (int index = 0; index < values.length; index++) {
      float a = values[index];
      float b = other.values[index];
      dot += a * b;
      left += a * a;
      right += b * b;
    }
    if (left < ZERO_NORM_EPSILON || right < ZERO_NORM_EPSILON) {
      return 0.0d;
    }
    return dot / (Math.sqrt(left) * Math.sqrt(right));
  }

  /** 小端 float32 编码，SQLite BLOB 与 PostgreSQL BYTEA 共用同一格式。 */
  public byte[] toLittleEndianBytes() {
    ByteBuffer buffer =
        ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (float value : values) {
      buffer.putFloat(value);
    }
    return buffer.array();
  }

  public static EmbeddingVector fromLittleEndianBytes(byte[] bytes) {
    if (bytes == null || bytes.length == 0 || bytes.length % Float.BYTES != 0) {
      throw new IllegalArgumentException("向量 BLOB 长度必须是 4 的倍数且非空");
    }
    ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    float[] result = new float[bytes.length / Float.BYTES];
    for (int index = 0; index < result.length; index++) {
      result[index] = buffer.getFloat();
    }
    return new EmbeddingVector(result);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof EmbeddingVector vector && Arrays.equals(values, vector.values);
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(values);
  }
}
