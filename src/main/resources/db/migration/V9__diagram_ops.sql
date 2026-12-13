-- B8 (ADR-0010): nhật ký thao tác của cộng tác theo thao tác. Mỗi lần PATCH /diagrams/{id}/content ghi một dòng cho
-- version nó tạo ra, trong cùng transaction với câu UPDATE sơ đồ, để client lỡ sự kiện bắt kịp bằng
-- GET /diagrams/{id}/ops?since= thay vì tải lại cả sơ đồ.
--
-- PUT và khôi phục phiên bản không ghi gì ở đây: version của chúng không có dòng, nên ai hỏi qua chúng thấy chỗ hụt và
-- tải lại sơ đồ (410). Lô cũ được xóa ngay khi ghi lô mới (giữ diagramio.collab.kept-batches lô gần nhất mỗi sơ đồ),
-- không cần job dọn.
--
-- ops là json, không phải jsonb: không bao giờ được truy vấn theo trường, chỉ ghi và đọc cả lô, nên giữ đúng chuỗi app
-- đã ghi (cùng chuỗi với sự kiện WebSocket) và bỏ được bước parse, chuẩn hóa của jsonb. ops_bytes (số byte UTF-8 của
-- ops) để đọc nhật ký dừng đúng lúc tổng vượt giới hạn mà không phải đọc ops ra.
CREATE TABLE diagram_ops (
    diagram_id UUID NOT NULL REFERENCES diagrams (id) ON DELETE CASCADE,
    version    INTEGER NOT NULL,
    ops        JSON NOT NULL,
    ops_bytes  INTEGER NOT NULL,
    actor_id   UUID REFERENCES users (id) ON DELETE SET NULL, -- NULL nếu người sửa không đăng nhập (link edit)
    client_id  VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (diagram_id, version)
);
