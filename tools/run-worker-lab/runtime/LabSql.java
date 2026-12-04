import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;

/** Local test client. Credentials arrive in the environment and SQL arrives on stdin. */
public class LabSql {
    public static void main(String[] args) throws Exception {
        String sql = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        try (var connection = DriverManager.getConnection(args[0], args[1], System.getenv("LAB_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            if (statement.execute(sql)) {
                try (var rows = statement.getResultSet()) {
                    while (rows.next()) System.out.println(rows.getString(1));
                }
            }
        }
    }
}
