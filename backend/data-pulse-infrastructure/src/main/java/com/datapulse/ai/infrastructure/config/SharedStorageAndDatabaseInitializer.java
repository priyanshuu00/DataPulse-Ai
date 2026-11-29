package com.datapulse.ai.infrastructure.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class SharedStorageAndDatabaseInitializer {

    private static final Logger log = LoggerFactory.getLogger(SharedStorageAndDatabaseInitializer.class);

    public static void initialize(String[] args) {
        try {
            if (args != null) {
                for (String arg : args) {
                    if (arg != null && arg.startsWith("--spring.servlet.multipart.max-file-size=")) {
                        String val = arg.substring("--spring.servlet.multipart.max-file-size=".length());
                        System.setProperty("SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE", val);
                    }
                    if (arg != null && arg.startsWith("--spring.servlet.multipart.max-request-size=")) {
                        String val = arg.substring("--spring.servlet.multipart.max-request-size=".length());
                        System.setProperty("SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE", val);
                    }
                }
            }

            String envFileSize = System.getenv("SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE");
            String propFileSize = System.getProperty("SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE");
            String propDotFileSize = System.getProperty("spring.servlet.multipart.max-file-size");
            String effectiveFileSize = envFileSize != null && !envFileSize.isBlank() ? envFileSize :
                    (propFileSize != null && !propFileSize.isBlank() ? propFileSize : propDotFileSize);
            if (effectiveFileSize != null && !effectiveFileSize.isBlank()) {
                System.setProperty("spring.servlet.multipart.max-file-size", effectiveFileSize);
                System.setProperty("SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE", effectiveFileSize);
                log.info("Configured persistent multipart max-file-size: {}", effectiveFileSize);
            }

            String envReqSize = System.getenv("SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE");
            String propReqSize = System.getProperty("SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE");
            String propDotReqSize = System.getProperty("spring.servlet.multipart.max-request-size");
            String effectiveReqSize = envReqSize != null && !envReqSize.isBlank() ? envReqSize :
                    (propReqSize != null && !propReqSize.isBlank() ? propReqSize : propDotReqSize);
            if (effectiveReqSize != null && !effectiveReqSize.isBlank()) {
                System.setProperty("spring.servlet.multipart.max-request-size", effectiveReqSize);
                System.setProperty("SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE", effectiveReqSize);
                log.info("Configured persistent multipart max-request-size: {}", effectiveReqSize);
            }

            Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
            Path dataDir = null;

            if (current.endsWith(Paths.get("backend", "data-pulse-api")) || current.getFileName().toString().equals("data-pulse-api")) {
                dataDir = current.resolve(".data");
            } else if (current.endsWith(Paths.get("backend", "data-pulse-worker")) || current.getFileName().toString().equals("data-pulse-worker")) {
                dataDir = current.getParent().resolve("data-pulse-api").resolve(".data");
            } else if (current.endsWith(Paths.get("backend")) || current.getFileName().toString().equals("backend")) {
                dataDir = current.resolve("data-pulse-api").resolve(".data");
            } else if (Files.exists(current.resolve("backend").resolve("data-pulse-api"))) {
                dataDir = current.resolve("backend").resolve("data-pulse-api").resolve(".data");
            } else {
                Path search = current;
                while (search != null) {
                    if (Files.exists(search.resolve("backend").resolve("data-pulse-api"))) {
                        dataDir = search.resolve("backend").resolve("data-pulse-api").resolve(".data");
                        break;
                    }
                    if (Files.exists(search.resolve("data-pulse-api"))) {
                        dataDir = search.resolve("data-pulse-api").resolve(".data");
                        break;
                    }
                    search = search.getParent();
                }
            }

            if (dataDir == null) {
                dataDir = current.resolve(".data");
            }

            Path dbDir = dataDir.resolve("db");
            Path storageDir = dataDir.resolve("storage");
            Files.createDirectories(dbDir);
            Files.createDirectories(storageDir);

            // Resilient stale H2 lock cleaner for AUTO_SERVER=TRUE mode:
            // If datapulse_db.lock.db exists from an abrupt process termination (SIGKILL),
            // verify whether the server socket recorded inside the lock file is actually alive.
            // If dead/unreachable, safely delete the stale lock file so H2 starts cleanly.
            Path lockFile = dbDir.resolve("datapulse_db.lock.db");
            if (Files.exists(lockFile)) {
                try {
                    java.util.List<String> lines = Files.readAllLines(lockFile);
                    String serverAddress = null;
                    for (String line : lines) {
                        if (line.startsWith("server=")) {
                            serverAddress = line.substring("server=".length()).trim().replace("\\:", ":");
                            break;
                        }
                    }
                    boolean serverAlive = false;
                    if (serverAddress != null && serverAddress.contains(":")) {
                        String[] parts = serverAddress.split(":");
                        String host = parts[0];
                        int port = Integer.parseInt(parts[1]);
                        try (java.net.Socket s = new java.net.Socket()) {
                            s.connect(new java.net.InetSocketAddress(host, port), 300);
                            serverAlive = true;
                        } catch (Exception notRunning) {
                            serverAlive = false;
                        }
                    }
                    if (!serverAlive) {
                        Files.deleteIfExists(lockFile);
                        log.info("Cleaned up stale orphaned H2 lock file pointing to dead server {}: {}", serverAddress, lockFile);
                    } else {
                        log.info("Active H2 AUTO_SERVER detected at {}", serverAddress);
                    }
                } catch (Exception ex) {
                    log.warn("Could not check H2 lock file: {}", ex.getMessage());
                }
            }

            // Expose canonical storage path so MinIO local fallback and controllers use the exact same directory
            System.setProperty("datapulse.storage.path", storageDir.toAbsolutePath().toString());

            // If SPRING_DATASOURCE_URL is NOT supplied by environment or property, set canonical persistent H2 file URL
            String envUrl = System.getenv("SPRING_DATASOURCE_URL");
            String propUrl = System.getProperty("spring.datasource.url");
            if ((envUrl == null || envUrl.isBlank()) && (propUrl == null || propUrl.isBlank())) {
                String dbFileCanonical = dbDir.resolve("datapulse_db").toAbsolutePath().toString().replace("\\", "/");
                String h2Url = "jdbc:h2:file:" + dbFileCanonical + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;AUTO_SERVER=TRUE";
                System.setProperty("spring.datasource.url", h2Url);
                System.setProperty("SPRING_DATASOURCE_URL", h2Url);
                log.info("Configured persistent H2 file datasource: {}", h2Url);
            } else {
                log.info("Using user-configured datasource URL (PostgreSQL / override active)");
            }
        } catch (Exception ex) {
            log.error("Failed to initialize persistent storage and database directories", ex);
        }
    }
}
