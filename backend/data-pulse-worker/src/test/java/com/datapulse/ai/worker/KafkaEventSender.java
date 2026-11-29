package com.datapulse.ai.worker;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

public class KafkaEventSender {

    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("Usage: KafkaEventSender <topic> <key> <payloadOrFilePath>");
            System.exit(1);
        }
        String topic = args[0];
        String key = args[1];

        // Rejoin remaining arguments in case the path or payload was split on spaces
        StringBuilder sb = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            if (i > 2) sb.append(" ");
            sb.append(args[i]);
        }
        String payloadOrPath = sb.toString();

        String payload = payloadOrPath;
        try {
            Path p = Paths.get(payloadOrPath);
            if (Files.isRegularFile(p)) {
                payload = Files.readString(p);
            }
        } catch (Exception ignored) {}

        if (payload != null && payload.startsWith("\uFEFF")) {
            payload = payload.substring(1);
        }

        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:9092");
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());

        try (Producer<String, String> producer = new KafkaProducer<>(props)) {
            producer.send(new ProducerRecord<>(topic, key, payload)).get();
            System.out.println("SENT_SUCCESS");
            System.exit(0);
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(2);
        }
    }
}
