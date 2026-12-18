package com.paywatch.banking.service;

import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.TransferResponse;
import com.paywatch.banking.repository.TransferRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only listing of transfers for the web UI. Moves no money and writes nothing. */
@Service
public class TransferQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final TransferRepository transfers;

    public TransferQueryService(TransferRepository transfers) {
        this.transfers = transfers;
    }

    /** Newest first. {@code account} matches transfers going out of OR into that account; both filters are optional. */
    @Transactional(readOnly = true)
    public PageResponse<TransferResponse> list(String account, TransferStatus status, int page, int size) {
        PageRequest paging = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "id"));
        var result = account == null
                ? (status == null ? transfers.findAll(paging) : transfers.findByStatus(status, paging))
                : (status == null ? transfers.findByAccount(account, paging)
                                  : transfers.findByAccountAndStatus(account, status, paging));
        return PageResponse.from(result.map(TransferResponse::from));
    }
}
