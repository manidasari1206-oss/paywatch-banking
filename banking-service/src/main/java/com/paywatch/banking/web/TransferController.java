package com.paywatch.banking.web;

import com.paywatch.banking.common.Idempotency;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.dto.TransferResponse;
import com.paywatch.banking.idempotency.IdempotentResponse;
import com.paywatch.banking.idempotency.IdempotentTransferHandler;
import com.paywatch.banking.security.AccessPolicy;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.TransferQueryService;
import com.paywatch.banking.service.TransferService;
import jakarta.validation.constraints.Pattern;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/transfers")
public class TransferController {

    private final TransferService transfers;
    private final IdempotentTransferHandler idempotentTransfers;
    private final TransferQueryService queries;
    private final AccountService accounts;
    private final AccessPolicy access;

    public TransferController(TransferService transfers, IdempotentTransferHandler idempotentTransfers,
                              TransferQueryService queries,
                              AccountService accounts, AccessPolicy access) {
        this.accounts = accounts;
        this.access = access;
        this.queries = queries;
        this.transfers = transfers;
        this.idempotentTransfers = idempotentTransfers;
    }

    @Operation(summary = "Transfer money between two accounts (idempotent)",
            description = "Send a unique Idempotency-Key per logical transfer. Retrying with the same key and the same "
                    + "from/to/amount returns the original response with header Idempotent-Replay: true and never "
                    + "moves money twice. Results are kept for 24 h. A failed (500) attempt frees the key for a retry.")
    @ApiResponse(responseCode = "201", description = "Transfer completed (or a replay of it)",
            headers = @Header(name = Idempotency.REPLAY_HEADER, description = "true when this response is a replay"),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = TransferResponse.class)))
    @ApiResponse(responseCode = "400", description = "Missing or invalid Idempotency-Key, or invalid body",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "UNKNOWN_ACCOUNT (stored and replayed like any rejection)",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "IDEMPOTENCY_IN_PROGRESS: the same key is still being processed",
            headers = @Header(name = "Retry-After", description = "Seconds to wait before retrying (1)"),
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Business rejection (e.g. INSUFFICIENT_FUNDS) or IDEMPOTENCY_KEY_REUSED",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping
    public ResponseEntity<String> create(
            @Parameter(in = ParameterIn.HEADER, name = Idempotency.HEADER, required = true,
                    description = "Client-generated unique key for this transfer, e.g. a UUID. "
                            + "Max 64 printable ASCII characters, no spaces.",
                    schema = @Schema(type = "string", maxLength = Idempotency.MAX_LENGTH,
                            example = "7f9c2ba4-e88f-4a2b-9a57-2d1e4f0c5b11"))
            // required = false so a missing header gets our own clear 400 instead of Spring's generic one
            @RequestHeader(name = Idempotency.HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        Idempotency.requireValidKey(idempotencyKey);
        // the money leaves fromAccount: a customer may only send from their own account (toAccount can be anyone)
        if (!access.user().isAdmin()) {
            boolean mine = accounts.find(request.fromAccount()).map(access::ownsOrAdmin).orElse(false);
            if (!mine) {
                throw access.deny("not_your_account");
            }
        }
        IdempotentResponse result = idempotentTransfers.submit(idempotencyKey, request);

        ResponseEntity.BodyBuilder response = ResponseEntity.status(result.httpStatus())
                .contentType(MediaType.parseMediaType(result.contentType()));
        if (result.replay()) {
            response.header(Idempotency.REPLAY_HEADER, "true");
        }
        if (result.httpStatus() == HttpStatus.CREATED.value()) {
            response.location(URI.create("/api/v1/transfers/" + result.transferId()));
        }
        return response.body(result.body());
    }

    @Operation(summary = "Read-only list of transfers, newest first; optional account (from or to) and status filters")
    @GetMapping
    public PageResponse<TransferResponse> list(
            @RequestParam(required = false) @Pattern(regexp = "[A-Za-z0-9-]{1,20}") String account,
            @RequestParam(required = false) TransferStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        access.requireAdmin();
        return queries.list(account, status, page, size);
    }

    @GetMapping("/{id}")
    public TransferResponse get(@PathVariable Long id) {
        var transfer = transfers.get(id);
        // the admin, or a customer who owns the sending or the receiving account
        if (!access.user().isAdmin()) {
            boolean mine = accounts.find(transfer.getFromAccount()).map(access::ownsOrAdmin).orElse(false)
                    || accounts.find(transfer.getToAccount()).map(access::ownsOrAdmin).orElse(false);
            if (!mine) {
                throw access.deny("not_your_transfer");
            }
        }
        return TransferResponse.from(transfer);
    }
}
