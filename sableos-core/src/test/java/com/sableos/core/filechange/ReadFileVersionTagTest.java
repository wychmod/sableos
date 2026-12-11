package com.sableos.core.filechange;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 044：{@code read_file} 版本元信息的编解码——纯文本态与 JSON 字符串编码态都必须能解析与剥离。 */
class ReadFileVersionTagTest {

  private static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");

  private static ReadVersionRecord record(String path, String realPath) {
    return new ReadVersionRecord(path, realPath, 1, 3, "a".repeat(64), 42L, AT, "call-1");
  }

  @Test
  @DisplayName("往返：路径含空格 / 中文 / 反斜杠时字段不丢失")
  void roundTripKeepsFields() {
    String text = "     1\treturn a + b";
    String content =
        ReadFileVersionTag.append(text, record("C:\\work dir\\计算.txt", "C:/work dir/计算.txt"));

    ReadFileVersionTag.Parsed parsed = ReadFileVersionTag.parse(content).orElseThrow();

    assertThat(parsed.strippedContent()).isEqualTo(text);
    assertThat(parsed.record().path()).isEqualTo("C:\\work dir\\计算.txt");
    assertThat(parsed.record().realPath()).isEqualTo("C:/work dir/计算.txt");
    assertThat(parsed.record().startLine()).isEqualTo(1);
    assertThat(parsed.record().endLine()).isEqualTo(3);
    assertThat(parsed.record().sha256()).isEqualTo("a".repeat(64));
    assertThat(parsed.record().sizeBytes()).isEqualTo(42L);
    assertThat(parsed.record().readAt()).isEqualTo(AT);
    assertThat(parsed.record().toolCallId()).isEqualTo("call-1");
    assertThat(parsed.record().hasVersion()).isTrue();
  }

  @Test
  @DisplayName("外层 JSON 编码态：\\n 与转义后的引号不影响解析与剥离")
  void jsonEncodedFormIsParsedAndStripped() {
    String body = "     1\t{\"k\": \"v\"}";
    String encoded =
        ReadFileVersionTag.append(body, record("a.json", "/real/a.json"))
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n");

    ReadFileVersionTag.Parsed parsed = ReadFileVersionTag.parse(encoded).orElseThrow();

    assertThat(parsed.record().realPath()).isEqualTo("/real/a.json");
    assertThat(parsed.strippedContent()).doesNotContain(ReadFileVersionTag.MARKER);
  }

  @Test
  @DisplayName("没有元信息：原样返回，剥离不吞正文")
  void plainContentIsUntouched() {
    String content = "     1\tplain\n     2\tlines";

    assertThat(ReadFileVersionTag.parse(content)).isEmpty();
    assertThat(ReadFileVersionTag.strip(content)).isEqualTo(content);
  }

  @Test
  @DisplayName("元信息损坏（缺 realPath）：按普通正文对待，绝不剥离（避免静默吞掉文件内容）")
  void malformedMetadataIsNotStripped() {
    String content = "     1\tbody <!-- sableos:read path=x broken -->";

    assertThat(ReadFileVersionTag.parse(content)).isEmpty();
    assertThat(ReadFileVersionTag.strip(content)).isEqualTo(content);
  }

  @Test
  @DisplayName("正文里恰好出现同样的注释文本：只认尾部真正追加的那段")
  void onlyTrailingMarkerIsRecognized() {
    String body = "     1\t<!-- sableos:read fake -->";
    String content = ReadFileVersionTag.append(body, record("x.txt", "/x.txt"));

    ReadFileVersionTag.Parsed parsed = ReadFileVersionTag.parse(content).orElseThrow();

    assertThat(parsed.strippedContent()).isEqualTo(body);
    assertThat(parsed.record().realPath()).isEqualTo("/x.txt");
  }
}
