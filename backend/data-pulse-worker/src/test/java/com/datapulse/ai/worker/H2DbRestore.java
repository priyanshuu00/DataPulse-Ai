package com.datapulse.ai.worker;

import org.h2.tools.RunScript;

public class H2DbRestore {
    public static void main(String[] args) {
        try {
            String url = "jdbc:h2:file:D:/Projects/DataPulse Ai/backend/data-pulse-api/.data/db/datapulse_db;MODE=PostgreSQL";
            String script = "D:/Projects/DataPulse Ai/backend/data-pulse-api/.data/db/datapulse_db.h2.sql";
            RunScript.execute(url, "sa", "", script, null, false);
            System.out.println("RESTORE_SUCCESS");
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
