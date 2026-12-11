-- MySQL：仅在手动维护 schema 且该列尚不存在时执行。已有消息不回填。
ALTER TABLE message ADD COLUMN reference_sources JSON NULL;
