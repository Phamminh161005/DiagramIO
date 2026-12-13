package com.diagramio.domain.share;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEventPublisher;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.exception.NotFoundException;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Tầng nghiệp vụ xử lý Chia sẻ & Phân quyền sơ đồ.
 * Thuần Java (Plain Java), không dùng bất kỳ annotation nào của Spring hay JPA.
 * Quản lý liên kết chỉ dành cho chủ sở hữu (Permission.MANAGE qua DiagramAccess); kiểm tra quyền chỉ đọc
 * chủ và trạng thái của sơ đồ, không đọc data.
 */
public class ShareService {

    /** Số lần sinh lại token khi trùng; với 24 byte ngẫu nhiên, lần thứ hai đã gần như không thể trùng. */
    private static final int TOKEN_ATTEMPTS = 3;

    private final DiagramShareRepository shareRepository;
    private final DiagramRepository diagramRepository;
    private final DiagramAccess access;
    private final DiagramEventPublisher events;
    private final SecureRandom secureRandom = new SecureRandom();

    public ShareService(DiagramShareRepository shareRepository, DiagramRepository diagramRepository) {
        this(shareRepository, diagramRepository, DiagramEventPublisher.NONE);
    }

    /**
     * @param events sự kiện "quyền đã đổi" sau khi đổi vai trò hay thu hồi link (B8): mọi instance kiểm tra lại ngay
     *               các phiên WebSocket đang theo dõi sơ đồ
     */
    public ShareService(DiagramShareRepository shareRepository, DiagramRepository diagramRepository,
                        DiagramEventPublisher events) {
        this.shareRepository = Objects.requireNonNull(shareRepository, "shareRepository must not be null");
        this.diagramRepository = Objects.requireNonNull(diagramRepository, "diagramRepository must not be null");
        this.access = new DiagramAccess(diagramRepository);
        this.events = Objects.requireNonNull(events, "events must not be null");
    }

    /**
     * Lấy danh sách liên kết chia sẻ của sơ đồ. Chỉ chủ sở hữu mới có quyền xem.
     */
    public List<DiagramShare> getShares(UUID diagramId, Caller caller) {
        access.require(diagramId, caller, Permission.MANAGE);
        return shareRepository.findByDiagramId(diagramId);
    }

    /**
     * Tạo liên kết chia sẻ mới (role: view hoặc edit). Chỉ chủ sở hữu mới có quyền tạo.
     * Token không được kiểm tra trùng trước: ràng buộc UNIQUE của CSDL bắt trường hợp trùng và token được sinh lại.
     */
    public DiagramShare createShare(UUID diagramId, ShareRole role, Caller caller) {
        access.require(diagramId, caller, Permission.MANAGE);
        for (int attempt = 1; ; attempt++) {
            try {
                return shareRepository.insert(new DiagramShare(UUID.randomUUID(), diagramId, generateToken(), role,
                        Instant.now()));
            } catch (ShareTokenTakenException e) {
                if (attempt >= TOKEN_ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    /**
     * Thay đổi mức độ quyền chia sẻ (view <-> edit). Chỉ chủ sở hữu mới có quyền đổi.
     * Dùng một câu UPDATE có điều kiện thay vì đọc-sửa-lưu: nếu link vừa bị thu hồi ở request khác
     * thì trả 404, không tạo lại link đã thu hồi.
     */
    public DiagramShare updateShareRole(UUID diagramId, UUID shareId, ShareRole newRole, Caller caller) {
        access.require(diagramId, caller, Permission.MANAGE);
        DiagramShare updated = shareRepository.updateRole(shareId, diagramId, newRole)
                .orElseThrow(() -> new NotFoundException("Share link not found"));
        events.publish(new DiagramEvent.AccessChanged(diagramId));
        return updated;
    }

    /**
     * Thu hồi liên kết chia sẻ. Chỉ chủ sở hữu mới có quyền thu hồi.
     */
    public void revokeShare(UUID diagramId, UUID shareId, Caller caller) {
        access.require(diagramId, caller, Permission.MANAGE);
        if (shareRepository.deleteByIdAndDiagramId(shareId, diagramId).isEmpty()) {
            throw new NotFoundException("Share link not found");
        }
        // Câu DELETE đã tự commit và token đã bị bỏ khỏi cache: phiên WebSocket dùng link này bị đóng ngay
        events.publish(new DiagramEvent.AccessChanged(diagramId));
    }

    /**
     * Truy xuất thông tin và cấu trúc sơ đồ thông qua mã chia sẻ (public).
     */
    public SharedDiagramView getDiagramByShareToken(String token) {
        if (token == null || token.isBlank()) {
            throw new NotFoundException("Share token is invalid");
        }

        DiagramShare share = shareRepository.findByShareToken(token.trim())
                .orElseThrow(() -> new NotFoundException("Share token does not exist or has been revoked"));

        Diagram diagram = diagramRepository.findById(share.getDiagramId())
                .orElseThrow(() -> new NotFoundException("Shared diagram no longer exists"));

        return new SharedDiagramView(
                diagram.getId(),
                diagram.getTitle(),
                diagram.getDiagramType(),
                diagram.getData(),
                share.getRole(),
                diagram.getVersion(),
                diagram.isPublic(),
                diagram.getCreatedAt(),
                diagram.getUpdatedAt()
        );
    }

    /**
     * Đổi token chia sẻ (header X-Share-Token) thành Caller có quyền trên đúng sơ đồ đó.
     * Token không tồn tại hoặc đã thu hồi (bị xóa) thì trả rỗng.
     */
    public Optional<Caller> resolveShareToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return shareRepository.findByShareToken(token.trim())
                .map(share -> Caller.shareToken(share.getDiagramId(), share.getRole()));
    }

    private String generateToken() {
        byte[] randomBytes = new byte[24]; // 24 bytes = 48 hex characters
        secureRandom.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }
}
