package com.sableos.tool.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 037 US4：目录排除规则的匹配语义（相对路径段、尾部匹配、大小写不敏感、空配置不排除）。 */
class SearchExclusionsTest {

  @Test
  @DisplayName("空 / null / 全空白配置都不排除任何目录")
  void emptyConfigurationExcludesNothing() {
    for (SearchExclusions exclusions :
        List.of(
            SearchExclusions.NONE,
            SearchExclusions.of(null),
            SearchExclusions.of(List.of()),
            SearchExclusions.of(Arrays.asList("", "   ", "/", "./")))) {
      assertTrue(exclusions.isEmpty());
      assertFalse(exclusions.excludes(Path.of("node_modules")));
      assertFalse(exclusions.excludes(Path.of("a", "b", "c")));
    }
  }

  @Test
  @DisplayName("单段规则命中任意层级的同名目录")
  void singleSegmentRuleMatchesAtAnyDepth() {
    SearchExclusions exclusions = SearchExclusions.of(List.of("node_modules"));

    assertTrue(exclusions.excludes(Path.of("node_modules")));
    assertTrue(exclusions.excludes(Path.of("web", "node_modules")));
    assertTrue(exclusions.excludes(Path.of("a", "b", "node_modules")));
    assertFalse(exclusions.excludes(Path.of("node_modules_backup")));
    assertFalse(exclusions.excludes(Path.of("src")));
  }

  @Test
  @DisplayName("多段规则必须完整尾部匹配，中间隔断不算")
  void multiSegmentRuleMatchesOnlyWholeTail() {
    SearchExclusions exclusions = SearchExclusions.of(List.of("build/generated"));

    assertTrue(exclusions.excludes(Path.of("build", "generated")));
    assertTrue(exclusions.excludes(Path.of("x", "build", "generated")));
    // 更深的后代不需要命中：preVisitDirectory 已在该目录处 SKIP_SUBTREE，根本不会走到它下面。
    assertFalse(exclusions.excludes(Path.of("x", "build", "generated", "deep")));
    assertFalse(exclusions.excludes(Path.of("build")));
    assertFalse(exclusions.excludes(Path.of("generated")));
    assertFalse(exclusions.excludes(Path.of("generated", "build")));
  }

  @Test
  @DisplayName("规则归一化：反斜杠、重复斜杠、首尾斜杠、大小写都按同一口径处理")
  void rulesAreNormalized() {
    SearchExclusions exclusions =
        SearchExclusions.of(Arrays.asList("\\Node_Modules\\", "//build//out//", "build/out"));

    assertTrue(exclusions.excludes(Path.of("NODE_MODULES")));
    assertTrue(exclusions.excludes(Path.of("build", "out")));
    // 重复声明去重后只出现一次，供结果说明使用（说明里统一按归一化后的小写形态显示）
    assertEquals(List.of("node_modules", "build/out"), exclusions.rules());
  }

  @Test
  @DisplayName("规则多于目录层数时不命中；空相对路径（搜索根自身）永不命中")
  void ruleDeeperThanDirectoryNeverMatches() {
    SearchExclusions exclusions = SearchExclusions.of(List.of("a/b/c"));

    assertFalse(exclusions.excludes(Path.of("a")));
    assertFalse(exclusions.excludes(Path.of("a", "b")));
    assertTrue(exclusions.excludes(Path.of("a", "b", "c")));
  }

  @Test
  @DisplayName("SearchToolProperties 把配置列表转成规则；未配置即 NONE")
  void propertiesExposeExclusions() {
    assertTrue(new SearchToolProperties(null).exclusions().isEmpty());
    assertTrue(new SearchToolProperties(List.of()).exclusions().isEmpty());
    assertTrue(
        new SearchToolProperties(List.of("target")).exclusions().excludes(Path.of("target")));
  }
}
