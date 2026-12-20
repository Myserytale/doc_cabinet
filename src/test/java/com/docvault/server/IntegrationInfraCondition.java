package com.docvault.server;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;

/**
 * JUnit 5 condition that enables full-stack integration tests only when
 * DocVault's PostgreSQL database and Elasticsearch instance are reachable.
 */
public final class IntegrationInfraCondition {

    private IntegrationInfraCondition() {}

    public static boolean isAvailable() {
        return isElasticsearchReachable() && isDatabaseReachable();
    }

    private static boolean isElasticsearchReachable() {
        String uri = System.getenv().getOrDefault("DOCVAULT_ELASTICSEARCH_URIS", "http://localhost:9200");
        try {
            java.net.URI parsed = java.net.URI.create(uri);
            String host = parsed.getHost() != null ? parsed.getHost() : "localhost";
            int port = parsed.getPort() > 0 ? parsed.getPort() : 9200;
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 1000);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isDatabaseReachable() {
        String url = System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/docvault");
        String user = System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "docvault");
        String pass = System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", "docvaultpassword");
        DriverManager.setLoginTimeout(2);
        try (Connection ignored = DriverManager.getConnection(url, user, pass)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
