import java.sql.DriverManager;
import java.util.UUID;

class LabWorkerAvailabilityFixture {
    public static void main(String[] args) throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("LAB_JDBC_URL"),
                System.getenv("LAB_DB_USER"), System.getenv("LAB_DB_PASSWORD"));
             var sql = connection.prepareStatement("""
                     UPDATE lab_runtime.run_workers
                     SET incarnation_id=?,status='STARTING',heartbeat_at=clock_timestamp()
                     WHERE worker_id=? AND status='READY'
                     """)) {
            sql.setObject(1, UUID.randomUUID());
            sql.setString(2, args[0]);
            if (sql.executeUpdate() != 1) throw new IllegalStateException("Expected one ready worker");
        }
    }
}
