-- MySQL：已关闭 Hibernate 自动建表或由运维手动维护 schema 时执行。向量按需回填。
CREATE TABLE IF NOT EXISTS history_turn_embedding (
    assistant_message_id BIGINT NOT NULL,
    input_fingerprint VARCHAR(64) NOT NULL,
    embedding BLOB NOT NULL,
    PRIMARY KEY (assistant_message_id),
    CONSTRAINT fk_history_turn_embedding_reply FOREIGN KEY (assistant_message_id)
        REFERENCES message (id) ON DELETE CASCADE
);
