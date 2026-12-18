package com.paywatch.banking.web;

import com.paywatch.banking.dto.AccountResponse;
import com.paywatch.banking.dto.DepositRequest;
import com.paywatch.banking.dto.DepositResponse;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.StatementLineDto;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.DepositService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/accounts/{accountNumber}")
public class AccountController {

    private static final String ACCOUNT_NUMBER = "[A-Za-z0-9-]{1,20}";

    private final AccountService accounts;
    private final DepositService deposits;

    public AccountController(AccountService accounts, DepositService deposits) {
        this.accounts = accounts;
        this.deposits = deposits;
    }

    @GetMapping
    public AccountResponse get(@PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber) {
        return AccountResponse.from(accounts.get(accountNumber));
    }

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public DepositResponse deposit(@PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber,
                                   @Valid @RequestBody DepositRequest request) {
        return deposits.deposit(accountNumber, request.amount(), request.note());
    }

    @GetMapping("/statement")
    public PageResponse<StatementLineDto> statement(
            @PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return accounts.statement(accountNumber, page, size);
    }
}
