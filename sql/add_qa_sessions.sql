-- ============================================================
-- QA 会话持久化：新增 qa_sessions / qa_messages 两张表
-- 参照 assistant_sessions / assistant_messages 设计，但保持路由与表名隔离
-- ============================================================

-- QA 会话表（按用户 + 群组维度划分对话上下文）
CREATE TABLE IF NOT EXISTS qa_sessions (
    id              BIGSERIAL     PRIMARY KEY,
    user_id         BIGINT        NOT NULL,
    group_id        BIGINT        NOT NULL,
    title           VARCHAR(255)  NOT NULL DEFAULT '新的问答',
    status          VARCHAR(32)   NOT NULL DEFAULT 'ACTIVE',
    last_message_at TIMESTAMP,
    message_count   INT           NOT NULL DEFAULT 0,
    created_at      TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at      TIMESTAMP     NOT NULL DEFAULT now(),

    CONSTRAINT fk_qa_session_user  FOREIGN KEY (user_id)  REFERENCES users (id),
    CONSTRAINT fk_qa_session_group FOREIGN KEY (group_id) REFERENCES groups (id)
);

COMMENT ON TABLE  qa_sessions                IS '知识库问答会话';
COMMENT ON COLUMN qa_sessions.status         IS 'ACTIVE | ARCHIVED | DELETED';
COMMENT ON COLUMN qa_sessions.message_count  IS '冗余列，避免列表页 N+1 count';

-- 列表查询主索引（用户维度 + 状态 + 时间倒序）
CREATE INDEX IF NOT EXISTS idx_qa_sessions_user_status_time
    ON qa_sessions (user_id, status, last_message_at DESC);

-- QA 消息表（角色化存储，通过 record_id 关联 qa_records 复用完整引用/用量）
CREATE TABLE IF NOT EXISTS qa_messages (
    id         BIGSERIAL    PRIMARY KEY,
    session_id BIGINT       NOT NULL,
    role       VARCHAR(16)  NOT NULL,          -- USER | ASSISTANT
    content    TEXT         NOT NULL,
    record_id  BIGINT,                         -- 关联 qa_records.id，取完整引用/用量
    created_at TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT fk_qa_message_session FOREIGN KEY (session_id) REFERENCES qa_sessions (id)
);

COMMENT ON TABLE  qa_messages             IS '知识库问答消息';
COMMENT ON COLUMN qa_messages.role        IS 'USER | ASSISTANT';
COMMENT ON COLUMN qa_messages.record_id   IS '关联 qa_records.id，回看历史时取引用/用量';

-- 按会话 ID + 时间正序（拉取消息流）
CREATE INDEX IF NOT EXISTS idx_qa_messages_session_time
    ON qa_messages (session_id, created_at);

-- record_id 普通索引（不加 FK，避免 qa_records 物理删除时的级联问题）
CREATE INDEX IF NOT EXISTS idx_qa_messages_record
    ON qa_messages (record_id);
