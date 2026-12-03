package com.voiceguard.schema;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
class FlywaySchemaVerificationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.8-alpine");

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void flywayMigrationCreatesAllCoreTables() {
        Integer tableCount = jdbc.queryForObject(
                """
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_name IN (
                    'ingestion_clients', 'agents', 'policies', 'policy_versions',
                    'audit_calls', 'call_turns', 'outbox_events', 'audit_executions',
                    'violations', 'violation_reviews', 'dead_letter_jobs',
                    'worker_heartbeats', 'audit_logs'
                  )
                """,
                Integer.class
        );
        assertThat(tableCount).isEqualTo(13);
    }

    @Test
    void scopedIdempotencyConstraintsAllowCrossClientKeysAndBlockSameClientDuplicates() {
        UUID clientA = insertClient("client-a-" + UUID.randomUUID(), "tenant-1", "gateway-1");
        UUID clientB = insertClient("client-b-" + UUID.randomUUID(), "tenant-2", "gateway-2");
        UUID agentA = insertAgent("tenant-1", "agent-a-" + UUID.randomUUID());
        UUID agentB = insertAgent("tenant-2", "agent-b-" + UUID.randomUUID());

        String sharedKey = "idem-" + UUID.randomUUID();

        // Same idempotency key across different clients is allowed
        insertCall(clientA, "tenant-1", "gateway-1", sharedKey, "ext-call-1", agentA, "INGESTED", "PENDING");
        insertCall(clientB, "tenant-2", "gateway-2", sharedKey, "ext-call-1", agentB, "INGESTED", "PENDING");

        // Same idempotency key for same client must fail
        assertThatThrownBy(() ->
                insertCall(clientA, "tenant-1", "gateway-1", sharedKey, "ext-call-2", agentA, "INGESTED", "PENDING")
        ).isInstanceOf(DataIntegrityViolationException.class);

        // Same external_call_id for same tenant + source_system must fail even with new idempotency key
        assertThatThrownBy(() ->
                insertCall(clientA, "tenant-1", "gateway-1", "idem-other-" + UUID.randomUUID(), "ext-call-1", agentA, "INGESTED", "PENDING")
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void compliantOutcomeRequiresCompletedStatus() {
        UUID client = insertClient("client-outcome-" + UUID.randomUUID(), "tenant-o", "gateway-o");
        UUID agent = insertAgent("tenant-o", "agent-o-" + UUID.randomUUID());

        assertThatThrownBy(() ->
                insertCall(client, "tenant-o", "gateway-o", "idem-" + UUID.randomUUID(), "ext-" + UUID.randomUUID(),
                        agent, "NEEDS_HUMAN_REVIEW", "COMPLIANT")
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void stateTransitionTriggerEnforcesValidLifecycleOnly() {
        UUID client = insertClient("client-state-" + UUID.randomUUID(), "tenant-s", "gateway-s");
        UUID agent = insertAgent("tenant-s", "agent-s-" + UUID.randomUUID());
        UUID callId = insertCall(client, "tenant-s", "gateway-s", "idem-" + UUID.randomUUID(), "ext-" + UUID.randomUUID(),
                agent, "INGESTED", "PENDING");

        // Illegal jump: INGESTED -> COMPLETED must fail
        assertThatThrownBy(() ->
                jdbc.update("UPDATE audit_calls SET status = 'COMPLETED', compliance_outcome = 'COMPLIANT' WHERE id = ?", callId)
        ).isInstanceOf(DataIntegrityViolationException.class);

        // Legal sequence: INGESTED -> QUEUED -> PROCESSING -> COMPLETED
        jdbc.update("UPDATE audit_calls SET status = 'QUEUED' WHERE id = ?", callId);
        jdbc.update("UPDATE audit_calls SET status = 'PROCESSING' WHERE id = ?", callId);
        jdbc.update("UPDATE audit_calls SET status = 'COMPLETED', compliance_outcome = 'COMPLIANT' WHERE id = ?", callId);

        String finalStatus = jdbc.queryForObject("SELECT status FROM audit_calls WHERE id = ?", String.class, callId);
        assertThat(finalStatus).isEqualTo("COMPLETED");

        // Reprocessing from COMPLETED -> QUEUED without resetting COMPLIANT must fail outcome check
        assertThatThrownBy(() ->
                jdbc.update("UPDATE audit_calls SET status = 'QUEUED' WHERE id = ?", callId)
        ).isInstanceOf(DataIntegrityViolationException.class);

        // Reprocessing from COMPLETED -> QUEUED while resetting outcome to PENDING succeeds
        jdbc.update("UPDATE audit_calls SET status = 'QUEUED', compliance_outcome = 'PENDING', processing_generation = 2 WHERE id = ?", callId);
        assertThat(jdbc.queryForObject("SELECT status FROM audit_calls WHERE id = ?", String.class, callId))
                .isEqualTo("QUEUED");
    }

    @Test
    void retentionPurgeAllowsNullRawTextWhileRejectingBlankText() {
        UUID client = insertClient("client-ret-" + UUID.randomUUID(), "tenant-ret", "gateway-ret");
        UUID agent = insertAgent("tenant-ret", "agent-ret-" + UUID.randomUUID());
        UUID callId = insertCall(client, "tenant-ret", "gateway-ret", "idem-" + UUID.randomUUID(), "ext-" + UUID.randomUUID(),
                agent, "INGESTED", "PENDING");
        UUID turnId = UUID.randomUUID();

        jdbc.update(
                "INSERT INTO call_turns (id, call_id, turn_index, speaker, raw_text, redacted_text) VALUES (?, ?, 0, 'CUSTOMER', ?, ?)",
                turnId, callId, "My PAN is ABCDE1234F", "My PAN is [REDACTED_PAN]"
        );

        // Whitespace-only raw_text must be rejected
        assertThatThrownBy(() ->
                jdbc.update("UPDATE call_turns SET raw_text = '   ' WHERE id = ?", turnId)
        ).isInstanceOf(DataIntegrityViolationException.class);

        // Retention purge: nulling raw_text + recording raw_purged_at must succeed while redacted_text remains intact
        jdbc.update("UPDATE call_turns SET raw_text = NULL WHERE id = ?", turnId);
        jdbc.update("UPDATE audit_calls SET raw_purged_at = NOW() WHERE id = ?", callId);

        String rawText = jdbc.queryForObject("SELECT raw_text FROM call_turns WHERE id = ?", String.class, turnId);
        String redactedText = jdbc.queryForObject("SELECT redacted_text FROM call_turns WHERE id = ?", String.class, turnId);
        assertThat(rawText).isNull();
        assertThat(redactedText).isEqualTo("My PAN is [REDACTED_PAN]");
    }

    @Test
    void violationSpeakerCompositeForeignKeyPreventsMisattribution() {
        UUID client = insertClient("client-ev-" + UUID.randomUUID(), "tenant-e", "gateway-e");
        UUID agent = insertAgent("tenant-e", "agent-e-" + UUID.randomUUID());
        UUID callId = insertCall(client, "tenant-e", "gateway-e", "idem-" + UUID.randomUUID(), "ext-" + UUID.randomUUID(),
                agent, "INGESTED", "PENDING");

        // Turn 0 is spoken by CUSTOMER
        jdbc.update(
                "INSERT INTO call_turns (id, call_id, turn_index, speaker, raw_text, redacted_text) VALUES (?, ?, 0, 'CUSTOMER', ?, ?)",
                UUID.randomUUID(), callId, "Please approve my loan immediately", "Please approve my loan immediately"
        );

        UUID policyId = UUID.randomUUID();
        UUID policyVersionId = UUID.randomUUID();
        jdbc.update("INSERT INTO policies (id, code, active, current_version) VALUES (?, ?, TRUE, 1)",
                policyId, "POL-TEST-" + UUID.randomUUID().toString().substring(0, 8));
        jdbc.update(
                """
                INSERT INTO policy_versions
                (id, policy_id, version, name, category, severity, target_speaker, evaluation_mode, rule_config_json, config_sha256, created_by)
                VALUES (?, ?, 1, 'No Loan Guarantees', 'SALES_COMPLIANCE', 'CRITICAL', 'AGENT', 'DETERMINISTIC', '{}'::jsonb, ?, 'system')
                """,
                policyVersionId, policyId, "a".repeat(64)
        );

        // Attempting to attribute CUSTOMER turn 0 to AGENT must fail FK constraint
        assertThatThrownBy(() ->
                jdbc.update(
                        """
                        INSERT INTO violations
                        (id, call_id, policy_id, policy_version_id, policy_version, detection_source, severity,
                         review_status, evidence_type, summary, explanation, evidence_turn_index, evidence_speaker,
                         evidence_quote, fingerprint_hash)
                        VALUES (?, ?, ?, ?, 1, 'DETERMINISTIC', 'CRITICAL', 'OPEN', 'QUOTE_MATCH',
                                'Misattributed quote', 'Test explanation', 0, 'AGENT', 'Please approve my loan', ?)
                        """,
                        UUID.randomUUID(), callId, policyId, policyVersionId, "b".repeat(64)
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void appendOnlyTriggersBlockUpdatesAndDeletesOnAuditLogsReviewsAndPolicyVersions() {
        jdbc.update(
                "INSERT INTO audit_logs (entity_type, entity_id, action, actor_id, actor_role) VALUES ('CALL', 'c-1', 'INGESTED', 'client-1', 'INGESTION_CLIENT')"
        );
        Long auditId = jdbc.queryForObject("SELECT max(id) FROM audit_logs", Long.class);

        assertThatThrownBy(() ->
                jdbc.update("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = ?", auditId)
        ).rootCause().hasMessageContaining("append-only");

        assertThatThrownBy(() ->
                jdbc.update("DELETE FROM audit_logs WHERE id = ?", auditId)
        ).rootCause().hasMessageContaining("append-only");

        UUID policyId = UUID.randomUUID();
        UUID policyVersionId = UUID.randomUUID();
        jdbc.update("INSERT INTO policies (id, code, active, current_version) VALUES (?, ?, TRUE, 1)",
                policyId, "POL-IMM-" + UUID.randomUUID().toString().substring(0, 8));
        jdbc.update(
                """
                INSERT INTO policy_versions
                (id, policy_id, version, name, category, severity, target_speaker, evaluation_mode, rule_config_json, config_sha256, created_by)
                VALUES (?, ?, 1, 'Immutable Policy', 'DISCLOSURE', 'HIGH', 'AGENT', 'DETERMINISTIC', '{}'::jsonb, ?, 'admin')
                """,
                policyVersionId, policyId, "c".repeat(64)
        );

        assertThatThrownBy(() ->
                jdbc.update("UPDATE policy_versions SET name = 'Mutated' WHERE id = ?", policyVersionId)
        ).rootCause().hasMessageContaining("append-only");

        assertThatThrownBy(() ->
                jdbc.update("DELETE FROM policy_versions WHERE id = ?", policyVersionId)
        ).rootCause().hasMessageContaining("append-only");

        // Also verify violation_reviews is append-only
        UUID client = insertClient("client-rev-" + UUID.randomUUID(), "tenant-r", "gateway-r");
        UUID agent = insertAgent("tenant-r", "agent-r-" + UUID.randomUUID());
        UUID callId = insertCall(client, "tenant-r", "gateway-r", "idem-" + UUID.randomUUID(), "ext-" + UUID.randomUUID(),
                agent, "INGESTED", "PENDING");
        jdbc.update(
                "INSERT INTO call_turns (id, call_id, turn_index, speaker, raw_text, redacted_text) VALUES (?, ?, 0, 'AGENT', ?, ?)",
                UUID.randomUUID(), callId, "Your loan is 100% guaranteed.", "Your loan is 100% guaranteed."
        );
        UUID violationId = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO violations
                (id, call_id, policy_id, policy_version_id, policy_version, detection_source, severity,
                 review_status, evidence_type, summary, explanation, evidence_turn_index, evidence_speaker,
                 evidence_quote, fingerprint_hash)
                VALUES (?, ?, ?, ?, 1, 'DETERMINISTIC', 'CRITICAL', 'OPEN', 'QUOTE_MATCH',
                        'Guaranteed loan approval', 'Agent promised guaranteed approval', 0, 'AGENT',
                        'Your loan is 100% guaranteed.', ?)
                """,
                violationId, callId, policyId, policyVersionId, "e".repeat(64)
        );
        UUID reviewId = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO violation_reviews
                (id, violation_id, reviewer_id, reviewer_role, previous_status, new_status, resolution_note)
                VALUES (?, ?, 'reviewer@voiceguard.local', 'REVIEWER', 'OPEN', 'CONFIRMED', 'Confirmed guarantee breach')
                """,
                reviewId, violationId
        );

        assertThatThrownBy(() ->
                jdbc.update("UPDATE violation_reviews SET resolution_note = 'Tampered' WHERE id = ?", reviewId)
        ).rootCause().hasMessageContaining("append-only");

        assertThatThrownBy(() ->
                jdbc.update("DELETE FROM violation_reviews WHERE id = ?", reviewId)
        ).rootCause().hasMessageContaining("append-only");
    }

    private UUID insertClient(String keyId, String tenant, String source) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO ingestion_clients (id, client_key_id, tenant_id, source_system, api_key_hash, name) VALUES (?, ?, ?, ?, ?, ?)",
                id, keyId, tenant, source, "hash-" + id, "Client " + keyId
        );
        return id;
    }

    private UUID insertAgent(String tenant, String externalAgentId) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO agents (id, tenant_id, external_agent_id, name, domain) VALUES (?, ?, ?, ?, 'BFSI_LENDING')",
                id, tenant, externalAgentId, "Agent " + externalAgentId
        );
        return id;
    }

    private UUID insertCall(UUID clientId, String tenant, String source, String idempotencyKey,
                            String externalCallId, UUID agentId, String status, String outcome) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO audit_calls
                (id, ingestion_client_id, tenant_id, source_system, idempotency_key, external_call_id,
                 agent_id, status, compliance_outcome, payload_sha256)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, clientId, tenant, source, idempotencyKey, externalCallId, agentId, status, outcome, "d".repeat(64)
        );
        return id;
    }
}
