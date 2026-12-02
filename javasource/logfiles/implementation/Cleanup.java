package logfiles.implementation;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * Deletes log lines, day files and day statistics older than the retention.
 * Log lines go with plain SQL in one-hour slices, each in its own short transaction: no objects are loaded,
 * and no table lock is held for long. LogLine has no associations or event handlers, so nothing else needs them.
 * Day files go through Mendix, so their stored files are removed too.
 */
public final class Cleanup {
    private static final Object LOCK = new Object();

    private Cleanup() {
    }

    /** Returns the number of log lines deleted. */
    public static long run(int retentionDays) {
        synchronized (LOCK) {
            long started = System.currentTimeMillis();
            long cutoff = Days.todayStart() - Math.max(1, retentionDays) * Days.DAY;
            long lines = deleteLinesBefore(cutoff);
            IContext ctx = Core.createSystemContext();
            int files = deleteAll(ctx, "//LogFiles.LogDay[Day < " + cutoff + "]");
            deleteAll(ctx, "//LogFiles.LogDayStat[Day < " + cutoff + "]");
            IMendixObject settings = Store.settings(ctx, true);
            settings.setValue(ctx, "LastCleanupAt", new Date());
            settings.setValue(ctx, "LastCleanupLines", lines);
            settings.setValue(ctx, "LastCleanupFiles", files);
            Core.commitWithoutEvents(ctx, settings);
            CaptureEngine.LOG.info("LogFiles cleanup: deleted " + lines + " log lines and " + files + " day files from before "
                    + Days.isoDay(cutoff) + " in " + (System.currentTimeMillis() - started) + " ms.");
            return lines;
        }
    }

    private static int deleteAll(IContext ctx, String xpath) {
        int total = 0;
        while (true) {
            List<IMendixObject> batch = Core.createXPathQuery(xpath).setAmount(100).execute(ctx);
            if (batch.isEmpty()) {
                return total;
            }
            Core.delete(ctx, batch);
            total += batch.size();
        }
    }

    private static long deleteLinesBefore(long cutoff) {
        long total = 0;
        while (true) {
            Long oldest = oldestLine();
            if (oldest == null || oldest >= cutoff) {
                return total;
            }
            long sliceEnd = Math.min(Days.startOf(oldest) + ((oldest - Days.startOf(oldest)) / Days.HOUR + 1) * Days.HOUR, cutoff);
            total += deleteBefore(sliceEnd);
        }
    }

    private static Long oldestLine() {
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        return Core.dataStorage().executeWithConnection(conn -> {
            Sql s = Sql.of(conn);
            try (PreparedStatement ps = conn.prepareStatement("SELECT MIN(" + s.timestamp + ") FROM " + s.table);
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Timestamp ts = rs.getTimestamp(1, utc);
                return ts == null ? null : ts.getTime();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static int deleteBefore(long before) {
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        IContext ctx = Core.createSystemContext();
        ctx.startTransaction();
        try {
            int n = Core.dataStorage().executeWithConnection(ctx, conn -> {
                Sql s = Sql.of(conn);
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + s.table + " WHERE " + s.timestamp + " < ?")) {
                    ps.setTimestamp(1, new Timestamp(before), utc);
                    return ps.executeUpdate();
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            ctx.endTransaction();
            return n;
        } catch (RuntimeException e) {
            ctx.rollbackTransaction();
            throw e;
        }
    }
}
