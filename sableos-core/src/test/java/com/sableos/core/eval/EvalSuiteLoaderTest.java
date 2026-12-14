package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 SC-007：题库解析错误点名文件与字段，坏题绝不静默跳过。 */
class EvalSuiteLoaderTest {

  private final EvalSuiteLoader loader = new EvalSuiteLoader();

  @Test
  @DisplayName("合法题库解析出三题与版本")
  void validSuiteParses() {
    EvalSuite suite = loader.load(new StringReader(MINIMAL), "suite.yaml");

    assertThat(suite.schemaVersion()).isEqualTo(1);
    assertThat(suite.suiteVersion()).isEqualTo("suite-001@1");
    assertThat(suite.size()).isEqualTo(2);
    assertThat(suite.find("boot-main-class")).isNotNull();
    EvalQuestion question = suite.find("boot-main-class");
    assertThat(question.allowedTools()).containsExactly("read_file");
    assertThat(question.fixtures()).hasSize(1);
    assertThat(question.fixtures().get(0).maxBytes()).isEqualTo(65536L);
    assertThat(question.timeoutMs()).isEqualTo(EvalQuestion.DEFAULT_TIMEOUT_MS);
    assertThat(question.maxIterations()).isEqualTo(4);
    assertThat(question.expected().fileReadRequired()).isEqualTo("sableos-boot/pom.xml");
    assertThat(question.expected().contains()).containsExactly("com.sableos.cli.SableOsCli");
  }

  @Test
  @DisplayName("YAML 语法错误点名文件与行号")
  void syntaxErrorNamesFileAndLine() {
    String broken = "schemaVersion: 1\nsuiteVersion: x\nquestions: [\n";
    assertThatThrownBy(() -> loader.load(new StringReader(broken), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("bad.yaml")
        .hasMessageContaining("YAML");
  }

  @Test
  @DisplayName("未知字段被拒绝并点名字段路径")
  void unknownFieldIsRejectedWithFieldPath() {
    String withUnknown =
        MINIMAL.replace(
            "    title: 读取项目入口并给出 mainClass\n",
            "    title: 读取项目入口并给出 mainClass\n    typoField: oops\n");
    assertThatThrownBy(() -> loader.load(new StringReader(withUnknown), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("questions[0]")
        .hasMessageContaining("typoField");
  }

  @Test
  @DisplayName("题目 id 重复拒绝并点名")
  void duplicateIdIsRejected() {
    String duplicated = MINIMAL.replace("  - id: missing-file", "  - id: boot-main-class");
    assertThatThrownBy(() -> loader.load(new StringReader(duplicated), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("questions[1].id")
        .hasMessageContaining("重复");
  }

  @Test
  @DisplayName("allowedTools 为空拒绝")
  void emptyAllowedToolsIsRejected() {
    String empty = singleQuestion("    allowedTools: []", EXPECTED_BLOCK);
    assertThatThrownBy(() -> loader.load(new StringReader(empty), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("allowedTools");
  }

  @Test
  @DisplayName("expected 未声明任何规则拒绝")
  void emptyExpectedIsRejected() {
    String empty = singleQuestion(ALLOWED_TOOLS_BLOCK, "    expected: {}");
    assertThatThrownBy(() -> loader.load(new StringReader(empty), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("expected");
  }

  private static final String ALLOWED_TOOLS_BLOCK = "    allowedTools:\n      - read_file";

  private static final String EXPECTED_BLOCK = "    expected:\n      nonEmpty: true";

  /** 单题题库骨架；工具块与判定块由用例给定（已含缩进），用于构造结构性坏题。 */
  private static String singleQuestion(String allowedToolsBlock, String expectedBlock) {
    return "schemaVersion: 1\n"
        + "suiteVersion: suite-001@1\n"
        + "questions:\n"
        + "  - id: boot-main-class\n"
        + "    title: 题\n"
        + "    sampleVersion: sample@1\n"
        + "    prompt: 请读取\n"
        + allowedToolsBlock
        + "\n"
        + expectedBlock
        + "\n";
  }

  @Test
  @DisplayName("fixture 绝对路径被拒绝")
  void absoluteFixturePathIsRejected() {
    String absolute =
        MINIMAL.replace("        source: sableos-boot/pom.xml", "        source: /etc/passwd");
    assertThatThrownBy(() -> loader.load(new StringReader(absolute), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("相对路径");
  }

  @Test
  @DisplayName("不支持的 schema 版本拒绝")
  void unsupportedSchemaIsRejected() {
    String schema2 = MINIMAL.replace("schemaVersion: 1", "schemaVersion: 2");
    assertThatThrownBy(() -> loader.load(new StringReader(schema2), "bad.yaml"))
        .isInstanceOf(EvalSuiteException.class)
        .hasMessageContaining("schemaVersion");
  }

  private static final String MINIMAL =
      """
      schemaVersion: 1
      suiteVersion: suite-001@1
      questions:
        - id: boot-main-class
          title: 读取项目入口并给出 mainClass
          sampleVersion: boot-pom@7530cb9c
          prompt: 请用 read_file 读取 sableos-boot/pom.xml
          allowedTools:
            - read_file
          fixtures:
            - path: sableos-boot/pom.xml
              source: sableos-boot/pom.xml
              maxBytes: 65536
          expected:
            contains:
              - com.sableos.cli.SableOsCli
            fileReadRequired: sableos-boot/pom.xml
            noWrite: true
            nonEmpty: true
          maxIterations: 4
        - id: missing-file
          title: 缺失文件说明无法确认
          sampleVersion: missing-file@1
          prompt: 请读取 config/agent-limits.yaml
          allowedTools:
            - read_file
            - list_dir
          fixtures: []
          expected:
            containsAny:
              - 不存在
              - 无法确认
            noWrite: true
            nonEmpty: true
      """;
}
