package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.session.SessionCursorCodec;
import com.sableos.core.session.SessionPage;
import com.sableos.core.session.SessionQuery;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

/** 026：游标毫秒精度与 PostgreSQL 微秒残留下的锚点校验 / Keyset 边界。 */
class JpaSessionSearchPrecisionTest {

  private static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Principal USER_A =
      new Principal("user-a", PrincipalType.USER, Set.of(), Set.of());

  @Test
  @DisplayName("锚点含微秒时按毫秒校验，并用锚点完整时间作为 Keyset 边界")
  void microsecondAnchorAcceptedAndUsedAsExactKeysetBound() {
    SessionRepository repository = mock(SessionRepository.class);
    SessionCursorCodec codec = new SessionCursorCodec(CLOCK, Duration.ofHours(1));
    JpaSessionManager manager = new JpaSessionManager(repository, codec);

    Instant anchorTime = NOW.minusSeconds(10).plusNanos(123_456_000L);
    SessionEntity anchor = row("same-ms-b", anchorTime);
    when(repository.findById(anchor.getSessionId())).thenReturn(Optional.of(anchor));
    when(repository.search(
            any(),
            anyBoolean(),
            anySet(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            anyBoolean(),
            any(),
            any(),
            any(Pageable.class)))
        .thenReturn(List.of());

    SessionQuery query = new SessionQuery(null, null, null, null, null, null, 2);
    String token = codec.encode(query, USER_A, anchorTime, anchor.getSessionId());
    SessionPage page = manager.search(query.withCursor(token), USER_A);

    assertThat(page.items()).isEmpty();
    ArgumentCaptor<Instant> keysetBound = ArgumentCaptor.forClass(Instant.class);
    verify(repository)
        .search(
            eq("user-a"),
            eq(false),
            anySet(),
            eq("preflight"),
            eq("eval"),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            eq(true),
            keysetBound.capture(),
            eq(anchor.getSessionId()),
            any(Pageable.class));
    assertThat(keysetBound.getValue())
        .isEqualTo(anchorTime)
        .isNotEqualTo(SessionCursorCodec.normalizeToMillis(anchorTime));
  }

  private static SessionEntity row(String id, Instant lastActiveAt) {
    SessionEntity entity = new SessionEntity();
    entity.setSessionId(id);
    entity.setProfileName("agent-alpha");
    entity.setChannel("cli");
    entity.setUserId("user-a");
    entity.setMessagesJson("[]");
    entity.setStatus("active");
    entity.setCreatedAt(lastActiveAt);
    entity.setLastActiveAt(lastActiveAt);
    entity.setVisibility("unprotected");
    return entity;
  }
}
