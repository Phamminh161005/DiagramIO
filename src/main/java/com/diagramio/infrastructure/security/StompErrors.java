package com.diagramio.infrastructure.security;

import com.diagramio.domain.exception.DomainException;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.UnauthorizedException;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

/**
 * Khung ERROR của STOMP (B8) theo cùng quy ước với HTTP: header {@code message} là thông báo dành cho client, header
 * {@code status} là mã HTTP tương ứng (401 chưa xác thực, 403 không có quyền, 404 không có sơ đồ, 400 khung sai). Lỗi
 * khác không lộ chi tiết bên trong. Theo STOMP, sau khung ERROR kết nối bị đóng.
 *
 * <p>Khung bị {@link StompAccessInterceptor} từ chối thì nó tự gửi ERROR ({@link LiveSessions#reject}); handler này
 * nhận phần còn lại: khung không đọc được (sai cú pháp, vượt giới hạn kích thước) là 400.
 */
public final class StompErrors extends StompSubProtocolErrorHandler {

    public static final String STATUS_HEADER = "status";

    /** Mã HTTP tương ứng với lỗi nghiệp vụ. */
    static int status(DomainException e) {
        if (e instanceof UnauthorizedException) {
            return 401;
        }
        if (e instanceof ForbiddenException) {
            return 403;
        }
        if (e instanceof NotFoundException) {
            return 404;
        }
        if (e instanceof InvalidInputException) {
            return 400;
        }
        return 500;
    }

    @Override
    public Message<byte[]> handleClientMessageProcessingError(Message<byte[]> clientMessage, Throwable ex) {
        DomainException domain = domainCause(ex);
        StompHeaderAccessor error = StompHeaderAccessor.create(StompCommand.ERROR);
        if (domain != null) {
            error.setMessage(domain.getMessage());
            error.setNativeHeader(STATUS_HEADER, Integer.toString(status(domain)));
        } else if (clientMessage == null) {
            // Spring chỉ gọi với khung null khi không đọc được khung client gửi
            error.setMessage("The frame could not be parsed");
            error.setNativeHeader(STATUS_HEADER, "400");
        } else {
            error.setMessage("The frame could not be processed");
            error.setNativeHeader(STATUS_HEADER, "500");
        }
        StompHeaderAccessor client = clientMessage == null ? null
                : StompHeaderAccessor.wrap(clientMessage);
        if (client != null && client.getReceipt() != null) {
            error.setReceiptId(client.getReceipt());
        }
        error.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], error.getMessageHeaders());
    }

    private static DomainException domainCause(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof DomainException domain) {
                return domain;
            }
        }
        return null;
    }
}
