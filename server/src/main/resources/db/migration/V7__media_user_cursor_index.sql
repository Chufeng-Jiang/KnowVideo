-- Match owner-scoped ID cursor pagination without changing existing indexes.
SET @media_cursor_index_exists = (
    SELECT COUNT(1) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'media_files'
      AND index_name = 'idx_media_user_id'
);
SET @media_cursor_index_sql = IF(
    @media_cursor_index_exists = 0,
    'ALTER TABLE media_files ADD INDEX idx_media_user_id(user_id, id), ALGORITHM=INPLACE, LOCK=NONE',
    'SELECT 1'
);
PREPARE media_cursor_index_statement FROM @media_cursor_index_sql;
EXECUTE media_cursor_index_statement;
DEALLOCATE PREPARE media_cursor_index_statement;
