package com.datapulse.ai.worker;

import java.sql.Connection;
import java.sql.DriverManager;

public class H2SocketLockTest {
    public static void main(String[] args) {
        String url = "jdbc:h2:file:D:/Projects/DataPulse Ai/backend/data-pulse-api/.data/db/datapulse_db;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;AUTO_SERVER=TRUE";
        try (Connection conn = DriverManager.getConnection(url, "sa", "")) {
            System.out.println("H2_DATAPULSE_DB_SUCCESS: " + conn.getMetaData().getDatabaseProductVersion());
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
