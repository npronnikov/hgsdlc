import java.sql.DriverManager;

class LabDatabaseSetup {
    public static void main(String[] args) throws Exception {
        String observer = System.getenv("LAB_OBSERVER_PASSWORD");
        if (!observer.matches("[a-f0-9]+")) throw new IllegalArgumentException("Expected generated hex password");
        try (var connection = DriverManager.getConnection(args[0], "worker_lab", System.getenv("LAB_DB_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE hgsdlc_worker_lab");
            sql.execute("CREATE ROLE lab_observer LOGIN PASSWORD '" + observer + "'");
        }
        try (var connection = DriverManager.getConnection(args[1], "worker_lab", System.getenv("LAB_DB_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("ALTER DEFAULT PRIVILEGES GRANT SELECT ON TABLES TO lab_observer");
        }
    }
}
