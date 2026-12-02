package logfiles.implementation;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

import com.mendix.core.Core;

/**
 * Makes "search in message" fast on PostgreSQL. Mendix turns contains() into ILIKE '%text%', which reads every
 * row of the time window. A trigram index (extension pg_trgm) answers it from the index instead: a rare word over
 * 14 days of 5 million lines went from 8.6 s to 2 ms in the local test.
 *
 * Built once, in the background, with CREATE INDEX CONCURRENTLY so writing is never blocked. Other databases, a
 * database that does not allow the extension, or the constant LogFiles.FastTextSearch = false: nothing happens and
 * search still works, only slower for rare words over long windows.
 */
final class TextIndex {
    static final String MESSAGE_INDEX = "logfiles_logline_message_trgm";
    static final String NODE_INDEX = "logfiles_logline_node_trgm";
    private static final AtomicBoolean TRIED = new AtomicBoolean();

    private TextIndex() {
    }

    /** At most once per runtime start, on its own thread. */
    static void ensureInBackground() {
        Object on = Core.getConfiguration().getConstantValue("LogFiles.FastTextSearch");
        if (Boolean.FALSE.equals(on) || !TRIED.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(TextIndex::ensure, "LogFiles-textindex");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void ensure() {
        try {
            Core.dataStorage().executeWithConnection(conn -> {
                try {
                    run(conn);
                } catch (SQLException e) {
                    CaptureEngine.LOG.info("LogFiles could not create its text-search index (search still works, slower for rare words): " + e.getMessage());
                }
                return null;
            });
        } catch (RuntimeException e) {
            CaptureEngine.LOG.info("LogFiles could not create its text-search index: " + e.getMessage());
        }
    }

    private static void run(Connection conn) throws SQLException {
        String product = conn.getMetaData().getDatabaseProductName();
        if (product == null || !product.toLowerCase().contains("postgres")) {
            return;
        }
        Sql s = Sql.of(conn);
        build(conn, MESSAGE_INDEX, s.table, s.message);
        build(conn, NODE_INDEX, s.table, s.node);
    }

    private static void build(Connection conn, String name, String table, String column) throws SQLException {
        if (exists(conn, name)) {
            return;
        }
        boolean autoCommit = conn.getAutoCommit();
        if (!autoCommit) {
            conn.commit();
            conn.setAutoCommit(true); // CONCURRENTLY cannot run inside a transaction
        }
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
            long started = System.currentTimeMillis();
            CaptureEngine.LOG.info("LogFiles is building its text-search index " + name + " in the background; writing goes on meanwhile.");
            st.execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS " + name + " ON " + table + " USING gin (" + column + " gin_trgm_ops)");
            CaptureEngine.LOG.info("LogFiles text-search index " + name + " ready in " + (System.currentTimeMillis() - started) / 1000 + " s.");
        } finally {
            if (!autoCommit) {
                conn.setAutoCommit(false);
            }
        }
    }

    /** True when a valid index with our name exists (an interrupted CONCURRENTLY build leaves an invalid one: dropped and redone). */
    private static boolean exists(Connection conn, String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT i.indisvalid FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                if (rs.getBoolean(1)) {
                    return true;
                }
            }
        }
        boolean autoCommit = conn.getAutoCommit();
        try (Statement st = conn.createStatement()) {
            if (!autoCommit) {
                conn.commit();
                conn.setAutoCommit(true);
            }
            st.execute("DROP INDEX CONCURRENTLY IF EXISTS " + name);
        } finally {
            if (!autoCommit) {
                conn.setAutoCommit(false);
            }
        }
        return false;
    }
}
