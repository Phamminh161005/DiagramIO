package com.diagramio.infrastructure.security;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.domain.exception.DomainException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.UnauthorizedException;
import java.time.Clock;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;

/**
 * Xác thực và phân quyền cho STOMP qua WebSocket (B8, ADR-0010), trên kênh nhận từ client. Như filter bảo mật của
 * HTTP, việc này làm một lần ở đây, không lặp lại ở nơi xử lý:
 *
 * <ul>
 *   <li>CONNECT: header {@code Authorization: Bearer <JWT>} và/hoặc {@code X-Share-Token}, kiểm bằng
 *       {@link CallerAuthenticator} (cùng chỗ với filter HTTP). Phải có tài khoản hoặc link hợp lệ: khách vô danh
 *       không giữ được kết nối mở (401). Trình duyệt không đặt được header cho bước bắt tay WebSocket, nên thông tin
 *       xác thực đi trong khung CONNECT.</li>
 *   <li>SUBSCRIBE: chỉ {@code /topic/diagrams/{id}}, cần quyền xem sơ đồ, kiểm lại từ đầu (link có thể vừa bị thu hồi
 *       sau CONNECT). Mỗi phiên theo dõi tối đa {@code maxSubscriptions} sơ đồ.</li>
 *   <li>SEND: bị từ chối. Client sửa sơ đồ bằng {@code PATCH /api/v1/diagrams/{id}/content}; nếu không chặn, client
 *       gửi được tin giả vào topic của sơ đồ người khác.</li>
 * </ul>
 * Khung bị từ chối không tới broker: phiên nhận khung ERROR (header {@code status} như mã HTTP) và kết nối bị đóng
 * ({@link LiveSessions#reject}).
 */
public final class StompAccessInterceptor implements ChannelInterceptor {

    public static final String SHARE_TOKEN_HEADER = ShareTokenAuthenticationFilter.HEADER;

    private static final Logger log = LoggerFactory.getLogger(StompAccessInterceptor.class);

    private final Pattern diagramTopic;
    private final CallerAuthenticator authenticator;
    private final CollaborationService collaboration;
    private final LiveSessions sessions;
    private final Clock clock;
    private final int maxSubscriptions;

    /** @param topicPrefix tiền tố topic của một sơ đồ, ví dụ {@code /topic/diagrams/} */
    public StompAccessInterceptor(String topicPrefix, CallerAuthenticator authenticator,
                                  CollaborationService collaboration, LiveSessions sessions, Clock clock,
                                  int maxSubscriptions) {
        this.diagramTopic = Pattern.compile("^" + Pattern.quote(topicPrefix)
                + "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$");
        this.authenticator = authenticator;
        this.collaboration = collaboration;
        this.sessions = sessions;
        this.clock = clock;
        this.maxSubscriptions = maxSubscriptions;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        StompCommand command = accessor == null ? null : accessor.getCommand();
        if (command == null) {
            return message;
        }
        String sessionId = accessor.getSessionId();
        try {
            switch (command) {
                case CONNECT, STOMP -> connect(sessionId, accessor);
                case SUBSCRIBE -> subscribe(sessionId, accessor);
                case UNSUBSCRIBE -> sessions.unsubscribed(sessionId, accessor.getSubscriptionId());
                case DISCONNECT -> sessions.disconnected(sessionId);
                case SEND -> throw new InvalidInputException(
                        "Clients cannot send messages, edit with PATCH /api/v1/diagrams/{id}/content");
                default -> {
                    // ACK, NACK, giao dịch STOMP: không dùng, không có tác dụng
                }
            }
        } catch (DomainException e) {
            // Bỏ khung (không tới broker) và trả ERROR; xem LiveSessions.reject vì sao không ném lỗi ra
            sessions.reject(sessionId, StompErrors.status(e), e.getMessage(), accessor.getReceipt());
            return null;
        } catch (RuntimeException e) {
            // Không kiểm tra được (CSDL lỗi khi tra quyền hay link): không bao giờ cho qua
            log.warn("Không kiểm tra được khung {} của phiên {}: {}", command, sessionId, e.toString());
            sessions.reject(sessionId, 503, "The frame could not be checked, reconnect later",
                    accessor.getReceipt());
            return null;
        }
        return message;
    }

    private void connect(String sessionId, StompHeaderAccessor accessor) {
        String authorization = header(accessor, HttpHeaders.AUTHORIZATION);
        String shareToken = header(accessor, SHARE_TOKEN_HEADER);
        CallerAuthenticator.Authenticated authenticated = authenticator.authenticate(authorization, shareToken);
        Caller caller = authenticated.caller();
        if (caller.userId() == null && caller.sharedDiagramId() == null) {
            throw new UnauthorizedException("Authentication required: send Authorization: Bearer <token> or "
                    + SHARE_TOKEN_HEADER + " in the CONNECT frame");
        }
        sessions.connected(sessionId, new LiveSessions.Credentials(authorization, shareToken,
                authenticated.expiresAt()));
    }

    private void subscribe(String sessionId, StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        Matcher matcher = destination == null ? null : diagramTopic.matcher(destination);
        if (matcher == null || !matcher.matches()) {
            throw new InvalidInputException("Only /topic/diagrams/{id} can be subscribed");
        }
        if (accessor.getSubscriptionId() == null) {
            throw new InvalidInputException("SUBSCRIBE requires an id header");
        }
        if (sessions.hasSubscription(sessionId, accessor.getSubscriptionId())) {
            throw new InvalidInputException("Subscription id " + accessor.getSubscriptionId() + " is already in use");
        }
        LiveSessions.Credentials credentials = sessions.credentials(sessionId)
                .orElseThrow(() -> new UnauthorizedException("Authentication required"));
        if (credentials.expiresAt() != null && !clock.instant().isBefore(credentials.expiresAt())) {
            throw new UnauthorizedException("Access token expired");
        }
        if (sessions.subscriptionCount(sessionId) >= maxSubscriptions) {
            throw new InvalidInputException("A connection may follow at most " + maxSubscriptions + " diagrams");
        }
        UUID diagramId = UUID.fromString(matcher.group(1));
        // Ghi nhận TRƯỚC khi kiểm tra: một sự kiện "quyền đã đổi" tới trong lúc kiểm tra (thu hồi vừa commit) vẫn thấy
        // phiên này và kiểm tra lại nó. Ghi nhận sau thì sự kiện đó lỡ phiên, phiên giữ quyền cũ tới lần kiểm tra kế.
        String subscriptionId = accessor.getSubscriptionId();
        sessions.subscribed(sessionId, subscriptionId, diagramId);
        try {
            Caller caller = authenticator.authenticate(credentials.authorization(), credentials.shareToken()).caller();
            collaboration.requireSubscriber(diagramId, caller);
        } catch (RuntimeException e) {
            sessions.unsubscribed(sessionId, subscriptionId);
            throw e;
        }
    }

    /** Header của khung STOMP (tên phân biệt hoa thường theo đặc tả; nhận cả dạng chữ thường). */
    private static String header(StompHeaderAccessor accessor, String name) {
        String value = accessor.getFirstNativeHeader(name);
        return value != null ? value : accessor.getFirstNativeHeader(name.toLowerCase());
    }
}
