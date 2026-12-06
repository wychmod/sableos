package com.sableos.core.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.StreamDeltaConsumer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 032 / TC-032-04：续写流式去重只推送净新增文本。 */
class ContinuationDeltaDeduplicatorTest {

  @Test
  @DisplayName("续写开头与已交付前缀重叠时剥离重复部分")
  void stripsOverlappingPrefix() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("第一段内容", 128, 4, recorder);

    deduplicator.onTextDelta("第一段内容续写完成", true);

    assertThat(recorder.texts).containsExactly("续写完成");
    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("续写完成");
  }

  @Test
  @DisplayName("按字符分片到达时仍能识别跨分片重叠")
  void stripsOverlapAcrossFragments() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("前面的正文", 128, 4, recorder);

    deduplicator.onTextDelta("前面", true);
    deduplicator.onTextDelta("的正文", true);
    deduplicator.onTextDelta("剩余内容", true);

    assertThat(recorder.texts).containsExactly("剩余内容");
    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("剩余内容");
  }

  @Test
  @DisplayName("短于最小重叠阈值的前缀仍按完整前缀精确去重")
  void stripsExactShortPrefix() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("ab", 128, 4, recorder);

    deduplicator.onTextDelta("abXY", true);

    assertThat(recorder.texts).containsExactly("XY");
    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("XY");
  }

  @Test
  @DisplayName("无重叠时缓冲到阈值后连续直通")
  void noOverlapFlushesBufferedText() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("abcdef", 128, 4, recorder);

    deduplicator.onTextDelta("完全不同的续写", true);

    assertThat(recorder.texts).containsExactly("完全不同的续写");
  }

  @Test
  @DisplayName("短于重叠阈值的续写在结束时一次性刷新")
  void shortContinuationFlushedOnFinish() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("很长很长的前缀正文", 128, 4, recorder);

    deduplicator.onTextDelta("尾巴", true);

    assertThat(recorder.texts).isEmpty();
    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("尾巴");
    assertThat(recorder.texts).containsExactly("尾巴");
  }

  @Test
  @DisplayName("空前缀时实时透传且不做重叠检测")
  void emptyPrefixPassesThrough() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("", 128, 4, recorder);

    deduplicator.onTextDelta("a", true);
    deduplicator.onTextDelta("b", true);

    assertThat(recorder.texts).containsExactly("a", "b");
  }

  @Test
  @DisplayName("重复调用 finish 不重复交付")
  void finishIsIdempotent() {
    Recorder recorder = new Recorder();
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator("重叠前缀", 128, 4, recorder);
    deduplicator.onTextDelta("重叠前缀新增", true);

    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("新增");
    assertThat(deduplicator.finishAndGetNetNewText()).isEqualTo("新增");
    assertThat(recorder.texts).containsExactly("新增");
  }

  private static final class Recorder implements StreamDeltaConsumer {
    private final List<String> texts = new ArrayList<>();

    @Override
    public void onTextDelta(String text, boolean streaming) {
      texts.add(text);
    }
  }
}
