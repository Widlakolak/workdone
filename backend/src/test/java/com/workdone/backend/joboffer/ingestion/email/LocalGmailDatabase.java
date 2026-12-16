package com.workdone.backend.joboffer.ingestion.email;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class LocalGmailDatabase {
    private LocalGmailDatabase() {}

    public static DriverManagerDataSource fromEnvironment() {
        int port = Integer.parseInt(required("WORKDONE_GMAIL_DB_PORT"));
        if (port < 1 || port > 65535) throw new IllegalArgumentException();
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + port + "/workdone_gmail_import"
                + "?connectTimeout=5&socketTimeout=30", required("WORKDONE_GMAIL_DB_USER"),
                required("WORKDONE_GMAIL_DB_PASSWORD"));
    }

    static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException();
        return value;
    }
}
