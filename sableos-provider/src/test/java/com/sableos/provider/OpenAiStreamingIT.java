package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.LlmCallAuditor;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** 锁定 spring-ai-openai 1.1.8 的真实分块：上游未发 B 时，A 已经回调。 */
@Tag("integration")
class OpenAiStreamingIT {

  @Test
  void firstChunkIsVisibleBeforeLaterChunks() throws Exception {
    CountDownLatch firstChunkWritten = new CountDownLatch(1);
    CountDownLatch releaseRest = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    java.util.concurrent.atomic.AtomicReference<Throwable> serverError =
        new java.util.concurrent.atomic.AtomicReference<>();
    java.io.ByteArrayOutputStream sent = new java.io.ByteArrayOutputStream();
    ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
    Thread listener =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (Socket socket = server.accept()) {
                    requests.incrementAndGet();
                    int length = readHeaders(socket.getInputStream());
                    if (length >= 0) {
                      readFully(socket.getInputStream(), length);
                    } else {
                      readChunked(socket.getInputStream());
                    }
                    OutputStream raw = socket.getOutputStream();
                    OutputStream out =
                        new java.io.FilterOutputStream(raw) {
                          @Override
                          public void write(byte[] buffer, int off, int len)
                              throws java.io.IOException {
                            sent.write(buffer, off, len);
                            raw.write(buffer, off, len);
                          }

                          @Override
                          public void write(int value) throws java.io.IOException {
                            sent.write(value);
                            raw.write(value);
                          }
                        };
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    writeChunk(out, chunk("第一段正文", null));
                    writeChunk(out, ": ping\r\n\r\n");
                    out.flush();
                    firstChunkWritten.countDown();
                    if (!releaseRest.await(5, TimeUnit.SECONDS)) {
                      return;
                    }
                    writeChunk(out, chunk("第二段正文", null));
                    writeChunk(out, toolChunk());
                    writeChunk(out, "data: [DONE]\r\n\r\n");
                    writeChunk(out, "");
                    out.flush();
                  } catch (Exception ex) {
                    serverError.set(ex);
                  }
                });
    try {
      int port = server.getLocalPort();
      ProvidersProperties properties =
          new ProvidersProperties(
              List.of(
                  new ProvidersProperties.Provider(
                      "openai-local", "openai", "test-key", "http://127.0.0.1:" + port)));
      SpringAiProviderServiceImpl service =
          new SpringAiProviderServiceImpl(
              new ProviderChatModelFactory().build(properties),
              properties,
              new ToolSchemaAdapter(),
              auditor());
      List<String> deltas = new CopyOnWriteArrayList<>();
      List<Boolean> streaming = new CopyOnWriteArrayList<>();
      Thread caller =
          Thread.ofVirtual()
              .start(
                  () -> {
                    ProviderResponse response =
                        service.chatStream(
                            "s",
                            profile(),
                            new ProviderRequest("hello", List.of()),
                            (text, live) -> {
                              deltas.add(text);
                              streaming.add(live);
                            },
                            null);
                    deltas.add("TOOLS:" + response.toolCalls().size());
                    if (!response.toolCalls().isEmpty()) {
                      deltas.add("ID:" + response.toolCalls().get(0).id());
                    }
                  });
      assertThat(firstChunkWritten.await(5, TimeUnit.SECONDS))
          .withFailMessage(() -> String.valueOf(serverError.get()))
          .isTrue();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (deltas.isEmpty() && System.nanoTime() < deadline) {
        Thread.sleep(20);
      }
      assertThat(deltas)
          .withFailMessage(
              () ->
                  "deltas="
                      + deltas
                      + " server="
                      + serverError.get()
                      + " sent="
                      + sent.toString(java.nio.charset.StandardCharsets.UTF_8)
                          .replace("\r", "\\r")
                          .replace("\n", "\\n"))
          .contains("第一段正文");
      assertThat(deltas).doesNotContain("第二段正文");
      releaseRest.countDown();
      caller.join(5_000);
      assertThat(deltas).contains("第二段正文");
      assertThat(streaming).containsOnly(true);
      assertThat(deltas).contains("ID:call_t1");
      assertThat(requests.get()).isEqualTo(1);
    } finally {
      listener.interrupt();
      server.close();
    }
  }

  @Test
  void mockProviderDeliversWholeTextOnce() {
    ProvidersProperties properties =
        new ProvidersProperties(
            List.of(new ProvidersProperties.Provider("mock", "mock", null, null)));
    SpringAiProviderServiceImpl service =
        new SpringAiProviderServiceImpl(
            new ProviderChatModelFactory().build(properties),
            properties,
            new ToolSchemaAdapter(),
            auditor());
    List<Boolean> streaming = new ArrayList<>();
    ProviderResponse response =
        service.chatStream(
            "s",
            new Profile(
                "mock-agent",
                null,
                null,
                new Profile.ProviderRef("mock", "mock-model", null),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new Profile.Settings(2, 5)),
            new ProviderRequest("Tool[save_memory]: ok", List.of()),
            (text, live) -> streaming.add(live),
            null);
    assertThat(streaming).containsExactly(false);
    assertThat(response.content()).contains("已记住");
    assertThat(response.toolCalls()).isEmpty();
  }

  private static LlmCallAuditor auditor() {
    return (sessionId, provider, model, usage, success, errorMessage, durationMs) -> {};
  }

  private static Profile profile() {
    return new Profile(
        "agent",
        null,
        null,
        new Profile.ProviderRef("openai-local", "gpt-test", null),
        List.of("http_get"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(2, 5));
  }

  private static int readHeaders(InputStream input) throws java.io.IOException {
    ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
    byte[] tail = new byte[4];
    int filled = 0;
    while (filled < 4 || tail[0] != '\r' || tail[1] != '\n' || tail[2] != '\r' || tail[3] != '\n') {
      int value = input.read();
      if (value < 0) {
        break;
      }
      headerBytes.write(value);
      if (filled < 4) {
        tail[filled++] = (byte) value;
      } else {
        tail[0] = tail[1];
        tail[1] = tail[2];
        tail[2] = tail[3];
        tail[3] = (byte) value;
      }
    }
    String headers = headerBytes.toString(StandardCharsets.ISO_8859_1);
    int index = headers.toLowerCase().indexOf("content-length:");
    if (index < 0) {
      return -1;
    }
    int end = headers.indexOf('\r', index);
    String value = headers.substring(index + "content-length:".length(), end).trim();
    return Integer.parseInt(value);
  }

  private static void readChunked(InputStream input) throws java.io.IOException {
    while (true) {
      String line = readLine(input);
      int size = Integer.parseInt(line.split(";", 2)[0].trim(), 16);
      if (size == 0) {
        readLine(input);
        return;
      }
      readFully(input, size);
      readLine(input);
    }
  }

  private static String readLine(InputStream input) throws java.io.IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    int previous = -1;
    while (true) {
      int value = input.read();
      if (value < 0) {
        break;
      }
      line.write(value);
      if (previous == '\r' && value == '\n') {
        break;
      }
      previous = value;
    }
    return line.toString(StandardCharsets.US_ASCII).trim();
  }

  private static void readFully(InputStream input, int length) throws java.io.IOException {
    int remaining = length;
    byte[] buffer = new byte[1024];
    while (remaining > 0) {
      int read = input.read(buffer, 0, Math.min(buffer.length, remaining));
      if (read < 0) {
        return;
      }
      remaining -= read;
    }
  }

  private static void writeChunk(OutputStream out, String body) throws java.io.IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    out.write((Integer.toHexString(bytes.length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
    out.write(bytes);
    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
  }

  private static void write(OutputStream out, String frame) throws java.io.IOException {
    out.write(frame.getBytes(StandardCharsets.UTF_8));
  }

  private static String chunk(String text, String finish) {
    String reason = finish == null ? "null" : "\"" + finish + "\"";
    return "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-test\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\""
        + text
        + "\"},\"finish_reason\":"
        + reason
        + "}]}\r\n\r\n";
  }

  private static String toolChunk() {
    return "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-test\",\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_t1\",\"type\":\"function\",\"function\":{\"name\":\"http_get\",\"arguments\":\"{}\"}}]},\"finish_reason\":\"tool_calls\"}]}\r\n\r\n";
  }
}
