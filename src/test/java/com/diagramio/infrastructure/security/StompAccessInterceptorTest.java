package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.exception.ForbiddenException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

class StompAccessInterceptorTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final String PREFIX = "/topic/diagrams/";
    private static final UUID DIAGRAM = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final String BEARER = "Bearer token";
    private static final String SESSION = "s1";

    private final LiveSessionsTest.MutableClock clock = new LiveSessionsTest.MutableClock(T0);
    private final List<Message<?>> sent = new CopyOnWriteArrayList<>();
    private final MessageChannel outbound = (message, timeout) -> sent.add(message);
    private final CollaborationService collaboration = mock(CollaborationService.class);
    private final CallerAuthenticator authenticator = mock(CallerAuthenticator.class);
    private LiveSessions sessions;
    private StompAccessInterceptor interceptor;

    @BeforeEach
    void setUp() {
        sessions = new LiveSessions(collaboration, authenticator, () -> outbound, clock, Duration.ofSeconds(5), 0,
                new SimpleMeterRegistry());
        interceptor = new StompAccessInterceptor(PREFIX, authenticator, collaboration, sessions, clock, 2);
        when(authenticator.authenticate(null, null))
                .thenReturn(new CallerAuthenticator.Authenticated(Caller.anonymous(), null));
        when(authenticator.authenticate(BEARER, null))
                .thenReturn(new CallerAuthenticator.Authenticated(Caller.user(USER), T0.plusSeconds(60)));
        when(collaboration.subscriberAccess(any(), anyInt()))
                .thenReturn(Optional.of(new DiagramAccessInfo(DIAGRAM, USER, false, 1)));
    }

    private Message<?> frame(StompCommand command, Map<String, String> headers) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(SESSION);
        headers.forEach(accessor::setNativeHeader);
        if (headers.containsKey("id")) {
            accessor.setSubscriptionId(headers.get("id"));
        }
        if (headers.containsKey("destination")) {
            accessor.setDestination(headers.get("destination"));
        }
        if (headers.containsKey("receipt")) {
            accessor.setReceipt(headers.get("receipt"));
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private Message<?> send(StompCommand command, Map<String, String> headers) {
        return interceptor.preSend(frame(command, headers), outbound);
    }

    private Message<?> subscribe(String id, String destination) {
        return send(StompCommand.SUBSCRIBE, Map.of("id", id, "destination", destination, "receipt", "r-" + id));
    }

    private void connect() {
        assertThat(send(StompCommand.CONNECT, Map.of("Authorization", BEARER))).isNotNull();
    }

    /** Khung ERROR duy nhất đã gửi, với mã cho trước. */
    private StompHeaderAccessor onlyError(int status) {
        assertThat(sent).hasSize(1);
        StompHeaderAccessor error = StompHeaderAccessor.wrap(sent.get(0));
        assertThat(error.getCommand()).isEqualTo(StompCommand.ERROR);
        assertThat(error.getSessionId()).isEqualTo(SESSION);
        assertThat(error.getFirstNativeHeader(StompErrors.STATUS_HEADER)).isEqualTo(Integer.toString(status));
        return error;
    }

    @Test
    void connectWithoutAnIdentityIsDroppedWithA401() {
        assertThat(send(StompCommand.CONNECT, Map.of())).isNull();

        onlyError(401);
        assertThat(sessions.credentials(SESSION)).isEmpty();
    }

    @Test
    void connectAcceptsATokenOrALinkAndKeepsTheCredentials() {
        when(authenticator.authenticate(null, "link"))
                .thenReturn(new CallerAuthenticator.Authenticated(Caller.shareToken(DIAGRAM, ShareRole.VIEW), null));

        assertThat(send(StompCommand.STOMP, Map.of("x-share-token", "link"))).isNotNull();
        assertThat(sessions.credentials(SESSION)).hasValueSatisfying(c -> {
            assertThat(c.shareToken()).isEqualTo("link");
            assertThat(c.expiresAt()).isNull();
        });

        connect();
        assertThat(sessions.credentials(SESSION)).hasValueSatisfying(c -> {
            assertThat(c.authorization()).isEqualTo(BEARER);
            assertThat(c.expiresAt()).isEqualTo(T0.plusSeconds(60));
        });
        assertThat(sent).isEmpty();
    }

    @Test
    void subscribeChecksViewPermissionAndTracksTheSubscription() {
        connect();

        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNotNull();

        verify(collaboration).requireSubscriber(DIAGRAM, Caller.user(USER));
        assertThat(sessions.hasSubscription(SESSION, "a")).isTrue();
        assertThat(sent).isEmpty();
    }

    @Test
    void subscriptionIsTrackedBeforeTheCheckSoAConcurrentRevocationStillSeesIt() {
        connect();
        doAnswer(invocation -> {
            assertThat(sessions.hasSubscription(SESSION, "a")).isTrue();
            return null;
        }).when(collaboration).requireSubscriber(DIAGRAM, Caller.user(USER));

        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNotNull();
    }

    @Test
    void refusedSubscriptionIsDroppedUntrackedAndAnsweredWithItsReceipt() {
        connect();
        doThrow(new ForbiddenException("no")).when(collaboration).requireSubscriber(any(), any());

        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNull();

        assertThat(onlyError(403).getReceiptId()).isEqualTo("r-a");
        assertThat(sessions.hasSubscription(SESSION, "a")).isFalse();
        assertThat(sessions.credentials(SESSION)).isEmpty();
    }

    @Test
    void subscriptionThatCannotBeCheckedIsRefusedWith503() {
        connect();
        doThrow(new IllegalStateException("db down")).when(collaboration).requireSubscriber(any(), any());

        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNull();

        onlyError(503);
        assertThat(sessions.hasSubscription(SESSION, "a")).isFalse();
    }

    @Test
    void onlyDiagramTopicsCanBeSubscribed() {
        for (String destination : List.of("/topic/other", PREFIX + "not-a-uuid", PREFIX + DIAGRAM + "/x",
                "/queue/diagrams/" + DIAGRAM)) {
            sent.clear();
            connect();
            assertThat(subscribe("a", destination)).as(destination).isNull();
            onlyError(400);
        }
        verify(collaboration, never()).requireSubscriber(any(), any());
    }

    @Test
    void subscribeNeedsAConnectedSessionWithAValidToken() {
        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNull();
        onlyError(401);

        sent.clear();
        connect();
        clock.advance(Duration.ofSeconds(60));
        assertThat(subscribe("b", PREFIX + DIAGRAM)).isNull();
        onlyError(401);
    }

    @Test
    void subscriptionsPerSessionAreLimitedAndIdsAreUnique() {
        connect();
        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNotNull();
        assertThat(subscribe("a", PREFIX + UUID.randomUUID())).isNull();
        onlyError(400);

        sent.clear();
        connect();
        assertThat(subscribe("a", PREFIX + DIAGRAM)).isNotNull();
        assertThat(subscribe("b", PREFIX + DIAGRAM)).isNotNull();
        assertThat(subscribe("c", PREFIX + DIAGRAM)).isNull();
        onlyError(400);
    }

    @Test
    void clientsCannotSend() {
        connect();

        assertThat(send(StompCommand.SEND, Map.of("destination", PREFIX + DIAGRAM))).isNull();

        assertThat(onlyError(400).getMessage()).contains("PATCH");
    }

    @Test
    void unsubscribeAndDisconnectUpdateTheRegistry() {
        connect();
        subscribe("a", PREFIX + DIAGRAM);

        assertThat(send(StompCommand.UNSUBSCRIBE, Map.of("id", "a"))).isNotNull();
        assertThat(sessions.hasSubscription(SESSION, "a")).isFalse();

        assertThat(send(StompCommand.DISCONNECT, Map.of())).isNotNull();
        assertThat(sessions.credentials(SESSION)).isEmpty();
        verify(collaboration, never()).subscriberAccess(eq(DIAGRAM), anyInt());
    }
}
