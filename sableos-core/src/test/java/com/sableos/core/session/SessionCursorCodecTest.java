package com.sableos.core.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：游标编解码的往返、筛选指纹、主体隔离与过期语义。 */
class SessionCursorCodecTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Principal USER_A =
      new Principal("user-a", PrincipalType.USER, Set.of(), Set.of("agent-alpha"));
  private static final Principal USER_B =
      new Principal("user-b", PrincipalType.USER, Set.of(), Set.of("agent-beta"));

  private final SessionCursorCodec codec = new SessionCursorCodec(CLOCK, Duration.ofHours(1));

  @Test
  @DisplayName("同一筛选与主体可稳定往返，非法字符的会话标识也安全")
  void roundTripWithSpecialSessionId() {
    SessionQuery query = query("进度", "agent-alpha", "active");
    String token = codec.encode(query, USER_A, NOW.minusSeconds(5), "会话|/+= 空格:1");

    SessionCursorCodec.DecodedCursor decoded = codec.decode(token, query, USER_A);

    assertThat(decoded.sessionId()).isEqualTo("会话|/+= 空格:1");
    assertThat(decoded.lastActiveAt()).isEqualTo(NOW.minusSeconds(5));
    assertThat(token).doesNotContain("会话");
  }

  @Test
  @DisplayName("亚毫秒锚点按毫秒归一，重复编码结果稳定")
  void subMillisecondAnchorNormalizedToMillis() {
    SessionQuery query = query(null, null, null);
    Instant micros = Instant.parse("2026-01-01T00:00:05.123456789Z");

    String token = codec.encode(query, USER_A, micros, "cli:user-a:agent-alpha:micros");
    SessionCursorCodec.DecodedCursor decoded = codec.decode(token, query, USER_A);

    assertThat(decoded.lastActiveAt()).isEqualTo(micros.truncatedTo(ChronoUnit.MILLIS));
    assertThat(codec.encode(query, USER_A, decoded.lastActiveAt(), decoded.sessionId()))
        .isEqualTo(token);
  }

  @Test
  @DisplayName("换关键词或换主体重放旧游标立即失效")
  void filterOrPrincipalMismatchRejected() {
    SessionQuery query = query("进度", "agent-alpha", "active");
    String token = codec.encode(query, USER_A, NOW, "cli:user-a:agent-alpha:1");

    assertThatThrownBy(() -> codec.decode(token, query("部署", "agent-alpha", "active"), USER_A))
        .isInstanceOf(InvalidSessionCursorException.class);
    assertThatThrownBy(() -> codec.decode(token, query, USER_B))
        .isInstanceOf(InvalidSessionCursorException.class);
  }

  @Test
  @DisplayName("超过 TTL 的游标失效，且异常详情不携带原始游标")
  void expiredCursorRejected() {
    SessionQuery query = query(null, null, null);
    String token = codec.encode(query, USER_A, NOW, "cli:user-a:agent-alpha:1");
    SessionCursorCodec later =
        new SessionCursorCodec(
            Clock.fixed(NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), Duration.ofHours(1));

    assertThatThrownBy(() -> later.decode(token, query, USER_A))
        .isInstanceOf(InvalidSessionCursorException.class)
        .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain(token));
  }

  @Test
  @DisplayName("乱码、缺段与空游标统一按非法游标拒绝")
  void malformedCursorRejected() {
    SessionQuery query = query(null, null, null);
    for (String token : new String[] {"!!!", "abc", "", "  "}) {
      assertThatThrownBy(() -> codec.decode(token, query, USER_A))
          .isInstanceOf(InvalidSessionCursorException.class);
    }
  }

  private static SessionQuery query(String keyword, String profile, String status) {
    return new SessionQuery(keyword, profile, status, null, null, null, 20);
  }
}
