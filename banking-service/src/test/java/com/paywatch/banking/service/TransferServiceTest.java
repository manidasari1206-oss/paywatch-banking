package com.paywatch.banking.service;

import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.logging.TransactionEventLogger;
import com.paywatch.banking.repository.TransferRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.paywatch.banking.metrics.TransferMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The facade: it must record rejected/failed attempts and translate exceptions. */
class TransferServiceTest {

    private TransferProcessor processor;
    private TransferAttemptRecorder recorder;
    private TransferService service;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final TransferRequest request = new TransferRequest("ACC-1", "ACC-2", new BigDecimal("50.00"), "note");

    @BeforeEach
    void setUp() {
        processor = mock(TransferProcessor.class);
        recorder = mock(TransferAttemptRecorder.class);
        service = new TransferService(processor, recorder, mock(TransferRepository.class), mock(TransactionEventLogger.class),
                new TransferMetrics(registry));
    }

    private static Transfer withId(Transfer t, long id) {
        ReflectionTestUtils.setField(t, "id", id);
        return t;
    }

    @Test
    void rejectionIsRecordedAndCarriesTheAttemptId() {
        when(processor.process(any(), any(), any(), any(), any(), any()))
                .thenThrow(new BusinessRejectionException(RejectReason.INSUFFICIENT_FUNDS, "available 1.00, requested 50.00"));
        when(recorder.recordRejected(any(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(withId(Transfer.rejected("ACC-1", "ACC-2", new BigDecimal("50.00"), "note", "x"), 42L));

        Throwable t = catchThrowable(() -> service.transfer(request));

        assertThat(t).isInstanceOf(BusinessRejectionException.class);
        assertThat(((BusinessRejectionException) t).getTransferId()).isEqualTo(42L);
        verify(recorder).recordRejected(eq("ACC-1"), eq("ACC-2"), eq(new BigDecimal("50.00")), eq("note"),
                contains("INSUFFICIENT_FUNDS"), any(), any());
        verify(recorder, never()).recordFailed(any(), any(), any(), any(), any(), any(), any());
        assertThat(count("rejected")).isEqualTo(1);
        assertThat(count("completed")).isZero();
    }

    @Test
    void unexpectedErrorIsRecordedAsFailedAndWrapped() {
        when(processor.process(any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("boom"));
        when(recorder.recordFailed(any(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(withId(Transfer.failed("ACC-1", "ACC-2", new BigDecimal("50.00"), "note", "x"), 7L));

        Throwable t = catchThrowable(() -> service.transfer(request));

        assertThat(t).isInstanceOf(OperationFailedException.class).hasCauseInstanceOf(IllegalStateException.class);
        assertThat(((OperationFailedException) t).getTransferId()).isEqualTo(7L);
        verify(recorder).recordFailed(eq("ACC-1"), eq("ACC-2"), any(), any(), contains("IllegalStateException"), any(), any());
        assertThat(count("failed")).isEqualTo(1);
    }

    @Test
    void completedTransferIsCounted() {
        when(processor.process(any(), any(), any(), any(), any(), any()))
                .thenReturn(withId(Transfer.failed("ACC-1", "ACC-2", new BigDecimal("50.00"), "note", "x"), 1L));

        service.transfer(request);

        assertThat(count("completed")).isEqualTo(1);
        assertThat(count("rejected")).isZero();
    }

    private double count(String result) {
        return registry.get("transfers").tag("result", result).counter().count();
    }

    @Test
    void ifRecordingTheAttemptFailsTheOriginalErrorStillSurfaces() {
        when(processor.process(any(), any(), any(), any(), any(), any()))
                .thenThrow(new BusinessRejectionException(RejectReason.SAME_ACCOUNT, "same"));
        when(recorder.recordRejected(any(), any(), any(), any(), anyString(), any(), any())).thenThrow(new RuntimeException("db down"));

        Throwable t = catchThrowable(() -> service.transfer(request));

        assertThat(t).isInstanceOf(BusinessRejectionException.class);
        assertThat(((BusinessRejectionException) t).getTransferId()).isNull();
    }
}
