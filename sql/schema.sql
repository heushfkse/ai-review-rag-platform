-- 企业级研发知识库 + 智能代码审查平台
-- 手工建库：mysql -uroot -e "CREATE DATABASE IF NOT EXISTS aireview DEFAULT CHARSET utf8mb4"
-- 再执行：mysql -uroot aireview < sql/schema.sql
-- 应用启动时也会自动执行本脚本（CREATE TABLE IF NOT EXISTS，可重复执行）

CREATE TABLE IF NOT EXISTS tb_kb
(
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '知识库主键',
    name               VARCHAR(128) NOT NULL COMMENT '知识库名称',
    description        VARCHAR(512)          DEFAULT NULL COMMENT '描述',
    embedding_provider VARCHAR(32)  NOT NULL DEFAULT 'hash' COMMENT '建库时生效的 embedding provider',
    embedding_dim      INT          NOT NULL DEFAULT 384 COMMENT '向量维度',
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_kb_name (name)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '知识库';

CREATE TABLE IF NOT EXISTS tb_kb_document
(
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    kb_id        BIGINT       NOT NULL,
    name         VARCHAR(255) NOT NULL COMMENT '文档名（含扩展名）',
    source_type  VARCHAR(32)  NOT NULL DEFAULT 'text' COMMENT 'md/txt/java/sql/...',
    content_hash VARCHAR(64)  NOT NULL COMMENT 'SHA-256(清洗后正文)',
    char_count   INT          NOT NULL DEFAULT 0,
    chunk_count  INT          NOT NULL DEFAULT 0,
    status       VARCHAR(20)  NOT NULL DEFAULT 'INGESTED' COMMENT 'INGESTED/FAILED',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_hash (kb_id, content_hash),
    KEY idx_doc_kb (kb_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '知识库文档';

CREATE TABLE IF NOT EXISTS tb_kb_chunk
(
    id             BIGINT   NOT NULL AUTO_INCREMENT,
    kb_id          BIGINT   NOT NULL,
    doc_id         BIGINT   NOT NULL,
    seq            INT      NOT NULL DEFAULT 0 COMMENT '文档内顺序',
    heading_path   VARCHAR(512)      DEFAULT NULL COMMENT '标题路径，如 规范 > 命名 > 变量',
    content        MEDIUMTEXT NOT NULL,
    keywords       VARCHAR(512)      DEFAULT NULL COMMENT '逗号分隔关键词',
    token_estimate INT      NOT NULL DEFAULT 0,
    embedding      LONGTEXT          DEFAULT NULL COMMENT 'JSON 数组',
    embedding_dim  INT      NOT NULL DEFAULT 0,
    created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_kb (kb_id),
    KEY idx_chunk_doc (doc_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '知识块';

CREATE TABLE IF NOT EXISTS tb_review_task
(
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    task_id         VARCHAR(40)  NOT NULL COMMENT '业务任务号',
    idempotency_key VARCHAR(128)          DEFAULT NULL COMMENT '幂等键（客户端提供）',
    code_hash       VARCHAR(64)  NOT NULL COMMENT 'SHA-256(代码)',
    language        VARCHAR(20)  NOT NULL DEFAULT 'java',
    kb_id           BIGINT                DEFAULT NULL,
    state           VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    attempt         INT          NOT NULL DEFAULT 0,
    prompt_version  VARCHAR(20)  NOT NULL DEFAULT 'v2',
    model           VARCHAR(80)           DEFAULT NULL,
    cached          TINYINT      NOT NULL DEFAULT 0,
    error_msg       VARCHAR(512)          DEFAULT NULL,
    result_json     LONGTEXT              DEFAULT NULL,
    issue_count     INT          NOT NULL DEFAULT 0,
    latency_ms      BIGINT       NOT NULL DEFAULT 0,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at      DATETIME              DEFAULT NULL,
    finished_at     DATETIME              DEFAULT NULL,
    expire_at       DATETIME              DEFAULT NULL COMMENT 'RUNNING 超时截止时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_id (task_id),
    UNIQUE KEY uk_idem (idempotency_key),
    KEY idx_task_state (state),
    KEY idx_task_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '审查任务';

CREATE TABLE IF NOT EXISTS tb_review_citation
(
    id       BIGINT NOT NULL AUTO_INCREMENT,
    task_id  VARCHAR(40) NOT NULL,
    chunk_id BIGINT      NOT NULL,
    doc_id   BIGINT      NOT NULL,
    score    DOUBLE      NOT NULL DEFAULT 0,
    rank_no  INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_cit_task (task_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '审查引用';

CREATE TABLE IF NOT EXISTS tb_retrieval_log
(
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    task_id    VARCHAR(40)          DEFAULT NULL,
    query_hash VARCHAR(64) NOT NULL,
    hit_count  INT         NOT NULL DEFAULT 0,
    top_score  DOUBLE      NOT NULL DEFAULT 0,
    degraded   TINYINT     NOT NULL DEFAULT 0,
    latency_ms BIGINT      NOT NULL DEFAULT 0,
    chunk_ids  VARCHAR(512)         DEFAULT NULL,
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_rl_task (task_id),
    KEY idx_rl_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT '检索日志';
