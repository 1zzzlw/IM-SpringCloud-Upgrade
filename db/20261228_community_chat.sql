-- 已有数据库升级时执行一次，新建数据库使用完整初始化脚本。
ALTER TABLE moments
    ADD COLUMN accepted_comment_id BIGINT NULL,
  ADD COLUMN linked_group_id VARCHAR(64) COLLATE utf8mb4_unicode_ci NULL;

ALTER TABLE message
    ADD INDEX idx_message_quote (conversation_id, quote_msg_id, id);

CREATE TABLE moment_group_join_request
(
    group_id     VARCHAR(64) COLLATE utf8mb4_unicode_ci NOT NULL,
    applicant_id BIGINT                                 NOT NULL,
    moment_id    BIGINT UNSIGNED NOT NULL,
    status       VARCHAR(16)                            NOT NULL DEFAULT 'pending',
    requested_at DATETIME                               NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, applicant_id),
    INDEX        idx_group_requests (group_id, status, requested_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE message_file_version
(
    message_id     BIGINT       NOT NULL,
    version_number INT          NOT NULL,
    file_id        VARCHAR(64)  NOT NULL,
    file_name      VARCHAR(255) NOT NULL,
    file_size      BIGINT       NOT NULL,
    remote_url     VARCHAR(512) NOT NULL,
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (message_id, version_number),
    UNIQUE KEY uk_message_version_file (message_id, file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
