package com.sableos.core.provider;

/** 模型正文增量的消费方。{@code streaming=false} 表示这一次就是整段正文。 */
@FunctionalInterface
public interface StreamDeltaConsumer {

  void onTextDelta(String text, boolean streaming);
}
