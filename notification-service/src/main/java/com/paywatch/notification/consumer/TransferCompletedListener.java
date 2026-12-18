package com.paywatch.notification.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Entry point for messages on transfers.completed.
 * The offset is acknowledged ONLY after the handler returned, i.e. after the database commit.
 * If anything throws, the offset is not committed and the error handler (KafkaConfig) takes over.
 */
@Component
public class TransferCompletedListener {

    public static final String LISTENER_ID = "transfer-completed-listener";

    private static final Logger log = LoggerFactory.getLogger(TransferCompletedListener.class);

    private final TransferEventHandler handler;

    public TransferCompletedListener(TransferEventHandler handler) {
        this.handler = handler;
    }

    @KafkaListener(id = LISTENER_ID, topics = Topics.TRANSFERS_COMPLETED, groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        EventHeaders.bind(record);
        try {
            log.info("event=EVENT_RECEIVED topic={} partition={} offset={} eventId={} key={}",
                    record.topic(), record.partition(), record.offset(),
                    EventHeaders.get(record, EventHeaders.EVENT_ID), record.key());

            handler.handle(EventHeaders.get(record, EventHeaders.EVENT_ID), record.value());

            ack.acknowledge();   // MANUAL_IMMEDIATE: the offset is committed to Kafka right now
            log.info("event=OFFSET_COMMITTED topic={} partition={} offset={} nextOffset={}",
                    record.topic(), record.partition(), record.offset(), record.offset() + 1);
        } finally {
            EventHeaders.clear();
        }
    }
}
