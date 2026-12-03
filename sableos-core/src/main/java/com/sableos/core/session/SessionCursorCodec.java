package com.sableos.core.session;

import com.sableos.core.security.Principal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/**
 * 会话搜索游标的 v1 编解码（026）。
 *
 * <p>明文载荷为 {@code v1|lastActiveAtMillis|base64Url(sessionId)|filterHash16|issuedAtMillis}，整体再做一次无填充
 * Base64URL 编码。{@code filterHash16} 由主体身份与筛选维度共同计算，保证“换筛选条件或换人重放旧游标”立即失效。
 *
 * <p>解码失败一律抛 {@link InvalidSessionCursorException}，不泄露原始游标内容。锚点会话的一致性由存储层用主键回查校验。
 */
public final class SessionCursorCodec {

  public static final String VERSION = "v1";
  public static final Duration DEFAULT_TTL = Duration.ofHours(24);

  private static final char SEPARATOR = '|';
  private static final int SEGMENTS = 5;
  private static final int SEGMENT_VERSION = 0;
  private static final int SEGMENT_LAST_ACTIVE = 1;
  private static final int SEGMENT_SESSION = 2;
  private static final int SEGMENT_HASH = 3;
  private static final int SEGMENT_ISSUED = 4;
  private static final int HASH_LENGTH = 16;

  private final Clock clock;
  private final Duration ttl;

  public SessionCursorCodec() {
    this(Clock.systemUTC(), DEFAULT_TTL);
  }

  public SessionCursorCodec(Clock clock, Duration ttl) {
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.ttl = ttl == null ? DEFAULT_TTL : ttl;
  }

  /** 编码指向某条锚点会话的游标。 */
  public String encode(
      SessionQuery query, Principal principal, Instant lastActiveAt, String sessionId) {
    if (lastActiveAt == null || sessionId == null || sessionId.isBlank()) {
      throw new IllegalArgumentException("游标锚点不能为空");
    }
    SessionQuery filter =
        query == null ? SessionQuery.firstPage(SessionQuery.DEFAULT_LIMIT) : query;
    long issuedAt = clock.instant().toEpochMilli();
    String sessionPart =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(sessionId.getBytes(StandardCharsets.UTF_8));
    String payload =
        VERSION
            + SEPARATOR
            + normalizeToMillis(lastActiveAt).toEpochMilli()
            + SEPARATOR
            + sessionPart
            + SEPARATOR
            + filterHash(filter, principal)
            + SEPARATOR
            + issuedAt;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
  }

  /** 解码并校验语法、版本、筛选指纹与有效期；锚点存在性由存储层继续校验。 */
  public DecodedCursor decode(String cursor, SessionQuery query, Principal principal) {
    if (cursor == null || cursor.isBlank()) {
      throw new InvalidSessionCursorException("游标为空");
    }
    try {
      byte[] decoded = Base64.getUrlDecoder().decode(cursor);
      String payload = new String(decoded, StandardCharsets.UTF_8);
      String[] segments = payload.split("\\|", -1);
      if (segments.length != SEGMENTS) {
        throw new InvalidSessionCursorException("游标段数非法");
      }
      if (!VERSION.equals(segments[SEGMENT_VERSION])) {
        throw new InvalidSessionCursorException("游标版本不支持");
      }
      long lastActiveMillis = Long.parseLong(segments[SEGMENT_LAST_ACTIVE]);
      String sessionId =
          new String(
              Base64.getUrlDecoder().decode(segments[SEGMENT_SESSION]), StandardCharsets.UTF_8);
      String expectedHash =
          filterHash(
              query == null ? SessionQuery.firstPage(SessionQuery.DEFAULT_LIMIT) : query,
              principal);
      boolean sameFilter =
          MessageDigest.isEqual(
              expectedHash.getBytes(StandardCharsets.UTF_8),
              segments[SEGMENT_HASH].getBytes(StandardCharsets.UTF_8));
      if (!sameFilter) {
        throw new InvalidSessionCursorException("游标筛选条件不匹配");
      }
      long issuedAtMillis = Long.parseLong(segments[SEGMENT_ISSUED]);
      Instant issuedAt = Instant.ofEpochMilli(issuedAtMillis);
      if (clock.instant().isAfter(issuedAt.plus(ttl))) {
        throw new InvalidSessionCursorException("游标已过期");
      }
      if (sessionId.isBlank()) {
        throw new InvalidSessionCursorException("游标锚点为空");
      }
      return new DecodedCursor(Instant.ofEpochMilli(lastActiveMillis), sessionId, issuedAt);
    } catch (InvalidSessionCursorException invalid) {
      throw invalid;
    } catch (RuntimeException malformed) {
      throw new InvalidSessionCursorException("游标格式非法", malformed);
    }
  }

  /** 计算筛选指纹：主体身份 + 关键词/Agent/状态/时间范围。 */
  static String filterHash(SessionQuery query, Principal principal) {
    SessionQuery filter = query.withoutCursor();
    StringBuilder input = new StringBuilder();
    input.append(principalKey(principal)).append('\0');
    input.append(norm(filter.profileName())).append('\0');
    input.append(norm(filter.status())).append('\0');
    input.append(norm(filter.keyword())).append('\0');
    input.append(norm(filter.activeAfter())).append('\0');
    input.append(norm(filter.activeBefore()));
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.toString().getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash).substring(0, HASH_LENGTH);
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("JVM 不支持 SHA-256", unavailable);
    }
  }

  private static String principalKey(Principal principal) {
    if (principal == null || !principal.isAuthenticated()) {
      return "ANON";
    }
    if (principal.isAdmin()) {
      return "ADMIN";
    }
    List<String> agents = new ArrayList<>(principal.allowedAgents());
    Collections.sort(agents);
    return "USER:" + principal.id() + ":" + String.join(",", agents);
  }

  private static String norm(String value) {
    return value == null ? "" : value;
  }

  private static String norm(Instant value) {
    return value == null ? "" : Long.toString(normalizeToMillis(value).toEpochMilli());
  }

  /**
   * 统一会话时间精度：游标载荷只保留毫秒，写入与锚点比较也必须使用同一精度。
   *
   * <p>PostgreSQL 的 {@code TIMESTAMPTZ} 默认保留微秒，而 SQLite 的整数时间戳天然是毫秒。若写入保留微秒、游标却截断到毫秒，
   * 翻页时锚点等值校验会误判失效；反之，若比较时又使用完整精度，也会出现同一精度窗口内的不同表示。此方法作为唯一归一入口。
   */
  public static Instant normalizeToMillis(Instant value) {
    return value == null ? null : value.truncatedTo(ChronoUnit.MILLIS);
  }

  /** 解码后的游标内容。 */
  public record DecodedCursor(Instant lastActiveAt, String sessionId, Instant issuedAt) {}
}
