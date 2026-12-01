package com.diagramio.domain.auth;

import java.time.Instant;
import java.util.UUID;

/**
 * Refresh token đã lưu. Chỉ giữ bản băm SHA-256 (tokenHash), không giữ token gốc.
 *
 * <p>{@code familyId}: mọi token sinh ra từ một lần đăng nhập (qua các lần refresh nối tiếp) thuộc cùng một họ. Một
 * token đã thu hồi mà bị gửi lại nghĩa là token đã lộ, nên cả họ bị thu hồi (B5, ADR-0007).
 */
public record RefreshToken(UUID id, UUID userId, String tokenHash, UUID familyId, Instant expiresAt,
                           boolean revoked) {

    /** Còn dùng được: chưa bị thu hồi và chưa hết hạn. */
    public boolean isUsable(Instant now) {
        return !revoked && now.isBefore(expiresAt);
    }

    public RefreshToken revoke() {
        return new RefreshToken(id, userId, tokenHash, familyId, expiresAt, true);
    }
}
