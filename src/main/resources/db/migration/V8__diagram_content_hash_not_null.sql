-- B7 (ADR-0009), sau phiên Kaggle b7: mọi sơ đồ có hash nội dung, snapshot không bao giờ phải băm trong CSDL.
--
-- V7 để content_hash NULL cho sơ đồ ghi trước B7 và để snapshot tự tính hash từ data::text. Phiên b7 cho thấy cái giá
-- của cách đó: giải nén, dựng lại text từ jsonb rồi băm tốn khoảng 13 ms mỗi MB, trong lúc giữ khóa dòng của sơ đồ, ở
-- mọi lần snapshot một sơ đồ chưa được ghi lại kể từ khi nâng cấp. Trên W3 (sơ đồ 0,5-1,5 MB) câu snapshot từ 1,8 ms
-- lên 7-9 ms trung bình, p95 lưu phiên bản +28%.
--
-- Hash tính đúng như V7 đã tính cho các phiên bản (dạng text chuẩn hóa của jsonb), nên nội dung hiện tại của một sơ
-- đồ trùng với một phiên bản đã chuyển ở V7 thì snapshot sau đó dùng lại nội dung đó, không lưu thêm.
--
-- UPDATE không đổi data: giá trị đã nằm ở TOAST được giữ nguyên (chỉ dòng chính được viết lại), không đổi version nên
-- cache sơ đồ (không chứa hash) vẫn đúng. Dòng cũ thành dòng chết tới khi autovacuum dọn.
UPDATE diagrams SET content_hash = sha256(convert_to(data::text, 'UTF8')) WHERE content_hash IS NULL;

-- Từ đây CSDL giữ quy tắc "không ghi data mà thiếu hash" (AGENTS.md): một lần ghi quên hash thì lỗi ngay, không lưu
-- thừa một bản hay làm snapshot chậm đi một cách lặng lẽ
ALTER TABLE diagrams ALTER COLUMN content_hash SET NOT NULL;
