package com.diagramio.infrastructure.security;

import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.collab.DiagramEventListener;
import com.diagramio.domain.diagram.DiagramAccessInfo;
import com.diagramio.domain.exception.DomainException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;

/**
 * Các phiên STOMP đang mở trên instance này và sơ đồ mỗi phiên theo dõi (B8, ADR-0010). Giữ cho quyền của một phiên
 * WebSocket (mở hàng giờ) không cũ hơn quyền của một request HTTP:
 *
 * <ul>
 *   <li>trước khi giao một sự kiện thao tác, phiên đã kiểm tra quyền quá {@code recheckAfter} được kiểm tra lại;</li>
 *   <li>sự kiện "quyền đã đổi" (thu hồi, đổi vai trò link) và "nội dung bị thay" (PUT có thể đổi công khai sang riêng
 *       tư) kiểm tra lại NGAY mọi phiên theo dõi sơ đồ đó, với thông tin quyền không cũ hơn sự kiện;</li>
 *   <li>phiên mất quyền nhận một khung ERROR (Spring đóng kết nối ngay sau đó) và không nhận thêm sự kiện nào;</li>
 *   <li>access token hết hạn thì phiên bị đóng, client nối lại bằng token mới.</li>
 * </ul>
 *
 * <p>Kiểm tra lại chạy trên luồng giao sự kiện, TRƯỚC khi sự kiện được gửi cho các phiên (listener này đăng ký trước
 * listener gửi). Nếu Redis lỗi và một instance lỡ sự kiện "quyền đã đổi", phiên ở đó vẫn bị kiểm tra lại trước sự kiện
 * thao tác kế tiếp quá {@code recheckAfter}: thu hồi có hiệu lực chậm nhất chừng ấy.
 */
public final class LiveSessions implements DiagramEventListener, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LiveSessions.class);

    private final CollaborationService collaboration;
    private final CallerAuthenticator authenticator;
    /** Kênh gửi tới client của broker; lấy lúc cần vì broker được tạo sau bean này. */
    private final Supplier<MessageChannel> clientOutboundChannel;
    private final Clock clock;
    private final Duration recheckAfter;
    private final int phase;
    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Set<String>> byDiagram = new ConcurrentHashMap<>();
    private final MeterRegistry registry;
    private volatile ScheduledExecutorService sweeper;

    public LiveSessions(CollaborationService collaboration, CallerAuthenticator authenticator,
                        Supplier<MessageChannel> clientOutboundChannel, Clock clock, Duration recheckAfter, int phase,
                        MeterRegistry registry) {
        this.collaboration = collaboration;
        this.authenticator = authenticator;
        this.clientOutboundChannel = clientOutboundChannel;
        this.clock = clock;
        this.recheckAfter = recheckAfter;
        this.phase = phase;
        this.registry = registry;
        Gauge.builder("diagramio.collab.sessions", sessions, Map::size)
                .description("Phiên WebSocket đang mở trên instance này").register(registry);
    }

    /** Thông tin xác thực của phiên, gửi lúc CONNECT; dùng lại mỗi lần kiểm tra quyền. */
    record Credentials(String authorization, String shareToken, Instant expiresAt) {
    }

    private static final class Session {
        final String id;
        final Credentials credentials;
        /** subscription id -> sơ đồ */
        final ConcurrentMap<String, UUID> subscriptions = new ConcurrentHashMap<>();
        /** sơ đồ -> lúc phải kiểm tra lại quyền */
        final ConcurrentMap<UUID, Instant> checkedUntil = new ConcurrentHashMap<>();
        final AtomicBoolean closed = new AtomicBoolean();

        Session(String id, Credentials credentials) {
            this.id = id;
            this.credentials = credentials;
        }
    }

    void connected(String sessionId, Credentials credentials) {
        sessions.put(sessionId, new Session(sessionId, credentials));
    }

    /** Số phiên đang mở (test, số liệu). */
    int size() {
        return sessions.size();
    }

    /** Số sơ đồ phiên đang theo dõi (giới hạn mỗi phiên). */
    int subscriptionCount(String sessionId) {
        Session session = sessions.get(sessionId);
        return session == null ? 0 : session.subscriptions.size();
    }

    /** Phiên đang dùng subscription id này chưa (STOMP: id là duy nhất trong một kết nối). */
    boolean hasSubscription(String sessionId, String subscriptionId) {
        Session session = sessions.get(sessionId);
        return session != null && session.subscriptions.containsKey(subscriptionId);
    }

    Optional<Credentials> credentials(String sessionId) {
        Session session = sessions.get(sessionId);
        return session == null || session.closed.get() ? Optional.empty() : Optional.of(session.credentials);
    }

    void subscribed(String sessionId, String subscriptionId, UUID diagramId) {
        Session session = sessions.get(sessionId);
        if (session == null) {
            return;
        }
        session.subscriptions.put(subscriptionId, diagramId);
        session.checkedUntil.put(diagramId, clock.instant().plus(recheckAfter));
        byDiagram.computeIfAbsent(diagramId, id -> ConcurrentHashMap.newKeySet()).add(sessionId);
    }

    void unsubscribed(String sessionId, String subscriptionId) {
        Session session = sessions.get(sessionId);
        if (session == null) {
            return;
        }
        UUID diagramId = session.subscriptions.remove(subscriptionId);
        if (diagramId != null && !session.subscriptions.containsValue(diagramId)) {
            session.checkedUntil.remove(diagramId);
            untrack(diagramId, sessionId);
        }
    }

    void disconnected(String sessionId) {
        Session session = sessions.remove(sessionId);
        if (session != null) {
            session.closed.set(true);
            session.subscriptions.values().forEach(diagramId -> untrack(diagramId, sessionId));
        }
    }

    private void untrack(UUID diagramId, String sessionId) {
        byDiagram.computeIfPresent(diagramId, (id, ids) -> {
            ids.remove(sessionId);
            return ids.isEmpty() ? null : ids;
        });
    }

    @Override
    public void onEvent(DiagramEvent event) {
        Set<String> ids = byDiagram.get(event.diagramId());
        if (ids == null || ids.isEmpty()) {
            return;
        }
        switch (event) {
            case OperationsApplied applied -> recheck(applied.diagramId(), ids, false, 0);
            case ContentReplaced replaced -> recheck(replaced.diagramId(), ids, true, replaced.version());
            case AccessChanged changed -> recheck(changed.diagramId(), ids, true, 0);
            // Sự kiện xóa vẫn được giao (client biết mà đóng sơ đồ); sau đó không còn gì để theo dõi
            case Deleted deleted -> List.copyOf(ids).forEach(id -> forget(id, deleted.diagramId()));
        }
    }

    /**
     * Kiểm tra lại quyền xem của các phiên theo dõi {@code diagramId}: mọi phiên nếu {@code force}, không thì chỉ phiên
     * đã quá hạn kiểm tra. Thông tin quyền của sơ đồ đọc một lần cho cả lượt.
     */
    private void recheck(UUID diagramId, Set<String> ids, boolean force, int atLeastVersion) {
        Instant now = clock.instant();
        List<Session> due = new ArrayList<>();
        for (String id : ids) {
            Session session = sessions.get(id);
            if (session != null && !session.closed.get() && (force
                    || !now.isBefore(session.checkedUntil.getOrDefault(diagramId, Instant.MIN)))) {
                due.add(session);
            }
        }
        if (due.isEmpty()) {
            return;
        }
        Optional<DiagramAccessInfo> info;
        try {
            info = collaboration.subscriberAccess(diagramId, atLeastVersion);
        } catch (RuntimeException e) {
            // Không đọc được quyền (CSDL lỗi): không giao sự kiện cho phiên chưa kiểm tra lại được
            log.warn("Không kiểm tra lại được quyền theo dõi sơ đồ {}: {}", diagramId, e.toString());
            due.forEach(session -> close(session, 503, "Access could not be checked, reconnect later", "error"));
            return;
        }
        if (info.isEmpty()) {
            due.forEach(session -> forget(session.id, diagramId));
            return;
        }
        for (Session session : due) {
            Credentials credentials = session.credentials;
            if (expired(credentials, now)) {
                close(session, 401, "Access token expired", "expired");
                continue;
            }
            try {
                collaboration.checkSubscriber(info.get(),
                        authenticator.authenticate(credentials.authorization(), credentials.shareToken()).caller());
                session.checkedUntil.put(diagramId, now.plus(recheckAfter));
            } catch (DomainException e) {
                close(session, StompErrors.status(e), "Access to diagram " + diagramId + " was revoked", "revoked");
            } catch (RuntimeException e) {
                // Không kiểm được token (CSDL lỗi khi tra link): không bao giờ coi là còn quyền
                log.warn("Không kiểm tra lại được phiên {}: {}", session.id, e.toString());
                close(session, 503, "Access could not be checked, reconnect later", "error");
            }
        }
    }

    private void forget(String sessionId, UUID diagramId) {
        Session session = sessions.get(sessionId);
        if (session != null) {
            session.subscriptions.values().removeIf(diagramId::equals);
            session.checkedUntil.remove(diagramId);
        }
        untrack(diagramId, sessionId);
    }

    private static boolean expired(Credentials credentials, Instant now) {
        return credentials.expiresAt() != null && !now.isBefore(credentials.expiresAt());
    }

    /** Đóng các phiên có access token đã hết hạn (chạy mỗi giây, không đọc gì ngoài bộ nhớ). */
    void closeExpired() {
        Instant now = clock.instant();
        for (Session session : sessions.values()) {
            if (!session.closed.get() && expired(session.credentials, now)) {
                close(session, 401, "Access token expired", "expired");
            }
        }
    }

    /**
     * Từ chối một khung client gửi (CONNECT, SUBSCRIBE, SEND không hợp lệ hoặc không đủ quyền), thay cho ném lỗi trong
     * interceptor: khung của một phiên được xử lý theo thứ tự ({@code setPreserveReceiveOrder}), và khi đó Spring chỉ
     * ghi log lỗi ném ra từ interceptor, không gửi ERROR, không đóng kết nối. Gửi ERROR (kèm {@code receipt-id} nếu
     * khung có {@code receipt}); Spring đóng kết nối ngay sau đó.
     */
    void reject(String sessionId, int status, String message, String receiptId) {
        Session session = sessions.get(sessionId);
        if (session == null || markClosed(session)) {
            count("rejected");
            sendError(sessionId, status, message, receiptId);
        }
    }

    /**
     * Đóng phiên bằng khung ERROR: StompSubProtocolHandler gửi nó qua đúng hàng gửi của phiên rồi đóng kết nối. Từ lúc
     * này phiên không nhận thêm sự kiện nào ({@link #outboundGuard}).
     */
    private void close(Session session, int status, String message, String reason) {
        if (markClosed(session)) {
            count(reason);
            sendError(session.id, status, message, null);
        }
    }

    /** Đánh dấu phiên đã đóng và thôi theo dõi; false nếu đã đóng từ trước (chỉ một ERROR cho mỗi phiên). */
    private boolean markClosed(Session session) {
        if (!session.closed.compareAndSet(false, true)) {
            return false;
        }
        session.subscriptions.values().forEach(diagramId -> untrack(diagramId, session.id));
        return true;
    }

    private void count(String reason) {
        Counter.builder("diagramio.collab.sessions.closed").tag("reason", reason)
                .description("Phiên WebSocket bị server đóng").register(registry).increment();
    }

    private void sendError(String sessionId, int status, String message, String receiptId) {
        StompHeaderAccessor error = StompHeaderAccessor.create(StompCommand.ERROR);
        error.setSessionId(sessionId);
        error.setMessage(message);
        error.setNativeHeader(StompErrors.STATUS_HEADER, Integer.toString(status));
        if (receiptId != null) {
            error.setReceiptId(receiptId);
        }
        error.setLeaveMutable(true);
        try {
            clientOutboundChannel.get().send(MessageBuilder.createMessage(new byte[0], error.getMessageHeaders()));
        } catch (RuntimeException e) {
            log.debug("Không gửi được khung ERROR cho phiên {}: {}", sessionId, e.toString());
        }
    }

    /**
     * Interceptor của kênh gửi tới client: bỏ mọi khung MESSAGE gửi cho phiên đã bị đóng hay không còn được biết (khung
     * ERROR vẫn đi, để client biết lý do).
     */
    public ChannelInterceptor outboundGuard() {
        return new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                if (SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) != SimpMessageType.MESSAGE) {
                    return message;
                }
                String sessionId = SimpMessageHeaderAccessor.getSessionId(message.getHeaders());
                Session session = sessionId == null ? null : sessions.get(sessionId);
                return session == null || session.closed.get() ? null : message;
            }
        };
    }

    @Override
    public synchronized void start() {
        if (sweeper != null) {
            return;
        }
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "live-sessions-sweeper");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try {
                closeExpired();
            } catch (RuntimeException e) {
                log.warn("Lỗi khi đóng phiên WebSocket hết hạn", e);
            }
        }, 1, 1, TimeUnit.SECONDS);
        sweeper = executor;
    }

    @Override
    public synchronized void stop() {
        if (sweeper != null) {
            sweeper.shutdownNow();
            sweeper = null;
        }
    }

    @Override
    public boolean isRunning() {
        return sweeper != null;
    }

    @Override
    public int getPhase() {
        return phase;
    }
}
