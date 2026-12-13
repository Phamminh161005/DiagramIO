package com.diagramio.config;

import com.diagramio.api.collab.DiagramEventBroadcaster;
import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.infrastructure.collab.DiagramEventBus;
import com.diagramio.infrastructure.security.CallerAuthenticator;
import com.diagramio.infrastructure.security.LiveSessions;
import com.diagramio.infrastructure.security.StompAccessInterceptor;
import com.diagramio.infrastructure.security.StompErrors;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

/**
 * WebSocket + STOMP cho cộng tác (B8, ADR-0010). Client nối {@code /api/v1/ws}, gửi thông tin xác thực trong khung
 * CONNECT, SUBSCRIBE {@code /topic/diagrams/{id}} và nhận sự kiện của sơ đồ. Client không gửi gì lên qua WebSocket:
 * sửa bằng {@code PATCH /api/v1/diagrams/{id}/content}.
 *
 * <p>Broker trong bộ nhớ của mỗi instance chỉ phục vụ các phiên nối vào instance đó; sự kiện đi giữa các instance qua
 * Redis ({@link DiagramEventBus}), không cần broker STOMP ngoài.
 *
 * <p>Thứ tự khi tắt (AGENTS.md): mọi bean của broker (handler WebSocket, broker, các executor, scheduler heartbeat)
 * dừng ở {@link #PHASE}, sau khi Spring Boot đã chờ xong các request HTTP đang chạy (một PATCH đang chạy vẫn gửi được
 * sự kiện) và trước khi Tomcat dừng. Khi dừng, handler gửi cho mọi phiên mã đóng 1001 (going away); cổng nghe đã đóng
 * từ trước ({@link ShutdownConfig}), nên client nối lại qua Nginx sang instance khác. Mặc định của Spring (phase 0)
 * sẽ dừng broker SAU Tomcat, các phiên bị cắt ngang không có mã đóng.
 *
 * <p>Tiến trình worker (profile worker) không có web server nên không có phần này.
 */
@Configuration
@ConditionalOnWebApplication
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    public static final String ENDPOINT = "/api/v1/ws";
    public static final String DIAGRAM_TOPIC_PREFIX = "/topic/diagrams/";
    /** Sau bước chờ request HTTP của Spring Boot (phase lớn hơn dừng trước), trước khi Tomcat dừng. */
    public static final int PHASE = WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE - 512;

    /** Khung từ client chỉ là CONNECT, SUBSCRIBE, UNSUBSCRIBE, DISCONNECT: nhỏ. */
    private static final int MAX_INBOUND_FRAME = 16 * 1024;

    private final CollaborationProperties properties;
    private final ObjectProvider<StompAccessInterceptor> accessInterceptor;
    private final ObjectProvider<LiveSessions> liveSessions;
    private final ObjectProvider<MessageChannel> outboundChannel;
    private TaskScheduler heartbeatScheduler;

    public WebSocketConfig(CollaborationProperties properties, ObjectProvider<StompAccessInterceptor> accessInterceptor,
                           ObjectProvider<LiveSessions> liveSessions,
                           @Qualifier("clientOutboundChannel") ObjectProvider<MessageChannel> outboundChannel) {
        this.properties = properties;
        this.accessInterceptor = accessInterceptor;
        this.liveSessions = liveSessions;
        this.outboundChannel = outboundChannel;
    }

    /** Scheduler của chính broker (cùng phase với broker), cho heartbeat STOMP. */
    @Autowired
    public void setHeartbeatScheduler(@Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler scheduler) {
        this.heartbeatScheduler = scheduler;
    }

    @Bean
    public LiveSessions liveSessions(CollaborationService collaborationService, CallerAuthenticator authenticator,
                                     Clock clock, MeterRegistry registry) {
        return new LiveSessions(collaborationService, authenticator, outboundChannel::getObject, clock,
                properties.recheckAfter(), PHASE, registry);
    }

    @Bean
    public StompAccessInterceptor stompAccessInterceptor(CallerAuthenticator authenticator,
                                                         CollaborationService collaborationService,
                                                         LiveSessions sessions, Clock clock) {
        return new StompAccessInterceptor(DIAGRAM_TOPIC_PREFIX, authenticator, collaborationService, sessions, clock,
                properties.maxSubscriptions());
    }

    /**
     * Sự kiện của bus tới các phiên: kiểm tra lại quyền trước ({@link LiveSessions}), rồi mới gửi, trên cùng luồng giao
     * sự kiện.
     */
    @Bean
    public DiagramEventBroadcaster diagramEventBroadcaster(SimpMessageSendingOperations messaging,
                                                           LiveSessions sessions, DiagramEventBus bus) {
        DiagramEventBroadcaster broadcaster = new DiagramEventBroadcaster(messaging, DIAGRAM_TOPIC_PREFIX);
        bus.addListener(sessions);
        bus.addListener(broadcaster);
        return broadcaster;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint(ENDPOINT).setAllowedOriginPatterns(properties.allowedOrigins().toArray(String[]::new));
        registry.setErrorHandler(new StompErrors());
        // Khung của một phiên tới broker theo đúng thứ tự gửi (kênh nhận chạy trên thread pool): không thì UNSUBSCRIBE
        // có thể tới broker trước SUBSCRIBE, đăng ký còn lại trong broker mà LiveSessions không còn theo dõi
        // (phiên đó nhận sự kiện mà không được kiểm tra lại quyền)
        registry.setPreserveReceiveOrder(true);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        long heartbeat = properties.heartbeat().toMillis();
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[] {heartbeat, heartbeat})
                .setTaskScheduler(heartbeatScheduler);
        // Sự kiện tới mỗi phiên theo đúng thứ tự version (kênh gửi chạy trên thread pool, mặc định không giữ thứ tự)
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(accessInterceptor.getObject(), new SubscriptionReceipts(outboundChannel));
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(liveSessions.getObject().outboundGuard());
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(MAX_INBOUND_FRAME);
    }

    @Override
    public Integer getPhase() {
        return PHASE;
    }

    /**
     * RECEIPT cho SUBSCRIBE có header {@code receipt}, gửi SAU khi broker đã ghi nhận đăng ký: client chờ nó rồi mới
     * bắt đầu sửa hay đo, không lỡ sự kiện nào ngay sau lúc đăng ký. Spring chỉ tự gửi RECEIPT cho DISCONNECT.
     */
    static final class SubscriptionReceipts implements ExecutorChannelInterceptor {

        private final ObjectProvider<MessageChannel> outbound;

        SubscriptionReceipts(ObjectProvider<MessageChannel> outbound) {
            this.outbound = outbound;
        }

        @Override
        public void afterMessageHandled(Message<?> message, MessageChannel channel, MessageHandler handler,
                                        Exception ex) {
            if (ex != null || !(handler instanceof SimpleBrokerMessageHandler)) {
                return;
            }
            StompHeaderAccessor subscribe = StompHeaderAccessor.wrap(message);
            if (subscribe.getCommand() != StompCommand.SUBSCRIBE || subscribe.getReceipt() == null) {
                return;
            }
            StompHeaderAccessor receipt = StompHeaderAccessor.create(StompCommand.RECEIPT);
            receipt.setReceiptId(subscribe.getReceipt());
            receipt.setSessionId(subscribe.getSessionId());
            receipt.setLeaveMutable(true);
            outbound.getObject().send(MessageBuilder.createMessage(new byte[0], receipt.getMessageHeaders()));
        }
    }
}
