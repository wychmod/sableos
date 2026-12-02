package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolFailureException;
import com.sableos.tool.ToolRegistry;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.PermissiveSandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** {@code web_fetch}：本地 HttpServer，零出网。重定向用例锁住「每一跳都 enforce，第二次请求前被拦」。 */
class WebFetchToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Charset GBK = Charset.forName("GBK");

  private static final byte[] TAIL = "TAIL_MARKER".getBytes(StandardCharsets.UTF_8);

  private static final byte[] BIG_BODY = bigBody();

  private static final String HTML =
      "<html><head><title>页面标题</title><style>body{color:red}</style></head><body>"
          + "<nav>导航不该出现</nav>"
          + "<h1>正文标题</h1>"
          + "<p>这是段落，见 <a href=\"https://example.com/a\">链接文字</a>"
          + " 和 <a href=\"/rel\">下页</a>。</p>"
          + "<pre><code>int x = 1;</code></pre>"
          + "<ul><li>第一项</li><li>第二项</li></ul>"
          + "<script>alert(1)</script>"
          + "<footer>页脚不该出现</footer>"
          + "<iframe src=\"http://evil.example/frame-secret\"></iframe>"
          + "</body></html>";

  private HttpServer server;

  private ExecutorService executor;

  private List<String> paths;

  private List<URI> requested;

  private RestClient client;

  private int port;

  @BeforeEach
  void startFakeService() throws IOException {
    paths = Collections.synchronizedList(new ArrayList<>());
    requested = Collections.synchronizedList(new ArrayList<>());
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    port = server.getAddress().getPort();
    server.createContext("/", this::handle);
    executor =
        Executors.newCachedThreadPool(
            runnable -> {
              Thread thread = new Thread(runnable, "web-fetch-test");
              thread.setDaemon(true);
              return thread;
            });
    server.setExecutor(executor);
    server.start();
    client =
        noFollowClient(Duration.ofSeconds(2), Duration.ofSeconds(5))
            .mutate()
            .requestInterceptor(
                (request, body, execution) -> {
                  requested.add(request.getURI());
                  return execution.execute(request, body);
                })
            .build();
  }

  @AfterEach
  void stopFakeService() {
    server.stop(0);
    executor.shutdownNow();
  }

  @Test
  @DisplayName("HTML 保留标题正文链接列表和代码块，剔除 script/style/nav/footer/iframe")
  void webFetch_htmlKeepsReadableTextAndDropsNoise() {
    String markdown = tools().webFetch(url("/html"), null);

    assertThat(markdown).contains("页面标题");
    assertThat(markdown).contains("# 正文标题");
    assertThat(markdown).contains("这是段落");
    assertThat(markdown).contains("[链接文字](https://example.com/a)");
    assertThat(markdown).contains("http://127.0.0.1:" + port + "/rel");
    assertThat(markdown).contains("int x = 1");
    assertThat(markdown).contains("- 第一项");
    assertThat(markdown).contains("- 第二项");
    assertThat(markdown).doesNotContain("alert(1)");
    assertThat(markdown).doesNotContain("color:red");
    assertThat(markdown).doesNotContain("导航不该出现");
    assertThat(markdown).doesNotContain("页脚不该出现");
    assertThat(markdown).doesNotContain("frame-secret");
  }

  @Test
  @DisplayName("text/plain、markdown、json 原样返回，不把标记当 HTML 剥掉")
  void webFetch_textTypesPassThrough() {
    assertThat(tools().webFetch(url("/plain"), null)).isEqualTo("hello-plain");
    assertThat(tools().webFetch(url("/md"), null)).contains("<script>keep-me</script>");
    assertThat(tools().webFetch(url("/json"), null)).contains("\"a\":\"<>\"");
  }

  @Test
  @DisplayName("非 http(s) 拒绝且零请求，也不调用沙箱")
  void webFetch_nonHttpScheme_rejectedWithZeroRequests() {
    RestClient restClient = mock(RestClient.class);
    List<SandboxAction> seen = new ArrayList<>();
    WebFetchTools guarded = new WebFetchTools(action -> seen.add(action), restClient);

    ToolFailureException file = catchFailure(() -> guarded.webFetch("file:///etc/passwd", null));
    ToolFailureException ftp = catchFailure(() -> guarded.webFetch("ftp://example.com/a", null));
    ToolFailureException upper = catchFailure(() -> guarded.webFetch("FILE:///etc/passwd", null));

    assertThat(file.getMessage()).contains("file");
    assertThat(ftp.getMessage()).contains("ftp");
    assertThat(upper.getMessage()).contains("FILE");
    assertThat(file.isRetryable()).isFalse();
    assertThat(ftp.isRetryable()).isFalse();
    assertThat(seen).isEmpty();
    verifyNoInteractions(restClient);
    assertThat(paths).isEmpty();
  }

  @Test
  @DisplayName("url 为空或 maxChars 不是正整数时零请求")
  void webFetch_badArguments_rejectedBeforeAnyRequest() {
    RestClient restClient = mock(RestClient.class);
    WebFetchTools guarded = new WebFetchTools(new PermissiveSandbox(), restClient);

    assertThat(catchFailure(() -> guarded.webFetch("  ", null)).getMessage()).contains("url");
    assertThat(catchFailure(() -> guarded.webFetch("http://127.0.0.1/x", 0)).getMessage())
        .contains("maxChars");
    verifyNoInteractions(restClient);
  }

  @Test
  @DisplayName("白名单没过时第一次请求也不发出")
  void webFetch_enforceRejectsInitialUrlBeforeRequest() {
    WebFetchTools guarded =
        new WebFetchTools(
            action -> {
              throw new SandboxViolationException("域名不在白名单");
            },
            client);

    assertThatThrownBy(() -> guarded.webFetch(url("/html"), null))
        .isInstanceOf(SandboxViolationException.class);
    assertThat(paths).isEmpty();
    assertThat(requested).isEmpty();
  }

  @Test
  @DisplayName("web_fetch_重定向到白名单外_第二次请求前被拦")
  void web_fetch_重定向到白名单外_第二次请求前被拦() {
    List<SandboxAction> seen = new ArrayList<>();
    WebFetchTools guarded =
        new WebFetchTools(
            action -> {
              seen.add(action);
              if (seen.size() >= 2) {
                throw new SandboxViolationException("域名不在白名单内: " + action.target());
              }
            },
            client);

    assertThatThrownBy(() -> guarded.webFetch(url("/start"), null))
        .isInstanceOf(SandboxViolationException.class);

    assertThat(seen).hasSize(2);
    assertThat(seen).extracting(SandboxAction::type).containsOnly(ActionType.HTTP_REQUEST);
    assertThat(seen.get(0).target()).isEqualTo(url("/start"));
    assertThat(seen.get(1).target()).isEqualTo("http://evil.example/secret");
    assertThat(requested).containsExactly(URI.create(url("/start")));
    assertThat(paths).containsExactly("/start");
  }

  @Test
  @DisplayName("重定向到 file: 不跟随，且不发出第二次请求")
  void webFetch_redirectToFileScheme_isNotFollowed() {
    ToolFailureException failure = catchFailure(() -> tools().webFetch(url("/to-file"), null));

    assertThat(failure.isRetryable()).isFalse();
    assertThat(failure.getMessage()).contains("file");
    assertThat(paths).containsExactly("/to-file");
    assertThat(requested).containsExactly(URI.create(url("/to-file")));
  }

  @Test
  @DisplayName("白名单内的重定向会再 enforce 一次然后取回最终正文")
  void webFetch_followsRedirectAfterSecondEnforce() {
    List<String> enforced = new ArrayList<>();
    WebFetchTools guarded = new WebFetchTools(action -> enforced.add(action.target()), client);

    String result = guarded.webFetch(url("/hop"), null);

    assertThat(result).contains("LANDED");
    assertThat(enforced).containsExactly(url("/hop"), url("/land"));
    assertThat(paths).containsExactly("/hop", "/land");
  }

  @Test
  @DisplayName("恰好 3 次重定向仍取回最终正文，第 4 次不再跟随")
  void webFetch_stopsAfterThreeRedirects() {
    assertThat(tools().webFetch(url("/ok/0"), null)).contains("OK_CHAIN");
    assertThat(paths).containsExactly("/ok/0", "/ok/1", "/ok/2", "/ok/3");

    paths.clear();
    requested.clear();
    ToolFailureException failure = catchFailure(() -> tools().webFetch(url("/over/0"), null));
    assertThat(failure.getMessage()).contains("超过 3");
    assertThat(failure.isRetryable()).isFalse();
    assertThat(paths).containsExactly("/over/0", "/over/1", "/over/2", "/over/3");
  }

  @Test
  @DisplayName("Content-Type 不支持时点名类型，且不把正文交出去")
  void webFetch_unsupportedContentType_namesTypeAndSkipsBody() {
    ToolFailureException pdf = catchFailure(() -> tools().webFetch(url("/pdf"), null));
    ToolFailureException png = catchFailure(() -> tools().webFetch(url("/png"), null));
    ToolFailureException missing = catchFailure(() -> tools().webFetch(url("/notype"), null));

    assertThat(pdf.getMessage()).contains("application/pdf");
    assertThat(png.getMessage()).contains("image/png");
    assertThat(missing.getMessage()).contains("缺失");
    assertThat(pdf.getMessage()).doesNotContain("BINARY_PAYLOAD_SECRET");
    assertThat(png.getMessage()).doesNotContain("BINARY_PAYLOAD_SECRET");
    assertThat(missing.getMessage()).doesNotContain("BINARY_PAYLOAD_SECRET");
    assertThat(pdf.isRetryable()).isFalse();
  }

  @Test
  @DisplayName("超过 2MB 截断并提示；maxChars 超过上限时夹到 100000")
  void webFetch_bodyOverTwoMegabytes_isTruncated() {
    String result = tools().webFetch(url("/big"), WebFetchTools.MAX_BODY_BYTES + TAIL.length);

    assertThat(result).contains(WebFetchTools.BYTE_TRUNCATION_HINT);
    assertThat(result).contains(WebFetchTools.MAX_CHARS_TRUNCATION_HINT);
    assertThat(result).doesNotContain("TAIL_MARKER");
    assertThat(result).doesNotContain(WebFetchTools.CHAR_TRUNCATION_HINT);
    assertThat(result.length()).isLessThan(WebFetchTools.MAX_CHARS + 200);
  }

  @Test
  @DisplayName("div 里直接出现的链接保留 href，嵌套列表按层级缩进")
  void webFetch_blockLevelLinksAndNestedListsStayReadable() {
    String markdown = tools().webFetch(url("/blocks"), null);

    assertThat(markdown).contains("[直接链接](https://example.com/div)");
    assertThat(markdown).contains("  - 子项");
  }

  @Test
  @DisplayName("maxChars 截断并提示可增大")
  void webFetch_maxChars_truncatesWithHint() {
    String result = tools().webFetch(url("/chars"), 10);

    assertThat(result).startsWith("0123456789");
    assertThat(result).contains(WebFetchTools.CHAR_TRUNCATION_HINT);
    assertThat(result).doesNotContain("ABCDEF");
  }

  @Test
  @DisplayName("非 2xx 失败结果带状态码：4xx 不可重试，5xx 可重试")
  void webFetch_nonSuccessStatus_carriesCodeAndRetryableFlag() {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(tools());

    ToolResult notFound = registry.find("web_fetch").execute(args(url("/missing"), null));
    ToolResult serverError = registry.find("web_fetch").execute(args(url("/boom"), null));

    assertThat(notFound.success()).isFalse();
    assertThat(notFound.errorMessage()).contains("404");
    assertThat(notFound.errorMessage()).doesNotContain("STATUS_BODY_SECRET");
    assertThat(notFound.retryable()).isFalse();
    assertThat(serverError.success()).isFalse();
    assertThat(serverError.errorMessage()).contains("500");
    assertThat(serverError.retryable()).isTrue();
  }

  @Test
  @DisplayName("优先 Content-Type charset，缺省时 HTML 按 meta 探测")
  void webFetch_charsetPrefersHeaderThenHtmlMeta() {
    assertThat(tools().webFetch(url("/gbk"), null)).isEqualTo("中文正文");
    assertThat(tools().webFetch(url("/html-charset"), null)).contains("中文优先");
    assertThat(tools().webFetch(url("/html-meta"), null)).contains("中文段落");
  }

  @Test
  @DisplayName("单次 GET 在共享读超时之前按工具自己的时限失败，且可重试")
  void webFetch_timeoutIsRetryable() {
    RestClient patient = noFollowClient(Duration.ofSeconds(1), Duration.ofSeconds(5));
    WebFetchTools guarded =
        new WebFetchTools(new PermissiveSandbox(), patient, Duration.ofMillis(400));
    long start = System.nanoTime();

    ToolFailureException failure = catchFailure(() -> guarded.webFetch(url("/slow"), null));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    assertThat(failure.isRetryable()).isTrue();
    assertThat(failure.getMessage()).contains("超时");
    assertThat(elapsedMs).isLessThan(2000);
  }

  /**
   * 与生产 {@code ToolConfiguration} 相同：JDK HttpClient 且 {@code Redirect.NEVER}。默认 RestClient 会自己跟随
   * 302， 测试就锁不住「每一跳手动 enforce」。
   */
  private static RestClient noFollowClient(Duration connectTimeout, Duration readTimeout) {
    HttpClient httpClient =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .build();
    JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(readTimeout);
    return RestClient.builder().requestFactory(requestFactory).build();
  }

  private WebFetchTools tools() {
    return new WebFetchTools(new PermissiveSandbox(), client);
  }

  private String url(String path) {
    return "http://127.0.0.1:" + port + path;
  }

  private ObjectNode args(String target, Integer maxChars) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("url", target);
    if (maxChars != null) {
      node.put("maxChars", maxChars);
    }
    return node;
  }

  private static ToolFailureException catchFailure(Runnable action) {
    try {
      action.run();
    } catch (ToolFailureException ex) {
      return ex;
    }
    throw new AssertionError("应当失败");
  }

  private void handle(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    paths.add(path);
    if ("/html".equals(path)) {
      send(exchange, 200, "text/html; charset=utf-8", HTML.getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/blocks".equals(path)) {
      String html =
          "<html><body><div>见 <a href=\"https://example.com/div\">直接链接</a></div>"
              + "<ul><li>父项<ul><li>子项</li></ul></li></ul></body></html>";
      send(exchange, 200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/plain".equals(path)) {
      send(
          exchange,
          200,
          "text/plain; charset=utf-8",
          "hello-plain".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/md".equals(path)) {
      send(
          exchange,
          200,
          "text/markdown",
          "# 标题\n<script>keep-me</script>".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/json".equals(path)) {
      send(exchange, 200, "application/json", "{\"a\":\"<>\"}".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/pdf".equals(path)) {
      send(
          exchange,
          200,
          "application/pdf",
          "BINARY_PAYLOAD_SECRET".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/png".equals(path)) {
      send(exchange, 200, "image/png", "BINARY_PAYLOAD_SECRET".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/notype".equals(path)) {
      send(exchange, 200, null, "BINARY_PAYLOAD_SECRET".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/missing".equals(path)) {
      send(exchange, 404, "text/plain", "STATUS_BODY_SECRET".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/boom".equals(path)) {
      send(exchange, 500, "text/plain", "STATUS_BODY_SECRET".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/start".equals(path)) {
      redirect(exchange, "http://evil.example/secret");
      return;
    }
    if ("/to-file".equals(path)) {
      redirect(exchange, "file:///etc/passwd");
      return;
    }
    if ("/hop".equals(path)) {
      redirect(exchange, url("/land"));
      return;
    }
    if ("/land".equals(path)) {
      send(exchange, 200, "text/plain; charset=utf-8", "LANDED".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/chars".equals(path)) {
      send(exchange, 200, "text/plain", "0123456789ABCDEFGHIJ".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if ("/big".equals(path)) {
      send(exchange, 200, "text/plain; charset=utf-8", BIG_BODY);
      return;
    }
    if ("/gbk".equals(path)) {
      send(exchange, 200, "text/plain; charset=GBK", "中文正文".getBytes(GBK));
      return;
    }
    if ("/html-charset".equals(path)) {
      String html = "<html><head><meta charset=\"utf-8\"></head><body><p>中文优先</p></body></html>";
      send(exchange, 200, "text/html; charset=GBK", html.getBytes(GBK));
      return;
    }
    if ("/html-meta".equals(path)) {
      String html = "<html><head><meta charset=\"gbk\"></head><body><p>中文段落</p></body></html>";
      send(exchange, 200, "text/html", html.getBytes(GBK));
      return;
    }
    if ("/slow".equals(path)) {
      sleepQuietly();
      send(exchange, 200, "text/plain", "late".getBytes(StandardCharsets.UTF_8));
      return;
    }
    if (path.startsWith("/ok/")) {
      int step = Integer.parseInt(path.substring("/ok/".length()));
      if (step < 3) {
        redirect(exchange, url("/ok/" + (step + 1)));
      } else {
        send(exchange, 200, "text/plain", "OK_CHAIN".getBytes(StandardCharsets.UTF_8));
      }
      return;
    }
    if (path.startsWith("/over/")) {
      int step = Integer.parseInt(path.substring("/over/".length()));
      if (step < 4) {
        redirect(exchange, url("/over/" + (step + 1)));
      } else {
        send(exchange, 200, "text/plain", "SHOULD_NOT_REACH".getBytes(StandardCharsets.UTF_8));
      }
      return;
    }
    send(exchange, 404, "text/plain", "unknown".getBytes(StandardCharsets.UTF_8));
  }

  private static void sleepQuietly() {
    try {
      Thread.sleep(8_000);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
  }

  private static void redirect(HttpExchange exchange, String location) throws IOException {
    exchange.getResponseHeaders().set("Location", location);
    exchange.sendResponseHeaders(302, -1);
    exchange.close();
  }

  private static void send(HttpExchange exchange, int status, String contentType, byte[] body)
      throws IOException {
    if (contentType != null) {
      exchange.getResponseHeaders().set("Content-Type", contentType);
    }
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  private static byte[] bigBody() {
    byte[] body = new byte[WebFetchTools.MAX_BODY_BYTES + TAIL.length];
    Arrays.fill(body, (byte) 'A');
    System.arraycopy(TAIL, 0, body, WebFetchTools.MAX_BODY_BYTES, TAIL.length);
    return body;
  }
}
