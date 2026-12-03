package com.sableos.tool.builtin;

import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.tool.ToolFailureException;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * 内置网页正文工具 {@code web_fetch}：抓取 http(s) 页面，HTML 转 Markdown，其余文本原样返回。
 *
 * <p>执行顺序即安全不变量：先拒绝非 http(s)（此时零请求、也不调用沙箱），再 {@code sandbox.enforce(HTTP_REQUEST, url)}，然后 GET。共享
 * {@link RestClient} 已关闭自动重定向；本工具最多手动跟随 3 次，<b>每一次</b>都先把 Location 解析成绝对 URL，校验协议后再
 * enforce，通过才发下一跳。只校验初始 URL 会被 {@code 302} 带到内网或白名单外。
 *
 * <p>单次 GET 上限 15 秒（共享客户端的读超时是 30 秒，这里再收一刀）。响应体最多读 2MB。审计仍由 ToolExecutor 落 {@code
 * tool_invocations}，这里不写库、不写日志。
 */
public class WebFetchTools {

  static final int DEFAULT_MAX_CHARS = 20_000;

  /** maxChars 的硬上限：防止模型传入一个巨大值，把近 2MB 正文整段塞进上下文。 */
  static final int MAX_CHARS = 100_000;

  static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

  static final int MAX_REDIRECTS = 3;

  static final String CHAR_TRUNCATION_HINT = "已截断，可增大 maxChars";

  static final String MAX_CHARS_TRUNCATION_HINT = "已截断，已达 maxChars 上限 " + MAX_CHARS;

  static final String BYTE_TRUNCATION_HINT = "已截断，响应超过 2MB";

  private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

  private static final String SCHEME_HTTP = "http";

  private static final String SCHEME_HTTPS = "https";

  private static final int ASCII_UPPER_A = 'A';

  private static final int ASCII_UPPER_Z = 'Z';

  private static final int ASCII_CASE_OFFSET = 'a' - 'A';

  private static final char CARRIAGE_RETURN = '\r';

  private static final char LINE_FEED = '\n';

  private static final String TOP_TEXT = "text";

  private static final String TOP_APPLICATION = "application";

  private static final String SUB_HTML = "html";

  private static final String SUB_PLAIN = "plain";

  private static final String SUB_MARKDOWN = "markdown";

  private static final String SUB_X_MARKDOWN = "x-markdown";

  private static final String SUB_MD = "md";

  private static final String SUB_JSON = "json";

  private final Sandbox sandbox;

  private final RestClient restClient;

  private final Duration timeout;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：RestClient 是无状态、线程安全的 HTTP 客户端抽象，构造注入即依赖注入本就必须持有协作者引用，"
              + "并非把可变内部表示暴露出去（本类无返回该字段的 getter，方法内只在栈上使用）。"
              + "撤销条件：一旦本类新增暴露 restClient 的 getter，或对其做原地可变配置，须重新评估并移除本抑制。")
  public WebFetchTools(Sandbox sandbox, RestClient restClient) {
    this(sandbox, restClient, DEFAULT_TIMEOUT);
  }

  /** 测试注入更短的超时，生产路径走 15 秒。 */
  WebFetchTools(Sandbox sandbox, RestClient restClient, Duration timeout) {
    this.sandbox = sandbox;
    this.restClient = restClient;
    this.timeout = timeout;
  }

  @Tool(name = "web_fetch", description = "抓取网页并返回正文（HTML 转 Markdown），用于阅读搜索结果")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String webFetch(
      @ToolParam(description = "http/https URL") String url,
      @ToolParam(required = false, description = "最大返回字符数，默认 20000，上限 100000") Integer maxChars) {
    // 协议校验在 enforce 之前：file/ftp 即使沙箱放行也不能发请求。ArchUnit 因此豁免本方法。
    String target = vettedHttpUrl(url, maxChars);
    sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, target));
    int requested = maxChars == null ? DEFAULT_MAX_CHARS : maxChars;
    boolean capped = requested > MAX_CHARS;
    int limit = capped ? MAX_CHARS : requested;
    return fetch(target, limit, capped);
  }

  private String fetch(String target, int maxChars, boolean maxCharsCapped) {
    URI current = parse(target);
    for (int followed = 0; ; followed++) {
      Snapshot hop = get(current);
      if (!hop.redirect()) {
        return truncate(render(hop, current.toString()), hop.truncated(), maxChars, maxCharsCapped);
      }
      if (followed >= MAX_REDIRECTS) {
        throw new ToolFailureException("重定向超过 " + MAX_REDIRECTS + " 次", false);
      }
      URI next = nextUri(current, hop.location());
      sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, next.toString()));
      current = next;
    }
  }

  /** 解析并校验协议。非法时抛失败，调用方不得 enforce、不得发请求。 */
  private static String vettedHttpUrl(String url, Integer maxChars) {
    if (maxChars != null && maxChars < 1) {
      throw new ToolFailureException("maxChars 必须是正整数", false);
    }
    if (url == null || url.isBlank()) {
      throw new ToolFailureException("url 不能为空", false);
    }
    String trimmed = url.trim();
    requireHttp(parse(trimmed));
    return trimmed;
  }

  private static URI nextUri(URI current, String location) {
    if (location == null || location.isBlank()) {
      throw new ToolFailureException("重定向缺少 Location", false);
    }
    String trimmed = location.trim();
    if (hasLineBreak(trimmed)) {
      throw new ToolFailureException("重定向 Location 无效", false);
    }
    URI resolved = stripFragment(current.resolve(parse(trimmed)));
    requireHttp(resolved);
    return resolved;
  }

  private static void requireHttp(URI uri) {
    String scheme = uri.getScheme();
    if (!isHttpScheme(scheme)) {
      String shown = scheme == null ? "（无）" : sanitize(scheme);
      throw new ToolFailureException("仅允许 http/https，当前协议为 " + shown, false);
    }
    String host = uri.getHost();
    if (host == null || host.isBlank()) {
      throw new ToolFailureException("URL 缺少主机名", false);
    }
  }

  private static boolean hasLineBreak(String value) {
    if (value.indexOf(CARRIAGE_RETURN) >= 0) {
      return true;
    }
    return value.indexOf(LINE_FEED) >= 0;
  }

  private static boolean isHttpScheme(String scheme) {
    return asciiEqualsIgnoreCase(scheme, SCHEME_HTTP)
        || asciiEqualsIgnoreCase(scheme, SCHEME_HTTPS);
  }

  private static boolean asciiEqualsIgnoreCase(String value, String expected) {
    if (value == null || value.length() != expected.length()) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      if (asciiLower(value.charAt(i)) != expected.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  private static char asciiLower(char value) {
    if (value >= ASCII_UPPER_A && value <= ASCII_UPPER_Z) {
      return (char) (value + ASCII_CASE_OFFSET);
    }
    return value;
  }

  private static URI parse(String url) {
    try {
      return URI.create(url);
    } catch (IllegalArgumentException ex) {
      throw new ToolFailureException("URL 无法解析", false);
    }
  }

  private static URI stripFragment(URI uri) {
    if (uri.getRawFragment() == null) {
      return uri;
    }
    try {
      return new URI(
          uri.getScheme(), uri.getRawAuthority(), uri.getRawPath(), uri.getRawQuery(), null);
    } catch (URISyntaxException ex) {
      throw new ToolFailureException("重定向 Location 无法解析", false);
    }
  }

  private Snapshot get(URI uri) {
    try {
      return withTimeout(() -> exchange(uri));
    } catch (ResourceAccessException ex) {
      throw networkFailure(ex);
    }
  }

  private Snapshot exchange(URI uri) {
    return restClient.get().uri(uri).exchange((request, response) -> readResponse(response));
  }

  private Snapshot readResponse(ClientHttpResponse response) throws IOException {
    HttpStatusCode status = response.getStatusCode();
    int code = status.value();
    if (isFollowableRedirect(code)) {
      return Snapshot.redirect(response.getHeaders().getFirst(HttpHeaders.LOCATION));
    }
    if (!status.is2xxSuccessful()) {
      throw new ToolFailureException("HTTP 状态码 " + code, status.is5xxServerError());
    }
    MediaType contentType = readContentType(response);
    BodyKind kind = kindOf(contentType);
    if (kind == BodyKind.UNSUPPORTED) {
      throw new ToolFailureException(
          "不支持的 Content-Type: " + typeName(contentType, response), false);
    }
    Charset charset = charsetOf(contentType);
    byte[] peeked = readBounded(response.getBody());
    boolean truncated = peeked.length > MAX_BODY_BYTES;
    byte[] body = truncated ? Arrays.copyOf(peeked, MAX_BODY_BYTES) : peeked;
    return Snapshot.success(kind, charset, body, truncated);
  }

  private static boolean isFollowableRedirect(int status) {
    return status == HttpStatus.MOVED_PERMANENTLY.value()
        || status == HttpStatus.FOUND.value()
        || status == HttpStatus.SEE_OTHER.value()
        || status == HttpStatus.TEMPORARY_REDIRECT.value()
        || status == HttpStatus.PERMANENT_REDIRECT.value();
  }

  private static MediaType readContentType(ClientHttpResponse response) {
    try {
      return response.getHeaders().getContentType();
    } catch (InvalidMediaTypeException ex) {
      throw new ToolFailureException("不支持的 Content-Type: " + typeName(null, response), false);
    }
  }

  private static String typeName(MediaType type, ClientHttpResponse response) {
    if (type != null) {
      return type.getType() + "/" + type.getSubtype();
    }
    String raw = response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
    if (raw == null || raw.isBlank()) {
      return "（缺失）";
    }
    return sanitize(raw);
  }

  private static Charset charsetOf(MediaType type) {
    try {
      return type.getCharset();
    } catch (UnsupportedCharsetException ex) {
      throw new ToolFailureException("不支持的字符集: " + sanitize(type.toString()), false);
    }
  }

  private static BodyKind kindOf(MediaType type) {
    if (type == null) {
      return BodyKind.UNSUPPORTED;
    }
    if (is(type, TOP_TEXT, SUB_HTML)) {
      return BodyKind.HTML;
    }
    if (isPassThrough(type)) {
      return BodyKind.TEXT;
    }
    return BodyKind.UNSUPPORTED;
  }

  private static boolean isPassThrough(MediaType type) {
    if (is(type, TOP_TEXT, SUB_PLAIN)) {
      return true;
    }
    if (is(type, TOP_TEXT, SUB_JSON)) {
      return true;
    }
    if (is(type, TOP_APPLICATION, SUB_JSON)) {
      return true;
    }
    return isMarkdown(type);
  }

  private static boolean isMarkdown(MediaType type) {
    if (is(type, TOP_TEXT, SUB_MARKDOWN)) {
      return true;
    }
    if (is(type, TOP_TEXT, SUB_X_MARKDOWN)) {
      return true;
    }
    return is(type, TOP_TEXT, SUB_MD);
  }

  private static boolean is(MediaType type, String top, String sub) {
    return top.equals(type.getType()) && sub.equals(type.getSubtype());
  }

  private static byte[] readBounded(InputStream body) throws IOException {
    if (body == null) {
      return new byte[0];
    }
    return body.readNBytes(MAX_BODY_BYTES + 1);
  }

  private static String render(Snapshot hop, String finalUrl) {
    byte[] body = hop.body() == null ? new byte[0] : hop.body();
    if (hop.kind() == BodyKind.HTML) {
      String charsetName = hop.charset() == null ? null : hop.charset().name();
      return HtmlToMarkdown.convert(body, charsetName, finalUrl);
    }
    Charset charset = hop.charset() == null ? StandardCharsets.UTF_8 : hop.charset();
    return decode(body, charset);
  }

  private static String decode(byte[] body, Charset charset) {
    CharsetDecoder decoder =
        charset
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE);
    try {
      return decoder.decode(ByteBuffer.wrap(body)).toString();
    } catch (CharacterCodingException ex) {
      return new String(body, charset);
    }
  }

  private static String truncate(
      String text, boolean bodyTruncated, int maxChars, boolean maxCharsCapped) {
    String content = text == null ? "" : text;
    boolean charTruncated = content.length() > maxChars;
    if (charTruncated) {
      content = content.substring(0, maxChars);
    }
    StringBuilder out = new StringBuilder(content);
    if (bodyTruncated) {
      out.append("\n\n…（").append(BYTE_TRUNCATION_HINT).append('）');
    }
    if (charTruncated) {
      String hint = maxCharsCapped ? MAX_CHARS_TRUNCATION_HINT : CHAR_TRUNCATION_HINT;
      out.append("\n\n…（").append(hint).append('）');
    }
    return out.toString();
  }

  private <T> T withTimeout(Supplier<T> action) {
    CompletableFuture<T> future = new CompletableFuture<>();
    Thread worker =
        Thread.startVirtualThread(
            () -> {
              try {
                future.complete(action.get());
              } catch (Exception ex) {
                future.completeExceptionally(ex);
              }
            });
    try {
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException ex) {
      worker.interrupt();
      throw new ToolFailureException(timeoutMessage(), true);
    } catch (ExecutionException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new ToolFailureException("请求失败", true);
    } catch (InterruptedException ex) {
      worker.interrupt();
      Thread.currentThread().interrupt();
      throw new ToolFailureException("请求被中断", true);
    }
  }

  private String timeoutMessage() {
    long millis = timeout.toMillis();
    long second = TimeUnit.SECONDS.toMillis(1);
    if (millis % second == 0) {
      return "请求超时（" + TimeUnit.MILLISECONDS.toSeconds(millis) + "s）";
    }
    return "请求超时（" + millis + "ms）";
  }

  private ToolFailureException networkFailure(ResourceAccessException ex) {
    if (causedByTimeout(ex)) {
      return new ToolFailureException(timeoutMessage(), true, ex);
    }
    String detail = ex.getMessage() == null ? "网络错误" : sanitize(ex.getMessage());
    return new ToolFailureException("请求失败：" + detail, true, ex);
  }

  private static boolean causedByTimeout(Throwable error) {
    Throwable current = error;
    while (current != null) {
      if (current instanceof TimeoutException
          || current instanceof HttpTimeoutException
          || current instanceof SocketTimeoutException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /** 用户或对端可控的片段入失败消息前先去掉换行，避免日志被注掉。 */
  private static String sanitize(String value) {
    return value.replaceAll("[\r\n]", "_");
  }

  private enum BodyKind {
    HTML,
    TEXT,
    UNSUPPORTED
  }

  private record Snapshot(
      boolean redirect,
      String location,
      BodyKind kind,
      Charset charset,
      byte[] body,
      boolean truncated) {

    private static Snapshot redirect(String location) {
      return new Snapshot(true, location, null, null, null, false);
    }

    private static Snapshot success(
        BodyKind kind, Charset charset, byte[] body, boolean truncated) {
      return new Snapshot(false, null, kind, charset, body, truncated);
    }
  }
}
