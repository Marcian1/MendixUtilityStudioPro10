package logfiles.implementation;

import java.sql.Connection;
import java.sql.SQLException;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.meta.IMetaObject;

/** Table and column names of LogFiles.LogLine as the runtime created them, quoted for the connected database. */
final class Sql {
    final String table;
    final String id;
    final String timestamp;
    final String severity;
    final String level;
    final String node;
    final String instance;
    final String message;
    final String stack;

    private Sql(Connection conn) throws SQLException {
        String q = conn.getMetaData().getIdentifierQuoteString();
        if (q == null || q.trim().isEmpty()) {
            q = "";
        }
        IMetaObject meta = Core.getMetaObject("LogFiles.LogLine");
        table = q + Core.getDatabaseTableName(meta) + q;
        id = q + "id" + q;
        timestamp = col(q, meta, "Timestamp");
        severity = col(q, meta, "Severity");
        level = col(q, meta, "Level");
        node = col(q, meta, "Node");
        instance = col(q, meta, "Instance");
        message = col(q, meta, "Message");
        stack = col(q, meta, "Stack");
    }

    static Sql of(Connection conn) {
        try {
            return new Sql(conn);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String col(String q, IMetaObject meta, String attr) {
        return q + Core.getDatabaseColumnName(meta.getMetaPrimitive(attr)) + q;
    }
}
