-- ICLA · 面向课程学习的智能回答与知识检索系统
-- MySQL 8.0 生产/部署模式建表脚本（与 Flyway V1 + V2 等价；不含演示数据）。
-- 推荐直接使用 mysql profile 由 Flyway 自动迁移；本文件仅用于 DBA 审核或手工建库。
-- 使用：mysql -uroot -p < database/icla-mysql.sql

CREATE DATABASE IF NOT EXISTS icla DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE icla;

-- V1 schema · 23 tables
-- Portable DDL: H2 (MODE=MySQL, local profile) and MySQL 8 (mysql profile).
-- Timestamps are stored as UTC ISO-8601 strings with millisecond precision so that ordering,
-- transport and snapshot comparisons are identical on both engines.

CREATE TABLE app_user (
  id VARCHAR(36) NOT NULL,
  username VARCHAR(32) NOT NULL,
  username_normalized VARCHAR(32) NOT NULL,
  display_name VARCHAR(30) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  platform_role VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL,
  auth_version INT NOT NULL,
  must_change_password INT NOT NULL,
  created_by VARCHAR(36),
  disabled_at VARCHAR(24),
  disabled_by VARCHAR(36),
  disabled_reason VARCHAR(200),
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_app_user_username UNIQUE (username_normalized)
);
CREATE INDEX idx_app_user_role_status ON app_user (platform_role, status);

CREATE TABLE auth_session (
  id VARCHAR(36) NOT NULL,
  user_id VARCHAR(36) NOT NULL,
  family_id VARCHAR(36) NOT NULL,
  status VARCHAR(16) NOT NULL,
  refresh_expires_at VARCHAR(24) NOT NULL,
  last_refreshed_at VARCHAR(24),
  revoked_at VARCHAR(24),
  revoke_reason VARCHAR(64),
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_auth_session_user ON auth_session (user_id, status);
CREATE INDEX idx_auth_session_expiry ON auth_session (refresh_expires_at);

CREATE TABLE auth_refresh_token (
  id VARCHAR(36) NOT NULL,
  session_id VARCHAR(36) NOT NULL,
  token_hash VARCHAR(64) NOT NULL,
  expires_at VARCHAR(24) NOT NULL,
  used_at VARCHAR(24),
  replaced_by_id VARCHAR(36),
  revoked_at VARCHAR(24),
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_refresh_token_hash UNIQUE (token_hash)
);
CREATE INDEX idx_refresh_session ON auth_refresh_token (session_id, expires_at);

CREATE TABLE audit_event (
  id VARCHAR(36) NOT NULL,
  occurred_at VARCHAR(24) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  actor_user_id VARCHAR(36),
  actor_role VARCHAR(16),
  action VARCHAR(64) NOT NULL,
  object_type VARCHAR(48) NOT NULL,
  object_id VARCHAR(64),
  course_id VARCHAR(36),
  result VARCHAR(16) NOT NULL,
  error_category VARCHAR(64),
  duration_ms INT,
  audience VARCHAR(16) NOT NULL,
  metadata_json TEXT,
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_audit_occurred ON audit_event (occurred_at);
CREATE INDEX idx_audit_actor ON audit_event (actor_user_id, occurred_at);
CREATE INDEX idx_audit_course ON audit_event (course_id, audience, occurred_at);
CREATE INDEX idx_audit_object ON audit_event (object_type, object_id);
CREATE INDEX idx_audit_request ON audit_event (request_id);
CREATE INDEX idx_audit_action ON audit_event (action, result);

CREATE TABLE course (
  id VARCHAR(36) NOT NULL,
  name VARCHAR(100) NOT NULL,
  description VARCHAR(500) NOT NULL,
  teacher_id VARCHAR(36) NOT NULL,
  status VARCHAR(16) NOT NULL,
  disabled_at VARCHAR(24),
  disabled_by VARCHAR(36),
  disabled_reason VARCHAR(200),
  row_version INT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_course_teacher ON course (teacher_id, status);
CREATE INDEX idx_course_status ON course (status);

CREATE TABLE course_invite (
  id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  code_hash VARCHAR(64) NOT NULL,
  code_hint VARCHAR(8) NOT NULL,
  status VARCHAR(16) NOT NULL,
  created_by VARCHAR(36) NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  revoked_at VARCHAR(24),
  revoked_by VARCHAR(36),
  revoked_by_invite_id VARCHAR(36),
  PRIMARY KEY (id),
  CONSTRAINT uk_invite_hash UNIQUE (code_hash)
);
CREATE INDEX idx_invite_course ON course_invite (course_id, status);

CREATE TABLE course_member (
  id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  user_id VARCHAR(36) NOT NULL,
  member_role VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL,
  joined_at VARCHAR(24) NOT NULL,
  removed_at VARCHAR(24),
  removed_by VARCHAR(36),
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_member_course_user UNIQUE (course_id, user_id)
);
CREATE INDEX idx_member_user ON course_member (user_id, status);
CREATE INDEX idx_member_course ON course_member (course_id, status, joined_at);

CREATE TABLE knowledge_base (
  id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  name VARCHAR(50) NOT NULL,
  description VARCHAR(300) NOT NULL,
  created_by VARCHAR(36) NOT NULL,
  deleted_at VARCHAR(24),
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_kb_course ON knowledge_base (course_id, deleted_at);

CREATE TABLE material (
  id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  kb_id VARCHAR(36) NOT NULL,
  title VARCHAR(150) NOT NULL,
  status VARCHAR(16) NOT NULL,
  effective_version_id VARCHAR(36),
  row_version INT NOT NULL,
  deleted_at VARCHAR(24),
  deleted_by VARCHAR(36),
  withdrawn_at VARCHAR(24),
  withdrawn_by VARCHAR(36),
  restored_at VARCHAR(24),
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_material_course ON material (course_id, status);
CREATE INDEX idx_material_kb ON material (course_id, kb_id, status);
CREATE INDEX idx_material_updated ON material (updated_at, id);

CREATE TABLE material_version (
  id VARCHAR(36) NOT NULL,
  material_id VARCHAR(36) NOT NULL,
  version_no INT NOT NULL,
  original_filename VARCHAR(255) NOT NULL,
  file_type VARCHAR(16) NOT NULL,
  mime_type VARCHAR(128) NOT NULL,
  size_bytes BIGINT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  page_count INT,
  slide_count INT,
  extracted_char_count INT NOT NULL,
  status VARCHAR(24) NOT NULL,
  index_build_id VARCHAR(36),
  embedding_space_id VARCHAR(64),
  chunk_count INT NOT NULL,
  warning_count INT NOT NULL,
  warnings_json TEXT,
  warning_digest VARCHAR(64) NOT NULL,
  preview_revision INT NOT NULL,
  failure_code VARCHAR(64),
  failure_stage VARCHAR(32),
  retryable INT NOT NULL,
  retry_count INT NOT NULL,
  storage_key VARCHAR(255),
  created_by VARCHAR(36) NOT NULL,
  processing_started_at VARCHAR(24),
  processed_at VARCHAR(24),
  published_by VARCHAR(36),
  published_at VARCHAR(24),
  superseded_at VARCHAR(24),
  cancelled_at VARCHAR(24),
  deleted_at VARCHAR(24),
  row_version INT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_version_material_no UNIQUE (material_id, version_no)
);
CREATE INDEX idx_version_material ON material_version (material_id, status);
CREATE INDEX idx_version_status ON material_version (status, created_at);
CREATE INDEX idx_version_sha ON material_version (sha256);

CREATE TABLE ingest_task (
  id VARCHAR(36) NOT NULL,
  version_id VARCHAR(36) NOT NULL,
  attempt_no INT NOT NULL,
  build_id VARCHAR(36) NOT NULL,
  status VARCHAR(16) NOT NULL,
  stage VARCHAR(16) NOT NULL,
  progress INT NOT NULL,
  error_code VARCHAR(64),
  error_detail VARCHAR(500),
  retryable INT NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  lease_owner VARCHAR(64),
  lease_token VARCHAR(64),
  lease_expires_at VARCHAR(24),
  heartbeat_at VARCHAR(24),
  run_epoch INT NOT NULL,
  queued_at VARCHAR(24) NOT NULL,
  started_at VARCHAR(24),
  finished_at VARCHAR(24),
  created_by VARCHAR(36) NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_task_version_attempt UNIQUE (version_id, attempt_no),
  CONSTRAINT uk_task_build UNIQUE (build_id)
);
CREATE INDEX idx_task_status_queue ON ingest_task (status, queued_at);
CREATE INDEX idx_task_version ON ingest_task (version_id, status);

CREATE TABLE version_chunk (
  id VARCHAR(36) NOT NULL,
  version_id VARCHAR(36) NOT NULL,
  chunk_no INT NOT NULL,
  text TEXT NOT NULL,
  search_text TEXT NOT NULL,
  locator_type VARCHAR(16) NOT NULL,
  page_start INT,
  page_end INT,
  paragraph_start INT,
  paragraph_end INT,
  slide_start INT,
  slide_end INT,
  line_start INT,
  line_end INT,
  heading_path TEXT,
  char_start INT NOT NULL,
  char_end INT NOT NULL,
  content_hash VARCHAR(64) NOT NULL,
  index_build_id VARCHAR(36) NOT NULL,
  embedding_space_id VARCHAR(64) NOT NULL,
  token_count INT NOT NULL,
  locator_label VARCHAR(120) NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_chunk_version_no UNIQUE (version_id, chunk_no)
);
CREATE INDEX idx_chunk_version_build ON version_chunk (version_id, index_build_id);
CREATE INDEX idx_chunk_hash ON version_chunk (content_hash);

CREATE TABLE embedding_space (
  id VARCHAR(64) NOT NULL,
  provider VARCHAR(64) NOT NULL,
  model_id VARCHAR(128) NOT NULL,
  model_revision VARCHAR(64) NOT NULL,
  dimension INT NOT NULL,
  distance VARCHAR(16) NOT NULL,
  collection_name VARCHAR(128) NOT NULL,
  status VARCHAR(16) NOT NULL,
  activated_at VARCHAR(24),
  retired_at VARCHAR(24),
  PRIMARY KEY (id),
  CONSTRAINT uk_space_collection UNIQUE (collection_name)
);

CREATE TABLE qa_session (
  id VARCHAR(36) NOT NULL,
  user_id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  title VARCHAR(60) NOT NULL,
  title_source VARCHAR(8) NOT NULL,
  knowledge_base_ids TEXT NOT NULL,
  turn_count INT NOT NULL,
  active_attempt_id VARCHAR(36),
  status VARCHAR(16) NOT NULL,
  deleted_at VARCHAR(24),
  row_version INT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_session_owner ON qa_session (user_id, course_id, status, updated_at, id);

CREATE TABLE qa_turn (
  id VARCHAR(36) NOT NULL,
  session_id VARCHAR(36) NOT NULL,
  turn_no INT NOT NULL,
  question VARCHAR(1000) NOT NULL,
  snapshot_id VARCHAR(36),
  current_attempt_id VARCHAR(36),
  attempt_count INT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  updated_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_turn_session_no UNIQUE (session_id, turn_no)
);
CREATE INDEX idx_turn_session ON qa_turn (session_id, turn_no);

CREATE TABLE qa_snapshot (
  id VARCHAR(36) NOT NULL,
  turn_id VARCHAR(36) NOT NULL,
  course_id VARCHAR(36) NOT NULL,
  knowledge_base_ids TEXT NOT NULL,
  snapshot_hash VARCHAR(64) NOT NULL,
  captured_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_snapshot_turn UNIQUE (turn_id)
);
CREATE INDEX idx_snapshot_course ON qa_snapshot (course_id, captured_at);

CREATE TABLE qa_snapshot_version (
  snapshot_id VARCHAR(36) NOT NULL,
  version_id VARCHAR(36) NOT NULL,
  material_id VARCHAR(36) NOT NULL,
  kb_id VARCHAR(36) NOT NULL,
  material_title VARCHAR(150) NOT NULL,
  version_no INT NOT NULL,
  file_type VARCHAR(16) NOT NULL,
  content_hash VARCHAR(64) NOT NULL,
  embedding_space_id VARCHAR(64) NOT NULL,
  index_build_id VARCHAR(36) NOT NULL,
  PRIMARY KEY (snapshot_id, version_id)
);
CREATE INDEX idx_snapshot_version_version ON qa_snapshot_version (version_id);

CREATE TABLE qa_attempt (
  id VARCHAR(36) NOT NULL,
  turn_id VARCHAR(36) NOT NULL,
  attempt_no INT NOT NULL,
  snapshot_id VARCHAR(36) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  retry_of_attempt_id VARCHAR(36),
  status VARCHAR(16) NOT NULL,
  stage VARCHAR(16) NOT NULL,
  result_type VARCHAR(32),
  answer_markdown TEXT,
  draft_markdown TEXT,
  stop_reason VARCHAR(32),
  failure_code VARCHAR(64),
  failure_stage VARCHAR(32),
  accepted_at VARCHAR(24) NOT NULL,
  started_at VARCHAR(24),
  first_token_at VARCHAR(24),
  completed_at VARCHAR(24),
  updated_at VARCHAR(24) NOT NULL,
  redacted_at VARCHAR(24),
  redaction_reason VARCHAR(32),
  lease_owner VARCHAR(64),
  lease_expires_at VARCHAR(24),
  heartbeat_at VARCHAR(24),
  run_epoch INT NOT NULL,
  row_version INT NOT NULL,
  missing_points_json TEXT,
  clarification TEXT,
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_attempt_turn_no UNIQUE (turn_id, attempt_no),
  CONSTRAINT uk_attempt_request UNIQUE (request_id)
);
CREATE INDEX idx_attempt_turn ON qa_attempt (turn_id, attempt_no);
CREATE INDEX idx_attempt_status ON qa_attempt (status, lease_expires_at);
CREATE INDEX idx_attempt_completed ON qa_attempt (completed_at);

CREATE TABLE qa_attempt_event (
  attempt_id VARCHAR(36) NOT NULL,
  seq INT NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  payload_json TEXT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (attempt_id, seq)
);
CREATE INDEX idx_attempt_event_created ON qa_attempt_event (created_at);

CREATE TABLE qa_citation (
  id VARCHAR(36) NOT NULL,
  attempt_id VARCHAR(36) NOT NULL,
  ref_no INT NOT NULL,
  chunk_id VARCHAR(36) NOT NULL,
  version_id VARCHAR(36) NOT NULL,
  material_id VARCHAR(36) NOT NULL,
  material_title_snapshot VARCHAR(150) NOT NULL,
  version_no_snapshot INT NOT NULL,
  file_type_snapshot VARCHAR(16) NOT NULL,
  locator_json TEXT NOT NULL,
  locator_label VARCHAR(120) NOT NULL,
  quote_text TEXT NOT NULL,
  quote_truncated INT NOT NULL,
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_citation_attempt_ref UNIQUE (attempt_id, ref_no),
  CONSTRAINT uk_citation_attempt_chunk UNIQUE (attempt_id, chunk_id)
);
CREATE INDEX idx_citation_version ON qa_citation (version_id);
CREATE INDEX idx_citation_material ON qa_citation (material_id);

CREATE TABLE qa_retrieval_record (
  id VARCHAR(36) NOT NULL,
  attempt_id VARCHAR(36) NOT NULL,
  plan_json TEXT,
  candidates_json TEXT,
  provided_evidence_json TEXT,
  cited_json TEXT,
  verification_json TEXT,
  degraded_modes VARCHAR(255),
  params_json TEXT,
  timings_json TEXT,
  prompt_version VARCHAR(32),
  model_id VARCHAR(128),
  verifier_model_id VARCHAR(128),
  embedding_space_id VARCHAR(64),
  created_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_retrieval_attempt UNIQUE (attempt_id)
);
CREATE INDEX idx_retrieval_created ON qa_retrieval_record (created_at);

CREATE TABLE idempotency_record (
  id VARCHAR(36) NOT NULL,
  user_id VARCHAR(36) NOT NULL,
  scope VARCHAR(255) NOT NULL,
  idempotency_key VARCHAR(128) NOT NULL,
  request_hash VARCHAR(64) NOT NULL,
  state VARCHAR(16) NOT NULL,
  response_status INT,
  response_body_json TEXT,
  response_headers_json TEXT,
  resource_type VARCHAR(64),
  resource_id VARCHAR(64),
  created_at VARCHAR(24) NOT NULL,
  completed_at VARCHAR(24),
  expires_at VARCHAR(24) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_idem_user_scope_key UNIQUE (user_id, scope, idempotency_key)
);
CREATE INDEX idx_idem_expires ON idempotency_record (expires_at);
CREATE INDEX idx_idem_state ON idempotency_record (state, created_at);

CREATE TABLE purge_job (
  id VARCHAR(36) NOT NULL,
  target_type VARCHAR(32) NOT NULL,
  target_id VARCHAR(36) NOT NULL,
  state VARCHAR(16) NOT NULL,
  attempt_count INT NOT NULL,
  next_run_at VARCHAR(24),
  lease_owner VARCHAR(64),
  lease_token VARCHAR(64),
  lease_expires_at VARCHAR(24),
  error_code VARCHAR(64),
  request_id VARCHAR(64),
  created_at VARCHAR(24) NOT NULL,
  started_at VARCHAR(24),
  finished_at VARCHAR(24),
  PRIMARY KEY (id),
  CONSTRAINT uk_purge_target UNIQUE (target_type, target_id)
);
CREATE INDEX idx_purge_state ON purge_job (state, next_run_at);


-- Built-in deterministic local embedding space. The 1024-dimension tokens are produced by the
-- replaceable EmbeddingPort implementation (see cn.icla.ai.LocalHashEmbedding).
INSERT INTO embedding_space
  (id, provider, model_id, model_revision, dimension, distance, collection_name, status, activated_at)
VALUES
  ('local-hash-1024', 'icla-local', 'icla-hash-ngram', 'v1', 1024, 'COSINE', 'icla_chunks_local_v1', 'ACTIVE',
   '2026-01-01T00:00:00.000Z');


-- 生产环境不写入演示数据；首次启动前设置 ICLA_ADMIN_PASSWORD，应用会创建 admin 管理员账号。
