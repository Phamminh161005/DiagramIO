package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.exception.ForbiddenException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;

class LiveSessionsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Duration RECHECK = Duration.ofSeconds(5);
    private static final UUID DIAGRAM = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final String BEARER = "Bearer token";
    private static final DiagramAccessInfo INFO = new DiagramAccessInfo(DIAGRAM, USER, false, 3);

    private final MutableClock clock = new MutableClock(T0);
    private final List<Message<?>> sent = new CopyOnWriteArrayList<>();
    private final MessageChannel outbound = (message, timeout) -> sent.add(message);
    private final CollaborationService collaboration = mock(CollaborationService.class);
    private final CallerAuthenticator authenticator = mock(CallerAuthenticator.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private LiveSessions sessions;

    @BeforeEach
    void setUp() {
        sessions = new LiveSessions(collaboration, authenticator, () -> outbound, clock, RECHECK, 0, registry);
        when(collaboration.subscriberAccess(eq(DIAGRAM), anyInt())).thenReturn(Optional.of(INFO));
        when(authenticator.authenticate(BEARER, null))
                .thenReturn(new CallerAuthenticator.Authenticated(Caller.user(USER), T0.plus(Duration.ofHours(1))));
    }

    private void follow(String sessionId, Instant expiresAt) {
        sessions.connected(sessionId, new LiveSessions.Credentials(BEARER, null, expiresAt));
        sessions.subscribed(sessionId, "sub-1", DIAGRAM);
    }

    private List<StompHeaderAccessor> errors() {
        return sent.stream().map(StompHeaderAccessor::wrap).filter(a -> a.getCommand() == StompCommand.ERROR).toList();
    }

    private static Message<byte[]> event(String sessionId) {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setSessionId(sessionId);
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    private double closed(String reason) {
        var counter = registry.find("diagramio.collab.sessions.closed").tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void operationEventsRecheckOnlySessionsWhoseLastCheckIsOlderThanTheInterval() {
        follow("s1", null);

        clock.advance(Duration.ofSeconds(4));
        sessions.onEvent(new OperationsApplied(DIAGRAM, 4, null, USER, null));
        verify(collaboration, never()).subscriberAccess(any(), anyInt());

        clock.advance(Duration.ofSeconds(1));
        sessions.onEvent(new OperationsApplied(DIAGRAM, 5, null, USER, null));
        verify(collaboration).subscriberAccess(DIAGRAM, 0);
        verify(collaboration).checkSubscriber(eq(INFO), eq(Caller.user(USER)));

        clock.advance(Duration.ofSeconds(4));
        sessions.onEvent(new OperationsApplied(DIAGRAM, 6, null, USER, null));
        verify(collaboration, times(1)).subscriberAccess(any(), anyInt());
        assertThat(errors()).isEmpty();
    }

    @Test
    void accessChangesAndReplacedContentRecheckEverySessionAtOnce() {
        follow("s1", null);

        sessions.onEvent(new AccessChanged(DIAGRAM));
        sessions.onEvent(new ContentReplaced(DIAGRAM, 7));

        verify(collaboration).subscriberAccess(DIAGRAM, 0);
        // Thông tin quyền không cũ hơn version của sự kiện (cache có thể chưa kịp)
        verify(collaboration).subscriberAccess(DIAGRAM, 7);
        verify(collaboration, times(2)).checkSubscriber(any(), any());
    }

    @Test
    void sessionThatLostAccessGetsAnErrorFrameAndNoMoreEvents() {
        follow("s1", null);
        follow("s2", null);
        doThrow(new ForbiddenException("no")).doNothing().when(collaboration).checkSubscriber(any(), any());

        sessions.onEvent(new AccessChanged(DIAGRAM));

        assertThat(errors()).hasSize(1);
        StompHeaderAccessor error = errors().get(0);
        String closedSession = error.getSessionId();
        String openSession = closedSession.equals("s1") ? "s2" : "s1";
        assertThat(error.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo("403");
        assertThat(error.getMessage()).contains("revoked").contains(DIAGRAM.toString());
        ChannelInterceptor guard = sessions.outboundGuard();
        assertThat(guard.preSend(event(closedSession), outbound)).isNull();
        assertThat(guard.preSend(event(openSession), outbound)).isNotNull();
        // Khung ERROR, RECEIPT cho phiên đã đóng vẫn đi
        assertThat(guard.preSend(sent.get(0), outbound)).isNotNull();
        assertThat(closed("revoked")).isEqualTo(1);

        // Phiên đã đóng không còn được kiểm tra hay đóng lại lần nữa
        sessions.onEvent(new AccessChanged(DIAGRAM));
        assertThat(errors()).hasSize(1);
        verify(collaboration, times(3)).checkSubscriber(any(), any());
    }

    @Test
    void whenAccessCannotBeReadTheDueSessionsAreClosedWith503() {
        follow("s1", null);
        when(collaboration.subscriberAccess(eq(DIAGRAM), anyInt())).thenThrow(new IllegalStateException("db down"));

        sessions.onEvent(new AccessChanged(DIAGRAM));

        assertThat(errors()).singleElement()
                .satisfies(e -> assertThat(e.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo("503"));
        assertThat(closed("error")).isEqualTo(1);
    }

    @Test
    void whenTheTokenCannotBeCheckedTheSessionIsClosedWith503() {
        follow("s1", null);
        when(authenticator.authenticate(BEARER, null)).thenThrow(new IllegalStateException("db down"));

        sessions.onEvent(new AccessChanged(DIAGRAM));

        assertThat(errors()).singleElement()
                .satisfies(e -> assertThat(e.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo("503"));
    }

    @Test
    void expiredAccessTokensCloseTheirSessions() {
        follow("s1", T0.plusSeconds(10));
        follow("s2", null);

        clock.advance(Duration.ofSeconds(9));
        sessions.closeExpired();
        assertThat(errors()).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        sessions.closeExpired();
        assertThat(errors()).singleElement().satisfies(e -> {
            assertThat(e.getSessionId()).isEqualTo("s1");
            assertThat(e.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo("401");
        });
        assertThat(sessions.credentials("s1")).isEmpty();
        assertThat(closed("expired")).isEqualTo(1);
    }

    @Test
    void forcedRecheckAlsoClosesExpiredSessions() {
        follow("s1", T0.plusSeconds(1));
        clock.advance(Duration.ofSeconds(2));

        sessions.onEvent(new AccessChanged(DIAGRAM));

        assertThat(errors()).singleElement()
                .satisfies(e -> assertThat(e.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo("401"));
        verify(collaboration, never()).checkSubscriber(any(), any());
    }

    @Test
    void deletedOrMissingDiagramsAreForgotten() {
        follow("s1", null);
        sessions.onEvent(new Deleted(DIAGRAM));
        sessions.onEvent(new AccessChanged(DIAGRAM));
        verify(collaboration, never()).subscriberAccess(any(), anyInt());

        sessions.subscribed("s1", "sub-2", DIAGRAM);
        when(collaboration.subscriberAccess(eq(DIAGRAM), anyInt())).thenReturn(Optional.empty());
        sessions.onEvent(new AccessChanged(DIAGRAM));
        sessions.onEvent(new AccessChanged(DIAGRAM));
        verify(collaboration, times(1)).subscriberAccess(any(), anyInt());
        assertThat(errors()).isEmpty();
        assertThat(sessions.subscriptionCount("s1")).isZero();
    }

    @Test
    void unsubscribingOrDisconnectingStopsTracking() {
        follow("s1", null);
        assertThat(sessions.hasSubscription("s1", "sub-1")).isTrue();

        sessions.unsubscribed("s1", "sub-1");
        sessions.onEvent(new AccessChanged(DIAGRAM));
        assertThat(sessions.hasSubscription("s1", "sub-1")).isFalse();

        sessions.subscribed("s1", "sub-2", DIAGRAM);
        sessions.disconnected("s1");
        sessions.onEvent(new AccessChanged(DIAGRAM));
        verify(collaboration, never()).subscriberAccess(any(), anyInt());
        assertThat(sessions.size()).isZero();
        assertThat(sessions.outboundGuard().preSend(event("s1"), outbound)).isNull();
    }

    @Test
    void rejectingAFrameSendsOneErrorWithTheReceiptAndClosesTheSession() {
        follow("s1", null);

        sessions.reject("s1", 400, "bad frame", "r-7");
        sessions.reject("s1", 400, "bad frame again", null);
        sessions.reject("unknown", 401, "who are you", null);

        assertThat(errors()).hasSize(2);
        StompHeaderAccessor first = errors().get(0);
        assertThat(first.getSessionId()).isEqualTo("s1");
        assertThat(first.getReceiptId()).isEqualTo("r-7");
        assertThat(first.getMessage()).isEqualTo("bad frame");
        assertThat(errors().get(1).getSessionId()).isEqualTo("unknown");
        assertThat(sessions.outboundGuard().preSend(event("s1"), outbound)).isNull();
        assertThat(sessions.credentials("s1")).isEmpty();
        assertThat(closed("rejected")).isEqualTo(2);
    }

    @Test
    void sweeperRunsOnlyBetweenStartAndStop() {
        assertThat(sessions.isRunning()).isFalse();
        sessions.start();
        assertThat(sessions.isRunning()).isTrue();
        sessions.stop();
        assertThat(sessions.isRunning()).isFalse();
        assertThat(registry.find("diagramio.collab.sessions").gauge()).isNotNull();
    }

    /** Đồng hồ test chỉnh được. */
    static final class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
