package logfiles.implementation;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * Writes one day of log lines, from all instances in time order, into the LogDay's file.
 * Rows are streamed from the database into a temporary file, so memory stays flat whatever the day's size.
 * Builds run one at a time on their own thread.
 */
public final class DayFiles {
    private static final ExecutorService BUILDER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LogFiles-dayfile");
        t.setDaemon(true);
        return t;
    });
    private static final Set<Long> IN_PROGRESS = ConcurrentHashMap.newKeySet();
    private static final int FETCH = 2000;

    private DayFiles() {
    }

    static boolean isBuilding(long dayStart) {
        return IN_PROGRESS.contains(dayStart);
    }

    /** Marks the day as Building and builds its file in the background. Does nothing if it is being built here. */
    public static void buildInBackground(long dayStart) {
        if (!IN_PROGRESS.add(dayStart)) {
            return;
        }
        try {
            IContext ctx = Core.createSystemContext();
            IMendixObject day = Store.logDayOrCreate(ctx, dayStart);
            day.setValue(ctx, "Status", "Building");
            day.setValue(ctx, "BuildStartedAt", new Date());
            Core.commitWithoutEvents(ctx, day);
            BUILDER.submit(() -> {
                try {
                    build(dayStart);
                } finally {
                    IN_PROGRESS.remove(dayStart);
                }
            });
        } catch (RuntimeException e) {
            IN_PROGRESS.remove(dayStart);
            throw e;
        }
    }

    private static void build(long dayStart) {
        long started = System.currentTimeMillis();
        long until = Math.min(started, dayStart + Days.DAY);
        long[] counts = new long[3];
        File tmp = null;
        try {
            tmp = File.createTempFile("logfiles-" + Days.isoDay(dayStart) + "-", ".txt", Core.getConfiguration().getTempPath());
            try (Writer w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8), 1 << 16)) {
                final Writer out = w;
                Core.dataStorage().executeWithConnection(conn -> {
                    stream(conn, dayStart, dayStart + Days.DAY, out, counts);
                    return null;
                });
            }
            IContext ctx = Core.createSystemContext();
            IMendixObject day = Store.logDayOrCreate(ctx, dayStart);
            try (InputStream in = new FileInputStream(tmp)) {
                Core.storeFileDocumentContent(ctx, day, "app-log-" + Days.isoDay(dayStart) + ".txt", in);
            }
            day.setValue(ctx, "LineCount", counts[0]);
            day.setValue(ctx, "ErrorCount", counts[1]);
            day.setValue(ctx, "WarningCount", counts[2]);
            day.setValue(ctx, "Status", dayStart + Days.DAY <= started ? "Ready" : "Live");
            day.setValue(ctx, "FileUntil", new Date(until));
            day.setValue(ctx, "Note", "");
            Core.commitWithoutEvents(ctx, day);
            CaptureEngine.LOG.info("LogFiles wrote the file for " + Days.isoDay(dayStart) + ": " + counts[0] + " lines, "
                    + (tmp.length() / 1024) + " KB in " + (System.currentTimeMillis() - started) + " ms.");
        } catch (Throwable t) {
            CaptureEngine.LOG.warn("LogFiles could not write the file for " + Days.isoDay(dayStart) + ": " + t);
            try {
                IContext ctx = Core.createSystemContext();
                IMendixObject day = Store.logDayOrCreate(ctx, dayStart);
                day.setValue(ctx, "Status", "Failed");
                String note = String.valueOf(t);
                day.setValue(ctx, "Note", note.length() > 500 ? note.substring(0, 500) : note);
                Core.commitWithoutEvents(ctx, day);
            } catch (RuntimeException ignored) {
                // nothing more to do
            }
        } finally {
            if (tmp != null && !tmp.delete()) {
                tmp.deleteOnExit();
            }
        }
    }

    private static void stream(Connection conn, long from, long to, Writer out, long[] counts) {
        Sql s = Sql.of(conn);
        String sql = "SELECT " + s.timestamp + ", " + s.severity + ", " + s.node + ", " + s.instance + ", " + s.message + ", " + s.stack
                + " FROM " + s.table + " WHERE " + s.timestamp + " >= ? AND " + s.timestamp + " < ? ORDER BY " + s.timestamp + ", " + s.id;
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        try {
            boolean autoCommit = conn.getAutoCommit();
            if (autoCommit) {
                conn.setAutoCommit(false); // PostgreSQL only streams with a cursor inside a transaction
            }
            try (PreparedStatement ps = conn.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                ps.setFetchSize(FETCH);
                ps.setTimestamp(1, new Timestamp(from), utc);
                ps.setTimestamp(2, new Timestamp(to), utc);
                try (ResultSet rs = ps.executeQuery()) {
                    StringBuilder line = new StringBuilder(256);
                    while (rs.next()) {
                        Timestamp ts = rs.getTimestamp(1, utc);
                        int sev = rs.getInt(2);
                        line.setLength(0);
                        line.append(Days.lineTime(ts == null ? 0 : ts.getTime())).append(' ');
                        pad(line, Levels.name(sev).toUpperCase(), 9);
                        pad(line, nz(rs.getString(3)), 24);
                        line.append('[').append(nz(rs.getString(4))).append("] ").append(nz(rs.getString(5))).append('\n');
                        String stack = rs.getString(6);
                        if (stack != null && !stack.isEmpty()) {
                            for (String st : stack.split("\r?\n")) {
                                line.append("    ").append(st).append('\n');
                            }
                        }
                        out.write(line.toString());
                        counts[0]++;
                        if (sev >= Levels.ERROR) {
                            counts[1]++;
                        } else if (sev == Levels.WARNING) {
                            counts[2]++;
                        }
                    }
                }
            } finally {
                if (autoCommit) {
                    conn.rollback();
                    conn.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void pad(StringBuilder b, String s, int width) {
        b.append(s);
        for (int i = s.length(); i < width; i++) {
            b.append(' ');
        }
        if (s.length() >= width) {
            b.append(' ');
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
