-- B6 (ADR-0008): hàng đợi xuất sơ đồ trên PostgreSQL. Tạo job chép tên, loại, version và nội dung hiện tại của sơ đồ
-- ngay trong CSDL (INSERT ... SELECT), nên file xuất ra đúng nội dung lúc yêu cầu và không có lỗi ghi kép giữa dữ liệu
-- và hàng đợi. Worker lấy việc bằng FOR UPDATE SKIP LOCKED; job đang vẽ mà quá locked_until (worker chết) thì được
-- lấy lại; attempts vừa đếm số lần thử vừa chặn kết quả của worker đã mất việc. File nằm trong cột result tới khi job
-- bị dọn (mặc định sau 24 giờ).

CREATE TABLE export_jobs (
    id UUID PRIMARY KEY,
    diagram_id UUID NOT NULL REFERENCES diagrams(id) ON DELETE CASCADE,
    diagram_version INT NOT NULL,
    title VARCHAR(255) NOT NULL,
    diagram_type VARCHAR(20) NOT NULL,
    requested_by UUID REFERENCES users(id) ON DELETE SET NULL, -- NULL nếu người yêu cầu chỉ cầm link
    format VARCHAR(10) NOT NULL CHECK (format IN ('svg', 'png', 'pdf', 'json')),
    status VARCHAR(10) NOT NULL CHECK (status IN ('queued', 'running', 'done', 'failed')),
    attempts INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMP WITH TIME ZONE,
    source_data JSONB NOT NULL,
    result BYTEA,
    error VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE
);

-- Lấy việc: job chưa xong theo thứ tự tạo (index một phần, nhỏ dù bảng có nhiều job đã xong)
CREATE INDEX idx_export_jobs_pending ON export_jobs (created_at) WHERE status IN ('queued', 'running');
-- Đếm job chưa xong của một người yêu cầu (giới hạn số job đang chờ)
CREATE INDEX idx_export_jobs_requester_pending ON export_jobs (requested_by) WHERE status IN ('queued', 'running');
-- Xóa sơ đồ xóa luôn các job của nó (khóa ngoại ON DELETE CASCADE cần index để không quét cả bảng)
CREATE INDEX idx_export_jobs_diagram ON export_jobs (diagram_id);
-- Dọn job cũ
CREATE INDEX idx_export_jobs_created ON export_jobs (created_at);

-- Đánh thức worker ngay khi có việc (LISTEN export_jobs); job tạo mới hay được trả về hàng đợi đều báo. Thông báo chỉ
-- được gửi khi transaction commit. Worker vẫn hỏi định kỳ, nên mất một thông báo chỉ làm chậm, không mất việc.
CREATE FUNCTION notify_export_job() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    PERFORM pg_notify('export_jobs', NEW.id::text);
    RETURN NEW;
END;
$$;

CREATE TRIGGER export_jobs_queued
    AFTER INSERT OR UPDATE OF status ON export_jobs
    FOR EACH ROW
    WHEN (NEW.status = 'queued')
EXECUTE FUNCTION notify_export_job();
