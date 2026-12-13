package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.eval.EvalEnvironment;
import com.sableos.core.eval.EvalQuestionResult;
import com.sableos.core.eval.EvalReport;
import com.sableos.core.eval.EvalStatus;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 059 FR-017 / FR-018 / SC-008：参数校验、退出码与 text / json 输出。 */
class EvalCommandTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");

  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final String originalLogTarget = System.getProperty(EvalCommand.LOG_TARGET_PROPERTY);
  private final String originalUnattended = System.getProperty(EvalCommand.UNATTENDED_PROPERTY);

  private ByteArrayOutputStream stdout;
  private ByteArrayOutputStream stderr;

  @TempDir Path tempDir;

  @BeforeEach
  void capture() {
    stdout = new ByteArrayOutputStream();
    stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
  }

  @AfterEach
  void restore() {
    System.setOut(originalOut);
    System.setErr(originalErr);
    restoreProperty(EvalCommand.LOG_TARGET_PROPERTY, originalLogTarget);
    restoreProperty(EvalCommand.UNATTENDED_PROPERTY, originalUnattended);
  }

  @Test
  @DisplayName("--output 非法时直接 3，不执行任何题目")
  void invalidOutputModeIsInputError() throws Exception {
    AtomicBoolean executed = new AtomicBoolean();
    EvalCommand command =
        command(
            suite(),
            (s, a, c) -> {
              executed.set(true);
              return new EvalCommand.EvalExecution(allPassed(), null);
            });
    command.output = "yaml";

    assertThat(command.call()).isEqualTo(3);
    assertThat(executed).isFalse();
    assertThat(text(stderr)).contains("--output");
  }

  @Test
  @DisplayName("--concurrency 越界时返回 3")
  void invalidConcurrencyIsInputError() throws Exception {
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));
    command.concurrency = 9;

    assertThat(command.call()).isEqualTo(3);
    assertThat(text(stderr)).contains("--concurrency");
  }

  @Test
  @DisplayName("题库解析失败返回 3 并点名文件")
  void badSuiteIsInputError() throws Exception {
    Path broken = tempDir.resolve("broken.yaml");
    Files.writeString(broken, "schemaVersion: 1\nquestions: [\n", StandardCharsets.UTF_8);
    EvalCommand command =
        command(broken, (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));

    assertThat(command.call()).isEqualTo(3);
    assertThat(text(stderr)).contains("broken.yaml");
  }

  @Test
  @DisplayName("基准报告不存在返回 3")
  void missingBaselineIsInputError() throws Exception {
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));
    command.baseline = tempDir.resolve("absent.json").toString();

    assertThat(command.call()).isEqualTo(3);
    assertThat(text(stderr)).contains("基准报告不存在");
  }

  @Test
  @DisplayName("全部通过退出码 0")
  void allPassedIsZero() throws Exception {
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));

    assertThat(command.call()).isZero();
    assertThat(text(stderr)).contains("PASSED").contains("通过率 100.0%");
  }

  @Test
  @DisplayName("有 FAILED 退出码 1；有 ERROR 退出码 2；两者并存优先 1")
  void exitCodesFollowStatuses() throws Exception {
    assertThat(
            command(
                    suite(),
                    (s, a, c) -> new EvalCommand.EvalExecution(report(EvalStatus.FAILED), null))
                .call())
        .isEqualTo(1);
    assertThat(
            command(
                    suite(),
                    (s, a, c) -> new EvalCommand.EvalExecution(report(EvalStatus.ERROR), null))
                .call())
        .isEqualTo(2);
    EvalReport mixed = report(EvalStatus.FAILED, EvalStatus.ERROR);
    assertThat(command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(mixed, null)).call())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("--output json 把报告写到 stdout，摘要仍在 stderr")
  void jsonModeWritesMachineReadableReport() throws Exception {
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));
    command.output = "json";

    assertThat(command.call()).isZero();

    JsonNode root = new ObjectMapper().readTree(text(stdout));
    assertThat(root.get("schemaVersion").asInt()).isEqualTo(EvalReport.REPORT_SCHEMA);
    assertThat(root.get("suiteVersion").asText()).isEqualTo("suite-001@1");
    assertThat(root.at("/results/0/status").asText()).isEqualTo("PASSED");
    assertThat(text(stderr)).contains("== 评测报告 ==");
  }

  @Test
  @DisplayName("--out 写出 JSON 报告，可被 --baseline 再读回")
  void outFileIsWrittenAndReadable() throws Exception {
    Path out = tempDir.resolve("report.json");
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(allPassed(), null));
    command.out = out.toString();

    assertThat(command.call()).isZero();
    assertThat(out).exists();
    JsonNode written = new ObjectMapper().readTree(Files.readString(out, StandardCharsets.UTF_8));
    assertThat(written.get("suiteVersion").asText()).isEqualTo("suite-001@1");
  }

  @Test
  @DisplayName("对照段点名退步题目，即使总通过率上升")
  void comparisonNamesRegression() throws Exception {
    EvalReport baseline =
        report(
            "suite-001@1",
            "mock-model",
            new Result("boot-main-class", EvalStatus.PASSED),
            new Result("missing-file", EvalStatus.FAILED),
            new Result("survey-only", EvalStatus.FAILED));
    EvalReport current =
        report(
            "suite-001@1",
            "mock-model",
            new Result("boot-main-class", EvalStatus.FAILED),
            new Result("missing-file", EvalStatus.PASSED),
            new Result("survey-only", EvalStatus.PASSED));
    EvalCommand command =
        command(suite(), (s, a, c) -> new EvalCommand.EvalExecution(current, baseline));

    assertThat(command.call()).isEqualTo(1);
    assertThat(text(stderr)).contains("退步").contains("boot-main-class").contains("新增通过");
  }

  // ---------------------------------------------------------------- 装配

  private EvalCommand command(Path suiteFile, EvalCommand.EvalExecutor executor) {
    EvalCommand command = new EvalCommand(new com.sableos.core.eval.EvalSuiteLoader(), executor);
    command.suite = suiteFile.toString();
    // picocli 在真实命令行里填 defaultValue；直接构造时要自己补，否则会被判成非法取值。
    command.output = "text";
    return command;
  }

  private Path suite() throws Exception {
    Path suite = tempDir.resolve("questions.yaml");
    Files.writeString(
        suite,
        """
        schemaVersion: 1
        suiteVersion: suite-001@1
        questions:
          - id: boot-main-class
            title: 读取入口
            sampleVersion: boot-pom@7530cb9c
            prompt: 请读取 sableos-boot/pom.xml
            allowedTools:
              - read_file
            expected:
              nonEmpty: true
        """,
        StandardCharsets.UTF_8);
    return suite;
  }

  private static EvalReport allPassed() {
    return report(EvalStatus.PASSED);
  }

  private static EvalReport report(EvalStatus... statuses) {
    String[] ids = {"boot-main-class", "missing-file", "survey-only"};
    Result[] results = new Result[statuses.length];
    for (int i = 0; i < statuses.length; i++) {
      results[i] = new Result(ids[i], statuses[i]);
    }
    return report("suite-001@1", "mock-model", results);
  }

  private static EvalReport report(String suiteVersion, String model, Result... results) {
    List<EvalQuestionResult> items =
        java.util.Arrays.stream(results).map(Result::toResult).toList();
    return EvalReport.of(
        suiteVersion,
        NOW,
        NOW.plusSeconds(5),
        new EvalEnvironment("mock", model, "pf", "tf", "eval-agent"),
        items,
        List.of());
  }

  private static String text(ByteArrayOutputStream stream) {
    return stream.toString(StandardCharsets.UTF_8);
  }

  private static void restoreProperty(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }

  private record Result(String id, EvalStatus status) {
    EvalQuestionResult toResult() {
      return new EvalQuestionResult(
          id,
          id,
          "",
          "",
          status,
          List.of(),
          "run-x",
          "session-x",
          null,
          null,
          0,
          0,
          0,
          1L,
          List.of(),
          List.of());
    }
  }
}
