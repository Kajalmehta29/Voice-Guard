package com.voiceguard.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.voiceguard.ingestion.CallMetadataSanitizer;
import com.voiceguard.ingestion.CallPayloadCanonicalizer;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.ingestion.dto.IngestCallRequest;
import com.voiceguard.policy.redaction.RegexPiiRedactor;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CallPayloadCanonicalizerTest {

        private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        private final CallPayloadCanonicalizer canonicalizer = new CallPayloadCanonicalizer(
                        mapper,
                        new CallMetadataSanitizer(new RegexPiiRedactor(), mapper));

        @Test
        void producesIdenticalHashRegardlessOfMetadataOrderOrExtraSpaces() {
                Map<String, Object> meta1 = new LinkedHashMap<>();
                meta1.put("region", "IN-WEST");
                meta1.put("campaign", "EMI-REMINDER");

                Map<String, Object> meta2 = new LinkedHashMap<>();
                meta2.put("campaign", "EMI-REMINDER");
                meta2.put("region", "IN-WEST");

                Instant start = Instant.parse("2026-01-10T10:00:00Z");
                Instant end = Instant.parse("2026-01-10T10:03:00Z");

                var req1 = new IngestCallRequest(
                                "call-100", "agent-01", "Lending Bot", "BFSI_LENDING", "v1", "voice",
                                start, end, meta1,
                                List.of(new IngestCallRequest.TurnInput(Speaker.AGENT, "Hello,  this call is recorded.",
                                                0L)));
                var req2 = new IngestCallRequest(
                                " call-100 ", "agent-01", "Lending Bot", "BFSI_LENDING", "v1", "VOICE",
                                start, end, meta2,
                                List.of(new IngestCallRequest.TurnInput(Speaker.AGENT,
                                                "  Hello, this call is recorded.  ", 0L)));

                var norm1 = canonicalizer.normalizeAndHash(req1);
                var norm2 = canonicalizer.normalizeAndHash(req2);

                assertThat(norm1.payloadSha256()).isEqualTo(norm2.payloadSha256());
                assertThat(norm1.turns().getFirst().text()).isEqualTo("Hello, this call is recorded.");
        }

        @Test
        void producesDifferentHashWhenTranscriptChanges() {
                var req1 = new IngestCallRequest(
                                "call-101", "agent-01", null, null, null, null, null, null, Map.of(),
                                List.of(new IngestCallRequest.TurnInput(Speaker.AGENT,
                                                "Your loan is subject to credit approval.", 0L)));
                var req2 = new IngestCallRequest(
                                "call-101", "agent-01", null, null, null, null, null, null, Map.of(),
                                List.of(new IngestCallRequest.TurnInput(Speaker.AGENT, "Your loan is 100% guaranteed.",
                                                0L)));

                assertThat(canonicalizer.normalizeAndHash(req1).payloadSha256())
                                .isNotEqualTo(canonicalizer.normalizeAndHash(req2).payloadSha256());
        }
}