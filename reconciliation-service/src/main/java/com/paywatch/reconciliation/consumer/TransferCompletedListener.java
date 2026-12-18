package com.paywatch.reconciliation.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Entry point for transfers.completed (consumer group reconciliation-service, independent of notification-service).
 * The offset is acknowledged ONLY after the handler returned, i.e. after the database commit.
 * If anything throws, the offset is not committed and the error handler (KafkaConfig) takes over.
 */
@Component
public class TransferCompletedListener {

    public static final String LISTENER_ID = "recon-transfer-completed-listener";

    private static final Logger log = LoggerFactory.getLogger(TransferCompletedListener.class);

    private final ReceivedEventHandler handler;

    public TransferCompletedListener(ReceivedEventHandler handler) {
        this.handler = handler;
    }

    @KafkaListener(id = LISTENER_ID, topics = Topics.TRANSFERS_COMPLETED, groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        EventHeaders.bind(record);
        try {
            handler.handle(record);
            ack.acknowledge();   // MANUAL_IMMEDIATE: the offset is committed to Kafka right now
            log.info("event=OFFSET_COMMITTED topic={} partition={} offset={} nextOffset={}",
                    record.topic(), record.partition(), record.offset(), record.offset() + 1);
        } finally {
            EventHeaders.clear();
        }
    }
}
