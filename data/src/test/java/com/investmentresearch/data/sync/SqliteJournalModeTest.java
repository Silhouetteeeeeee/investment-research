package com.investmentresearch.data.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** sqlite-jdbc 把 URL 上的 journal_mode 当成 PRAGMA。生产配置依赖这个行为。 */
class SqliteJournalModeTest {
    @Test
    void journal_mode_wal_in_the_jdbc_url_is_applied(@TempDir Path dir) throws Exception {
        String url =
                "jdbc:sqlite:file:"
                        + dir.resolve("app.db").toAbsolutePath().toString().replace('\\', '/')
                        + "?busy_timeout=5000&journal_mode=WAL";
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                ResultSet mode = statement.executeQuery("pragma journal_mode")) {
            assertThat(mode.next()).isTrue();
            assertThat(mode.getString(1)).isEqualToIgnoringCase("wal");
        }
    }
}
