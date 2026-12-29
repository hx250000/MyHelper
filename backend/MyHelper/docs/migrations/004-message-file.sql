-- MySQL 手动建表脚本。已有表请先用 SHOW CREATE TABLE 核对，不会回填历史消息。
-- 旧版 stored_file 若仍有非空 conversation_id，CREATE IF NOT EXISTS 和 Hibernate update
-- 都不会自动移除该列。备份后核对外键、索引名称，仅对旧版表按需单独执行以下语句。
-- 如果 Hibernate 已创建 idx_stored_file_user_created，请省略 ADD INDEX 一项。
-- ALTER TABLE stored_file
--     ADD INDEX idx_stored_file_user_created (user_id, created_at),
--     DROP FOREIGN KEY fk_stored_file_conversation,
--     DROP INDEX idx_stored_file_conversation_created,
--     DROP INDEX idx_stored_file_expires,
--     DROP COLUMN conversation_id,
--     DROP COLUMN expires_at;

CREATE TABLE IF NOT EXISTS stored_file (
    id BIGINT NOT NULL AUTO_INCREMENT,
    file_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(16) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(512) NOT NULL,
    file_type VARCHAR(20) NOT NULL,
    mime_type VARCHAR(128) NOT NULL,
    file_size BIGINT NOT NULL,
    source ENUM('GENERATED', 'UPLOAD') NOT NULL,
    status ENUM('DELETED', 'FAILED', 'PENDING', 'READY') NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_stored_file_file_id UNIQUE (file_id),
    CONSTRAINT uk_stored_file_storage_key UNIQUE (storage_key),
    INDEX idx_stored_file_user_created (user_id, created_at),
    CONSTRAINT ck_stored_file_size CHECK (file_size > 0),
    CONSTRAINT fk_stored_file_user FOREIGN KEY (user_id) REFERENCES `user` (id)
);

CREATE TABLE IF NOT EXISTS message_file (
    id BIGINT NOT NULL AUTO_INCREMENT,
    message_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    relation_type ENUM('INPUT', 'OUTPUT') NOT NULL,
    sort_order INT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_message_file_pair UNIQUE (message_id, file_id),
    CONSTRAINT uk_message_file_order UNIQUE (message_id, sort_order),
    CONSTRAINT ck_message_file_order CHECK (sort_order >= 1),
    CONSTRAINT fk_message_file_message FOREIGN KEY (message_id) REFERENCES message (id) ON DELETE CASCADE,
    CONSTRAINT fk_message_file_file FOREIGN KEY (file_id) REFERENCES stored_file (id)
);
