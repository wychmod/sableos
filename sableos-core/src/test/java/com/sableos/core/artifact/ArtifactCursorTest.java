package com.sableos.core.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 034 / FR-002：分页游标绑定范围与过滤条件，非法游标一律 400。 */
class ArtifactCursorTest {

  private static final Instant PUBLISHED = Instant.parse("2026-06-01T00:00:00Z");

  @Test
  @DisplayName("游标可往返，且保留类别过滤")
  void roundTrips() {
    ArtifactCursor cursor =
        new ArtifactCursor(ArtifactCategory.TASK_SNAPSHOT, PUBLISHED, "art_abc");
    ArtifactCursor decoded = ArtifactCursor.decode(cursor.encode(), ArtifactCategory.TASK_SNAPSHOT);
    assertThat(decoded).isEqualTo(cursor);
  }

  @Test
  @DisplayName("不过滤类别的游标同样可往返")
  void roundTripsWithoutCategory() {
    ArtifactCursor cursor = new ArtifactCursor(null, PUBLISHED, "art_abc");
    assertThat(ArtifactCursor.decode(cursor.encode(), null)).isEqualTo(cursor);
  }

  @Test
  @DisplayName("亚毫秒时刻不被截断：PostgreSQL 微秒/纳秒精度下同一毫秒的行不会漏翻")
  void keepsSubMillisecondPrecision() {
    Instant precise = Instant.parse("2026-06-01T00:00:00.123456789Z");
    ArtifactCursor cursor =
        new ArtifactCursor(ArtifactCategory.TOOL_RESULT_CACHE, precise, "art_x");
    Instant decoded =
        ArtifactCursor.decode(cursor.encode(), ArtifactCategory.TOOL_RESULT_CACHE).publishedAt();
    assertThat(decoded).isEqualTo(precise);
  }

  @Test
  @DisplayName("跨类别或非法游标一律拒绝")
  void rejectsForeignOrMalformedCursor() {
    ArtifactCursor cursor =
        new ArtifactCursor(ArtifactCategory.TASK_SNAPSHOT, PUBLISHED, "art_abc");
    assertThatThrownBy(
            () -> ArtifactCursor.decode(cursor.encode(), ArtifactCategory.TOOL_RESULT_CACHE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArtifactCursor.decode("not-a-cursor!!", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ArtifactCursor.decode("bm90LWEtdjE=", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("选择摘要按排序后的 ID 计算：同集合不同顺序同摘要，改选则不同")
  void selectionDigestIsOrderInsensitive() {
    String first = new CleanupSelection(List.of("art_b", "art_a")).digest();
    String reordered = new CleanupSelection(List.of("art_a", "art_b")).digest();
    String changed = new CleanupSelection(List.of("art_a", "art_c")).digest();
    assertThat(first).isEqualTo(reordered);
    assertThat(changed).isNotEqualTo(first);
  }

  @Test
  @DisplayName("选择集拒绝空、超限与重复 ID")
  void validatesSelection() {
    assertThatThrownBy(() -> new CleanupSelection(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new CleanupSelection(List.of("art_a", "art_a")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new CleanupSelection(
                    java.util.stream.IntStream.range(0, 101)
                        .mapToObj(index -> "art_" + index)
                        .toList()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
