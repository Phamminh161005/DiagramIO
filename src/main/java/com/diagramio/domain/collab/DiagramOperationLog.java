package com.diagramio.domain.collab;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Nhật ký các lần PATCH của mỗi sơ đồ (bảng {@code diagram_ops}, B8): mỗi version do PATCH tạo ra một dòng, để client
 * hụt sự kiện bắt kịp bằng {@code ops?since=} thay vì tải lại cả sơ đồ. Chỉ giữ các lô gần nhất.
 *
 * <p>PUT và khôi phục không ghi gì vào đây: version của chúng không có dòng, nên ai hỏi qua chúng thấy chỗ hụt và tải lại
 * sơ đồ (410).
 */
public interface DiagramOperationLog {

    /**
     * Ghi lô thao tác đã tạo ra {@code version}, và xóa các lô cũ hơn {@code keep} version gần nhất của sơ đồ. Gọi
     * trong transaction đã ghi version đó.
     */
    void append(UUID diagramId, int version, OperationBatch ops, UUID actorId, String clientId, Instant createdAt,
                int keep);

    /**
     * Version hiện tại của sơ đồ (đọc từ CSDL, cùng snapshot với nhật ký) và các lô sau {@code since} theo thứ tự
     * version, dừng trước lô làm tổng số byte vượt {@code maxBytes}. Rỗng nếu không có sơ đồ.
     */
    Optional<History> findSince(UUID diagramId, int since, int maxBytes);

    /** Một lô đã ghi. */
    record Entry(int version, OperationBatch ops, UUID actorId, String clientId, Instant createdAt) {
    }

    /** Version hiện tại của sơ đồ và các lô đọc được sau mốc hỏi. */
    record History(int currentVersion, List<Entry> entries) {

        public History {
            entries = List.copyOf(entries);
        }
    }
}
