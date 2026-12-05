package com.voiceguard.ingestion;

import com.voiceguard.common.PageResponse;
import com.voiceguard.ingestion.dto.BulkIngestRequest;
import com.voiceguard.ingestion.dto.BulkIngestResponse;
import com.voiceguard.ingestion.dto.CallDetailDto;
import com.voiceguard.ingestion.dto.CallSummaryDto;
import com.voiceguard.ingestion.dto.IngestCallRequest;
import com.voiceguard.ingestion.dto.IngestCallResponse;
import com.voiceguard.ingestion.dto.IngestCallResponse.IdempotencyStatus;
import com.voiceguard.security.AuthenticatedUser;
import com.voiceguard.security.IngestionClientPrincipal;
import com.voiceguard.worker.CallReprocessService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/calls")
public class CallIngestionController {

    private final CallIngestionService ingestionService;
    private final CallQueryService queryService;
    private final CallReprocessService reprocessService;

    public CallIngestionController(
            CallIngestionService ingestionService,
            CallQueryService queryService,
            CallReprocessService reprocessService
    ) {
        this.ingestionService = ingestionService;
        this.queryService = queryService;
        this.reprocessService = reprocessService;
    }

    @PostMapping
    public ResponseEntity<IngestCallResponse> ingestCall(
            @AuthenticationPrincipal IngestionClientPrincipal client,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody IngestCallRequest request
    ) {
        IngestCallResponse response = ingestionService.ingestSingle(client, idempotencyKey, request);
        HttpStatus status = response.idempotencyStatus() == IdempotencyStatus.CREATED
                ? HttpStatus.ACCEPTED
                : HttpStatus.OK;
        return ResponseEntity.status(status).body(response);
    }

    @PostMapping("/bulk")
    public ResponseEntity<BulkIngestResponse> ingestBulk(
            @AuthenticationPrincipal IngestionClientPrincipal client,
            @Valid @RequestBody BulkIngestRequest request
    ) {
        BulkIngestResponse response = ingestionService.ingestBulk(client, request);
        return ResponseEntity.ok(response);
    }

    @GetMapping
    public PageResponse<CallSummaryDto> listCalls(
            @RequestParam(required = false) CallStatus status,
            @RequestParam(required = false) ComplianceOutcome outcome,
            @RequestParam(required = false) UUID agentId,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return PageResponse.from(queryService.listCalls(status, outcome, agentId, search, page, size));
    }

    @GetMapping("/{callId}")
    public CallDetailDto getCall(
            @PathVariable UUID callId,
            @RequestParam(defaultValue = "false") boolean includeRaw,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return queryService.getCallDetail(callId, includeRaw, viewer);
    }

    @PostMapping("/{callId}/reprocess")
    public ResponseEntity<CallReprocessService.ReprocessResponse> reprocessCall(
            @PathVariable UUID callId,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return ResponseEntity.accepted().body(reprocessService.reprocessCall(callId, actor));
    }
}
