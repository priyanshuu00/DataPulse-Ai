package com.datapulse.ai.worker;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.kafka.test.EmbeddedKafkaZKBroker;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class StandaloneKafkaBroker {
    public static void main(String[] args) {
        try {
            int port = 9092;
            if (args.length > 0) {
                port = Integer.parseInt(args[0]);
            }
            System.out.println("Starting Embedded Kafka on port " + port + "...");
            EmbeddedKafkaZKBroker broker = new EmbeddedKafkaZKBroker(1, true, 2);
            broker.kafkaPorts(port);
            broker.afterPropertiesSet();

            // Safely ensure topics exist without crashing if clients auto-created them
            try (AdminClient admin = AdminClient.create(Collections.singletonMap(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:" + port))) {
                List<NewTopic> newTopics = Arrays.asList(
                    new NewTopic("datapulse.datasets.events", 2, (short) 1),
                    new NewTopic("datapulse.datasets.events.DLT", 2, (short) 1)
                );
                admin.createTopics(newTopics).all().get(5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Topic already exists or was auto-created by reconnecting clients
            }

            System.out.println("EMBEDDED_KAFKA_READY_ON_PORT_" + port);
            System.out.flush();

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("Shutting down Embedded Kafka...");
                try {
                    broker.destroy();
                } catch (Exception ignored) {}
            }));

            Thread.sleep(Long.MAX_VALUE);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
