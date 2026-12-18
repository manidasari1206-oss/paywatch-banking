package com.paywatch.notification.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.notification.domain.TransferCompletedEvent;
import com.paywatch.notification.exception.InvalidEventException;
import com.paywatch.notification.service.NotificationProcessor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Parsing and validation rules: what is a poison message (-> InvalidEventException -> DLT) and what is not. */
class TransferEventHandlerTest {

    private NotificationProcessor processor;
    private TransferEventHandler handler;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        processor = mock(NotificationProcessor.class);
        when(processor.process(any())).thenReturn(new NotificationProcessor.Result(false, List.of()));
        handler = new TransferEventHandler(processor, new ObjectMapper(), new SimpleMeterRegistry());
    }

    private String payload(String eventIdJson) {
        return "{" + eventIdJson + "\"transferId\":5,\"fromAccount\":\"ACC-1\",\"toAccount\":\"ACC-2\","
                + "\"amount\":\"12.34\",\"currency\":\"USD\",\"unknownField\":true}";
    }

    @Test
    void validMessageIsProcessedAndUnknownFieldsAreIgnored() {
        assertThat(handler.handle(id.toString(), payload(""))).isTrue();

        ArgumentCaptor<TransferCompletedEvent> event = ArgumentCaptor.forClass(TransferCompletedEvent.class);
        verify(processor).process(event.capture());
        assertThat(event.getValue().eventId()).isEqualTo(id);
        assertThat(event.getValue().amount()).isEqualByComparingTo("12.34");
    }

    @Test
    void eventIdCanComeFromThePayloadWhenTheHeaderIsMissing() {
        assertThat(handler.handle(null, payload("\"eventId\":\"" + id + "\","))).isTrue();
    }

    @Test
    void aDuplicateIsReportedAsNotProcessed() {
        when(processor.process(any())).thenReturn(new NotificationProcessor.Result(true, List.of()));
        assertThat(handler.handle(id.toString(), payload(""))).isFalse();
    }

    @Test
    void poisonMessagesAreInvalidEventsAndNeverReachTheDatabase() {
        assertInvalid(id.toString(), "{not json");
        assertInvalid(id.toString(), "");
        assertInvalid(id.toString(), null);
        assertInvalid(null, payload(""));                                       // no eventId anywhere
        assertInvalid("not-a-uuid", payload(""));
        assertInvalid(id.toString(), payload("\"eventId\":\"" + UUID.randomUUID() + "\","));   // header != payload
        assertInvalid(id.toString(), "{\"fromAccount\":\"ACC-1\"}");            // fields missing
        verify(processor, never()).process(any());
    }

    private void assertInvalid(String header, String payload) {
        assertThatThrownBy(() -> handler.handle(header, payload)).isInstanceOf(InvalidEventException.class);
    }
}
