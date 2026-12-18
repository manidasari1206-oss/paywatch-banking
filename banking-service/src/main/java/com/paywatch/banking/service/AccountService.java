package com.paywatch.banking.service;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.StatementLineDto;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.repository.AccountRepository;
import com.paywatch.banking.repository.CustomerRepository;
import com.paywatch.banking.repository.JournalLineRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final AccountRepository accounts;
    private final CustomerRepository customers;
    private final JournalLineRepository lines;

    public AccountService(AccountRepository accounts, CustomerRepository customers, JournalLineRepository lines) {
        this.accounts = accounts;
        this.customers = customers;
        this.lines = lines;
    }

    @Transactional
    public Account open(Long customerId, String currency) {
        if (!customers.existsById(customerId)) {
            throw new BusinessRejectionException(RejectReason.CUSTOMER_NOT_FOUND, "Customer " + customerId + " not found");
        }
        String number = "ACC-" + accounts.nextAccountSequence();
        Account saved = accounts.save(new Account(number, customerId, currency));
        log.info("event=ACCOUNT_OPENED account={} customerId={} currency={}", number, customerId, currency);
        return saved;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<Account> find(String accountNumber) {
        return accounts.findByAccountNumber(accountNumber);
    }

    @Transactional(readOnly = true)
    public Account get(String accountNumber) {
        return accounts.findByAccountNumber(accountNumber).orElseThrow(() -> unknown(accountNumber));
    }

    /** Read-only: all accounts of one customer (404 if the customer does not exist). */
    @Transactional(readOnly = true)
    public java.util.List<Account> forCustomer(Long customerId) {
        if (!customers.existsById(customerId)) {
            throw new BusinessRejectionException(RejectReason.CUSTOMER_NOT_FOUND, "Customer " + customerId + " not found");
        }
        return accounts.findByCustomerIdOrderById(customerId);
    }

    @Transactional(readOnly = true)
    public PageResponse<StatementLineDto> statement(String accountNumber, int page, int size) {
        Account account = get(accountNumber);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return PageResponse.from(lines.findStatement(account.getId(), PageRequest.of(Math.max(page, 0), safeSize)));
    }

    static BusinessRejectionException unknown(String accountNumber) {
        return new BusinessRejectionException(RejectReason.UNKNOWN_ACCOUNT, "Account " + accountNumber + " not found");
    }
}
