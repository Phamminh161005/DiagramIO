-- B5 (ADR-0007): họ refresh token. Mọi token sinh ra từ một lần đăng nhập, qua các lần refresh nối tiếp, cùng một
-- family_id. Token đã thu hồi mà bị gửi lại thì cả họ bị thu hồi (phát hiện token bị đánh cắp, OAuth 2.0 Security BCP).

ALTER TABLE refresh_tokens ADD COLUMN family_id UUID;

-- Token có từ trước: mỗi token là một họ riêng (không biết token nào nối tiếp token nào)
UPDATE refresh_tokens SET family_id = id WHERE family_id IS NULL;

ALTER TABLE refresh_tokens ALTER COLUMN family_id SET NOT NULL;

-- Thu hồi cả họ chỉ đụng tới các token còn dùng được
CREATE INDEX idx_refresh_tokens_family_active ON refresh_tokens(family_id) WHERE NOT revoked;
