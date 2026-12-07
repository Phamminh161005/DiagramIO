-- B7 (ADR-0009): nội dung phiên bản được lưu một lần cho mỗi nội dung khác nhau của một sơ đồ. Phiên bản chỉ còn trỏ
-- tới nội dung bằng hash, nên bản sao lưu tự động khi khôi phục (thường trùng hệt một snapshot đã có) hay một snapshot
-- không có gì thay đổi chỉ tốn một dòng nhỏ, không thêm một bản sao của data.
--
-- Phạm vi khử trùng lặp là từng sơ đồ (khóa chính diagram_id, hash), không dùng chung giữa các sơ đồ:
--   * xóa sơ đồ xóa luôn nội dung của nó (cascade), không cần job dọn nội dung mồ côi: phiên bản không bao giờ bị xóa
--     riêng lẻ (snapshot bất biến), nên một nội dung chỉ hết phiên bản trỏ tới khi cả sơ đồ bị xóa;
--   * người này không đo được (qua thời gian snapshot) sơ đồ của người khác có chứa một nội dung nào đó hay không.

CREATE TABLE diagram_contents (
    diagram_id UUID NOT NULL REFERENCES diagrams(id) ON DELETE CASCADE,
    hash BYTEA NOT NULL CHECK (octet_length(hash) = 32),
    data JSONB NOT NULL,
    PRIMARY KEY (diagram_id, hash)
);

-- SHA-256 của nội dung hiện tại, do app tính khi ghi (từ chuỗi JSON nó gửi xuống), để snapshot không phải tính hash
-- trong CSDL (đổi jsonb ra text rồi băm tốn khoảng 15-20 ms mỗi MB). NULL với dữ liệu ghi trước B7: snapshot tính hash
-- từ dạng text của jsonb. Hai cách tính có thể cho hai hash khác nhau cho cùng một nội dung (chỉ lưu thừa một bản),
-- nhưng cùng một hash luôn là cùng một nội dung.
ALTER TABLE diagrams ADD COLUMN content_hash BYTEA CHECK (octet_length(content_hash) = 32);

-- Chuyển các phiên bản đã có: hash dạng text của jsonb (đã chuẩn hóa: khóa sắp xếp, khoảng trắng cố định, nên cùng
-- nội dung thì cùng hash), mỗi nội dung khác nhau của một sơ đồ chép một lần (giá trị đã nén được chép nguyên, không
-- nén lại)
ALTER TABLE diagram_versions ADD COLUMN content_hash BYTEA;
UPDATE diagram_versions SET content_hash = sha256(convert_to(data::text, 'UTF8'));
INSERT INTO diagram_contents (diagram_id, hash, data)
SELECT diagram_id, content_hash, data FROM diagram_versions
ON CONFLICT (diagram_id, hash) DO NOTHING;

ALTER TABLE diagram_versions ALTER COLUMN content_hash SET NOT NULL;
ALTER TABLE diagram_versions DROP COLUMN data;
-- NO ACTION (kiểm tra cuối câu lệnh) chứ không RESTRICT: xóa sơ đồ cascade sang cả hai bảng trong cùng một câu lệnh,
-- thứ tự nào cũng được
ALTER TABLE diagram_versions ADD CONSTRAINT diagram_versions_content_fkey
    FOREIGN KEY (diagram_id, content_hash) REFERENCES diagram_contents (diagram_id, hash);

-- DROP COLUMN chỉ đánh dấu cột đã bỏ, dữ liệu cũ (kể cả phần TOAST) vẫn chiếm chỗ tới khi bảng được viết lại. CLUSTER
-- viết lại bảng (cột đã bỏ thành NULL) theo thứ tự lịch sử của từng sơ đồ; chạy được trong transaction của Flyway
CLUSTER diagram_versions USING diagram_versions_diagram_id_version_number_key;
