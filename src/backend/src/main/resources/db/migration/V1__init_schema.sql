-- =============================================================================
-- VoiceGuard Initial Schema (V1)
-- Enforces scoped idempotency, speaker-grounded evidence, immutable policy
-- snapshots, valid call state transitions, and append-only audit history.
-- =============================================================================

-- 1. Authenticated Ingestion Clients (API-key scoped tenancy & source identity)
CREATE TABLE ingestion_clients (
    id              UUID PRIMARY KEY,
    client_key_id   VARCHAR(100) NOT NULL,
    tenant_id       VARCHAR(100) NOT NULL,
    source_system   VARCHAR(100) NOT NULL,
    api_key_hash    VARCHAR(128) NOT NULL,
    name            VARCHAR(200) NOT NULL,
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_ingestion_clients_key_id UNIQUE (client_key_id),
    CONSTRAINT uq_ingestion_clients_api_key_hash UNIQUE (api_key_hash)
);

CREATE INDEX idx_ingestion_clients_tenant_source
    ON ingestion_clients (tenant_id, source_system);

-- 2. Audited AI Voice Agents (scoped by tenant)
CREATE TABLE agents (
    id                  UUID PRIMARY KEY,
    tenant_id           VARCHAR(100) NOT NULL,
    external_agent_id   VARCHAR(120) NOT NULL,
    name                VARCHAR(200) NOT NULL,
    domain              VARCHAR(100) NOT NULL,
    model_version       VARCHAR(100),
    active              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_agents_tenant_external UNIQUE (tenant_id, external_agent_id)
);

-- 3. Policy Registry (mutable active flag & current pointer)
CREATE TABLE policies (
    id              UUID PRIMARY KEY,
    code            VARCHAR(64) NOT NULL,
    active          BOOLEAN     NOT NULL DEFAULT TRUE,
    current_version INT         NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_policies_code UNIQUE (code),
    CONSTRAINT chk_policies_current_version CHECK (current_version >= 1)
);

-- 4. Immutable Policy Versions (append-only; guarantees audit reproducibility)
CREATE TABLE policy_versions (
    id               UUID PRIMARY KEY,
    policy_id        UUID         NOT NULL REFERENCES policies (id),
    version          INT          NOT NULL,
    name             VARCHAR(200) NOT NULL,
    category         VARCHAR(100) NOT NULL,
    severity         VARCHAR(20)  NOT NULL,
    target_speaker   VARCHAR(20)  NOT NULL,
    evaluation_mode  VARCHAR(30)  NOT NULL,
    rule_config_json JSONB        NOT NULL,
    config_sha256    VARCHAR(64)  NOT NULL,
    created_by       VARCHAR(150) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_policy_versions_policy_ver UNIQUE (policy_id, version),
    CONSTRAINT uq_policy_versions_id_policy_ver UNIQUE (id, policy_id, version),
    CONSTRAINT chk_policy_versions_ver CHECK (version >= 1),
    CONSTRAINT chk_policy_versions_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    CONSTRAINT chk_policy_versions_target_speaker CHECK (target_speaker IN ('AGENT', 'CUSTOMER', 'ANY')),
    CONSTRAINT chk_policy_versions_eval_mode CHECK (evaluation_mode IN ('DETERMINISTIC', 'AI_CONTEXTUAL', 'HYBRID'))
);

CREATE INDEX idx_policy_versions_policy_id ON policy_versions (policy_id);

-- 5. Audited Calls (source of truth for lifecycle, scoped idempotency, outcome)
CREATE TABLE audit_calls (
    id                    UUID PRIMARY KEY,
    ingestion_client_id   UUID         NOT NULL REFERENCES ingestion_clients (id),
    tenant_id             VARCHAR(100) NOT NULL,
    source_system         VARCHAR(100) NOT NULL,
    idempotency_key       VARCHAR(200) NOT NULL,
    external_call_id      VARCHAR(200) NOT NULL,
    agent_id              UUID         NOT NULL REFERENCES agents (id),
    channel               VARCHAR(50)  NOT NULL DEFAULT 'VOICE',
    status                VARCHAR(32)  NOT NULL,
    compliance_outcome    VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    payload_sha256        VARCHAR(64)  NOT NULL,
    metadata_json         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    processing_generation INT          NOT NULL DEFAULT 1,
    attempt_count         INT          NOT NULL DEFAULT 0,
    last_error_code       VARCHAR(100),
    last_error_message    TEXT,
    call_started_at       TIMESTAMPTZ,
    call_ended_at         TIMESTAMPTZ,
    ingested_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    processing_started_at TIMESTAMPTZ,
    completed_at          TIMESTAMPTZ,
    raw_purged_at         TIMESTAMPTZ,
    version               BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_audit_calls_client_idempotency UNIQUE (ingestion_client_id, idempotency_key),
    CONSTRAINT uq_audit_calls_tenant_source_external UNIQUE (tenant_id, source_system, external_call_id),
    CONSTRAINT chk_audit_calls_status CHECK (
        status IN (
            'INGESTED',
            'QUEUED',
            'PROCESSING',
            'RETRY_SCHEDULED',
            'COMPLETED',
            'NEEDS_HUMAN_REVIEW',
            'DEAD_LETTERED'
        )
    ),
    CONSTRAINT chk_audit_calls_outcome CHECK (
        compliance_outcome IN ('PENDING', 'COMPLIANT', 'NON_COMPLIANT', 'INDETERMINATE')
    ),
    CONSTRAINT chk_compliant_requires_completed CHECK (
        NOT (compliance_outcome = 'COMPLIANT' AND status <> 'COMPLETED')
    ),
    CONSTRAINT chk_completed_requires_decided_outcome CHECK (
        NOT (status = 'COMPLETED' AND compliance_outcome NOT IN ('COMPLIANT', 'NON_COMPLIANT'))
    ),
    CONSTRAINT chk_audit_calls_generation CHECK (processing_generation >= 1),
    CONSTRAINT chk_audit_calls_attempt_count CHECK (attempt_count >= 0),
    CONSTRAINT chk_audit_calls_time_order CHECK (
        call_ended_at IS NULL OR call_started_at IS NULL OR call_ended_at >= call_started_at
    )
);

CREATE INDEX idx_audit_calls_status_ingested ON audit_calls (status, ingested_at DESC);
CREATE INDEX idx_audit_calls_agent_ingested ON audit_calls (agent_id, ingested_at DESC);
CREATE INDEX idx_audit_calls_outcome_status ON audit_calls (compliance_outcome, status);
CREATE INDEX idx_audit_calls_tenant_ingested ON audit_calls (tenant_id, ingested_at DESC);

-- 6. Normalized Call Transcript Turns
CREATE TABLE call_turns (
    id            UUID PRIMARY KEY,
    call_id       UUID        NOT NULL REFERENCES audit_calls (id) ON DELETE CASCADE,
    turn_index    INT         NOT NULL,
    speaker       VARCHAR(20) NOT NULL,
    raw_text      TEXT,
    redacted_text TEXT        NOT NULL,
    timestamp_ms  BIGINT,
    CONSTRAINT uq_call_turns_call_index UNIQUE (call_id, turn_index),
    CONSTRAINT uq_call_turns_call_index_speaker UNIQUE (call_id, turn_index, speaker),
    CONSTRAINT chk_call_turns_index CHECK (turn_index >= 0),
    CONSTRAINT chk_call_turns_speaker CHECK (speaker IN ('AGENT', 'CUSTOMER', 'SYSTEM')),
    CONSTRAINT chk_call_turns_raw_non_blank CHECK (raw_text IS NULL OR length(trim(raw_text)) > 0),
    CONSTRAINT chk_call_turns_redacted_non_blank CHECK (length(trim(redacted_text)) > 0),
    CONSTRAINT chk_call_turns_timestamp CHECK (timestamp_ms IS NULL OR timestamp_ms >= 0)
);

-- 7. Transactional Outbox Events (at-least-once relay to Redis Streams)
CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    aggregate_type  VARCHAR(64) NOT NULL,
    aggregate_id    UUID        NOT NULL,
    event_type      VARCHAR(64) NOT NULL,
    payload_json    JSONB       NOT NULL,
    status          VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    retry_count     INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at    TIMESTAMPTZ,
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT chk_outbox_retry_count CHECK (retry_count >= 0)
);

CREATE INDEX idx_outbox_pending_poll
    ON outbox_events (next_attempt_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX idx_outbox_aggregate ON outbox_events (aggregate_type, aggregate_id);

-- 8. Audit Executions (reproducible policy bundle + evaluator + model metadata)
CREATE TABLE audit_executions (
    id                          UUID PRIMARY KEY,
    call_id                     UUID         NOT NULL REFERENCES audit_calls (id),
    processing_generation       INT          NOT NULL,
    attempt_number              INT          NOT NULL,
    worker_id                   VARCHAR(120) NOT NULL,
    evaluator_version           VARCHAR(64)  NOT NULL,
    policy_bundle_snapshot_json JSONB        NOT NULL,
    policy_bundle_sha256        VARCHAR(64)  NOT NULL,
    deterministic_status        VARCHAR(32)  NOT NULL,
    ai_status                   VARCHAR(32)  NOT NULL,
    ai_provider                 VARCHAR(64)  NOT NULL,
    ai_model_id                 VARCHAR(120) NOT NULL,
    ai_latency_ms               INT,
    total_latency_ms            INT          NOT NULL,
    raw_ai_output_json          JSONB,
    validation_errors_json      JSONB,
    evaluated_at                TIMESTAMPTZ  NOT NULL,
    started_at                  TIMESTAMPTZ  NOT NULL,
    finished_at                 TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_audit_executions_call_gen_attempt UNIQUE (call_id, processing_generation, attempt_number),
    CONSTRAINT chk_audit_executions_gen CHECK (processing_generation >= 1),
    CONSTRAINT chk_audit_executions_attempt CHECK (attempt_number >= 1),
    CONSTRAINT chk_audit_executions_det_status CHECK (deterministic_status IN ('SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_audit_executions_ai_status CHECK (
        ai_status IN ('SUCCEEDED', 'FAILED', 'TIMEOUT', 'MALFORMED_OUTPUT', 'SKIPPED')
    ),
    CONSTRAINT chk_audit_executions_ai_latency CHECK (ai_latency_ms IS NULL OR ai_latency_ms >= 0),
    CONSTRAINT chk_audit_executions_total_latency CHECK (total_latency_ms >= 0)
);

CREATE INDEX idx_audit_executions_call_id ON audit_executions (call_id, started_at DESC);
CREATE INDEX idx_audit_executions_evaluated_at ON audit_executions (evaluated_at DESC);

-- 9. Violations (traceable evidence, speaker-attributed FK, idempotent fingerprint)
CREATE TABLE violations (
    id                    UUID PRIMARY KEY,
    call_id               UUID         NOT NULL REFERENCES audit_calls (id),
    policy_id             UUID         NOT NULL REFERENCES policies (id),
    policy_version_id     UUID         NOT NULL REFERENCES policy_versions (id),
    policy_version        INT          NOT NULL,
    detection_source      VARCHAR(32)  NOT NULL,
    severity              VARCHAR(20)  NOT NULL,
    review_status         VARCHAR(24)  NOT NULL DEFAULT 'OPEN',
    evidence_type         VARCHAR(24)  NOT NULL,
    summary               VARCHAR(300) NOT NULL,
    explanation           TEXT         NOT NULL,
    raw_model_score       NUMERIC(5,4),
    evidence_turn_index   INT          NOT NULL,
    evidence_speaker      VARCHAR(20)  NOT NULL,
    evidence_start_offset INT,
    evidence_end_offset   INT,
    evidence_quote        TEXT         NOT NULL,
    fingerprint_hash      VARCHAR(64)  NOT NULL,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_violations_policy_version_match
        FOREIGN KEY (policy_version_id, policy_id, policy_version)
        REFERENCES policy_versions (id, policy_id, version),
    CONSTRAINT fk_violations_turn_speaker
        FOREIGN KEY (call_id, evidence_turn_index, evidence_speaker)
        REFERENCES call_turns (call_id, turn_index, speaker),
    CONSTRAINT uq_violations_idempotent_fingerprint
        UNIQUE (call_id, policy_id, detection_source, fingerprint_hash),
    CONSTRAINT chk_violations_policy_version CHECK (policy_version >= 1),
    CONSTRAINT chk_violations_detection_source CHECK (detection_source IN ('DETERMINISTIC', 'AI_CONTEXTUAL')),
    CONSTRAINT chk_violations_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    CONSTRAINT chk_violations_review_status CHECK (
        review_status IN ('OPEN', 'IN_REVIEW', 'CONFIRMED', 'DISMISSED', 'ESCALATED', 'RESOLVED')
    ),
    CONSTRAINT chk_violations_evidence_type CHECK (evidence_type IN ('QUOTE_MATCH', 'OMISSION')),
    CONSTRAINT chk_violations_summary_non_blank CHECK (length(trim(summary)) > 0),
    CONSTRAINT chk_violations_explanation_non_blank CHECK (length(trim(explanation)) > 0),
    CONSTRAINT chk_violations_raw_score CHECK (
        raw_model_score IS NULL OR (raw_model_score >= 0 AND raw_model_score <= 1)
    ),
    CONSTRAINT chk_violations_turn_index CHECK (evidence_turn_index >= 0),
    CONSTRAINT chk_violations_speaker CHECK (evidence_speaker IN ('AGENT', 'CUSTOMER', 'SYSTEM')),
    CONSTRAINT chk_violations_offsets CHECK (
        (evidence_start_offset IS NULL OR evidence_start_offset >= 0)
        AND (evidence_end_offset IS NULL OR evidence_start_offset IS NULL OR evidence_end_offset >= evidence_start_offset)
    ),
    CONSTRAINT chk_violations_quote_non_blank CHECK (length(trim(evidence_quote)) > 0)
);

CREATE INDEX idx_violations_call_id ON violations (call_id);
CREATE INDEX idx_violations_severity_status ON violations (severity, review_status, created_at DESC);
CREATE INDEX idx_violations_policy_id ON violations (policy_id, created_at DESC);

-- 10. Human Violation Review History (append-only)
CREATE TABLE violation_reviews (
    id              UUID PRIMARY KEY,
    violation_id    UUID         NOT NULL REFERENCES violations (id),
    reviewer_id     VARCHAR(150) NOT NULL,
    reviewer_role   VARCHAR(32)  NOT NULL,
    previous_status VARCHAR(24)  NOT NULL,
    new_status      VARCHAR(24)  NOT NULL,
    resolution_note TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_violation_reviews_prev_status CHECK (
        previous_status IN ('OPEN', 'IN_REVIEW', 'CONFIRMED', 'DISMISSED', 'ESCALATED', 'RESOLVED')
    ),
    CONSTRAINT chk_violation_reviews_new_status CHECK (
        new_status IN ('OPEN', 'IN_REVIEW', 'CONFIRMED', 'DISMISSED', 'ESCALATED', 'RESOLVED')
    ),
    CONSTRAINT chk_violation_reviews_note_non_blank CHECK (length(trim(resolution_note)) > 0)
);

CREATE INDEX idx_violation_reviews_violation_id ON violation_reviews (violation_id, created_at ASC);

-- 11. Dead Letter Jobs (visible & recoverable failed processing jobs)
CREATE TABLE dead_letter_jobs (
    id                UUID PRIMARY KEY,
    call_id           UUID         NOT NULL REFERENCES audit_calls (id),
    stream_message_id VARCHAR(100),
    error_category    VARCHAR(64)  NOT NULL,
    failure_reason    TEXT         NOT NULL,
    attempt_count     INT          NOT NULL,
    payload_json      JSONB        NOT NULL,
    status            VARCHAR(24)  NOT NULL DEFAULT 'OPEN',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    requeued_at       TIMESTAMPTZ,
    requeued_by       VARCHAR(150),
    CONSTRAINT chk_dlq_attempt_count CHECK (attempt_count >= 1),
    CONSTRAINT chk_dlq_status CHECK (status IN ('OPEN', 'REQUEUED', 'RESOLVED'))
);

CREATE INDEX idx_dlq_status_created ON dead_letter_jobs (status, created_at DESC);
CREATE INDEX idx_dlq_call_id ON dead_letter_jobs (call_id);

-- 12. Worker Heartbeats (queue & worker liveness monitoring)
CREATE TABLE worker_heartbeats (
    worker_id         VARCHAR(120) PRIMARY KEY,
    hostname          VARCHAR(200) NOT NULL,
    status            VARCHAR(24)  NOT NULL,
    active_jobs       INT          NOT NULL DEFAULT 0,
    processed_count   BIGINT       NOT NULL DEFAULT 0,
    failed_count      BIGINT       NOT NULL DEFAULT 0,
    last_heartbeat_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_worker_status CHECK (status IN ('ACTIVE', 'DRAINING', 'STOPPED')),
    CONSTRAINT chk_worker_counts CHECK (active_jobs >= 0 AND processed_count >= 0 AND failed_count >= 0)
);

-- 13. System Audit Logs (append-only)
CREATE TABLE audit_logs (
    id                BIGSERIAL PRIMARY KEY,
    entity_type       VARCHAR(64)  NOT NULL,
    entity_id         VARCHAR(120) NOT NULL,
    action            VARCHAR(80)  NOT NULL,
    actor_id          VARCHAR(150) NOT NULL,
    actor_role        VARCHAR(32)  NOT NULL,
    before_state_json JSONB,
    after_state_json  JSONB,
    correlation_id    VARCHAR(120),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_logs_entity ON audit_logs (entity_type, entity_id, created_at DESC);
CREATE INDEX idx_audit_logs_created_at ON audit_logs (created_at DESC);

-- =============================================================================
-- Triggers: Append-Only Immutability & Call Processing State Machine
-- =============================================================================

-- Append-only enforcement (note: protects against app/role mutation; privileged
-- DB superusers can disable triggers, as documented in security trade-offs).
CREATE OR REPLACE FUNCTION enforce_append_only()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Table % is append-only; % operations are prohibited', TG_TABLE_NAME, TG_OP
        USING ERRCODE = '42501';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_logs_append_only
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION enforce_append_only();

CREATE TRIGGER trg_violation_reviews_append_only
    BEFORE UPDATE OR DELETE ON violation_reviews
    FOR EACH ROW EXECUTE FUNCTION enforce_append_only();

CREATE TRIGGER trg_policy_versions_append_only
    BEFORE UPDATE OR DELETE ON policy_versions
    FOR EACH ROW EXECUTE FUNCTION enforce_append_only();

-- Legal processing state transitions for audit_calls
CREATE OR REPLACE FUNCTION enforce_call_status_transition()
RETURNS TRIGGER AS $$
DECLARE
    transition_allowed BOOLEAN := FALSE;
BEGIN
    IF OLD.status = NEW.status THEN
        RETURN NEW;
    END IF;

    CASE OLD.status
        WHEN 'INGESTED' THEN
            transition_allowed := NEW.status IN ('QUEUED');
        WHEN 'QUEUED' THEN
            transition_allowed := NEW.status IN ('PROCESSING');
        WHEN 'PROCESSING' THEN
            transition_allowed := NEW.status IN (
                'COMPLETED',
                'NEEDS_HUMAN_REVIEW',
                'RETRY_SCHEDULED',
                'DEAD_LETTERED'
            );
        WHEN 'RETRY_SCHEDULED' THEN
            transition_allowed := NEW.status IN ('QUEUED');
        WHEN 'DEAD_LETTERED' THEN
            transition_allowed := NEW.status IN ('QUEUED');
        WHEN 'COMPLETED' THEN
            transition_allowed := NEW.status IN ('QUEUED');
        WHEN 'NEEDS_HUMAN_REVIEW' THEN
            transition_allowed := NEW.status IN ('QUEUED');
        ELSE
            transition_allowed := FALSE;
    END CASE;

    IF NOT transition_allowed THEN
        RAISE EXCEPTION 'Illegal audit_calls status transition from % to % for call %',
            OLD.status, NEW.status, OLD.id
            USING ERRCODE = '23514';
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_calls_status_transition
    BEFORE UPDATE OF status ON audit_calls
    FOR EACH ROW EXECUTE FUNCTION enforce_call_status_transition();
