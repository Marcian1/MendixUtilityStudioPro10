package logfiles.implementation;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * The one thread that writes captured lines: up to 2,000 per transaction, so the database sees a few
 * transactions per second at most, never one per line. Also keeps this instance's per-day statistics row.
 */
final class LineWriter {
    private static final int BATCH = 2000;
    private static final long LINGER_MS = 250;
    /** After a full batch (a backlog), pause so the app's own requests get the CPU and the database first. */
    private static final long YIELD_MS = 100;
    private static final long STATS_EVERY_MS = 5000;
    private static final int MAX_STACK = 32_000;

    private final CaptureEngine engine;
    /** day start -> {lines, errors, warnings} written and not yet added to the day's statistics row. */
    private final Map<Long, long[]> pending = new HashMap<>();
    private long lastStats = System.currentTimeMillis();
    private long lastWarning;

    private volatile long written;
    private volatile long failed;
    private volatile long batches;
    private volatile long writeMillis;
    private volatile boolean jdbc = true;
    private volatile long idMillis;
    private volatile long sqlMillis;

    LineWriter(CaptureEngine engine) {
        this.engine = engine;
    }

    void start() {
        Thread t = new Thread(this::loop, "LogFiles-writer");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    String status() {
        long b = batches;
        return "path=" + (jdbc ? "jdbc" : "objects") + " written=" + written + " failed=" + failed + " batches=" + b + " avgBatchMs=" + (b == 0 ? 0 : writeMillis / b) + " idMs=" + idMillis + " sqlMs=" + sqlMillis;
    }

    private void loop() {
        List<Line> batch = new ArrayList<>(BATCH);
        while (true) {
            try {
                Line first = engine.queue.poll(1, TimeUnit.SECONDS);
                if (first != null) {
                    batch.add(first);
                    if (engine.queue.size() < BATCH / 4) {
                        Thread.sleep(LINGER_MS);
                    }
                    engine.queue.drainTo(batch, BATCH - 1);
                    long chars = 0;
                    for (Line l : batch) {
                        chars += l.weight();
                    }
                    engine.queuedChars.addAndGet(-chars);
                    boolean full = batch.size() >= BATCH;
                    write(batch);
                    batch.clear();
                    if (full) {
                        Thread.sleep(YIELD_MS);
                    }
                }
                if (System.currentTimeMillis() - lastStats >= STATS_EVERY_MS) {
                    flushStats();
                    lastStats = System.currentTimeMillis();
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                batch.clear();
                warn("LogFiles writer hit an error and goes on: " + t);
            }
        }
    }

    private void write(List<Line> batch) {
        long start = System.currentTimeMillis();
        boolean ok = jdbc ? writeJdbc(batch) : writeObjects(batch);
        if (!ok) {
            return;
        }
        for (Line l : batch) {
            long[] c = pending.computeIfAbsent(Days.startOf(l.timestamp), k -> new long[3]);
            c[0]++;
            if (l.severity >= Levels.ERROR) {
                c[1]++;
            } else if (l.severity == Levels.WARNING) {
                c[2]++;
            }
        }
        written += batch.size();
        batches++;
        writeMillis += System.currentTimeMillis() - start;
    }

    /**
     * Fast path: one JDBC batch insert per transaction, about ten times the speed of committing objects.
     * The ids still come from Mendix (Core.instantiate reserves them), so the rows are ordinary Mendix objects.
     * LogLine has no associations, no event handlers and no system members, so nothing else has to be kept in step.
     * On any failure the batch is written the Mendix way and the slow path is used from then on.
     */
    private boolean writeJdbc(List<Line> batch) {
        IContext ctx = Core.createSystemContext();
        int n = batch.size();
        long t0 = System.currentTimeMillis();
        long[] ids = new long[n];
        String[] msgs = new String[n];
        String[] stacks = new String[n];
        for (int i = 0; i < n; i++) {
            Line l = batch.get(i);
            ids[i] = Core.instantiate(ctx, "LogFiles.LogLine").getId().toLong();
            msgs[i] = message(l);
            stacks[i] = l.cause == null ? null : stack(l.cause);
        }
        long t1 = System.currentTimeMillis();
        idMillis += t1 - t0;
        java.util.Calendar utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        ctx.startTransaction();
        try {
            Core.dataStorage().executeWithConnection(ctx, conn -> {
                Sql s = Sql.of(conn);
                String sql = "INSERT INTO " + s.table + " (" + s.id + ", " + s.timestamp + ", " + s.severity + ", " + s.level + ", " + s.node
                        + ", " + s.message + ", " + s.stack + ", " + s.instance + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
                try (java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (int i = 0; i < n; i++) {
                        Line l = batch.get(i);
                        ps.setLong(1, ids[i]);
                        ps.setTimestamp(2, new java.sql.Timestamp(l.timestamp), utc);
                        ps.setInt(3, l.severity);
                        ps.setString(4, Levels.name(l.severity));
                        ps.setString(5, l.node.length() > 200 ? l.node.substring(0, 200) : l.node);
                        ps.setString(6, msgs[i]);
                        ps.setString(7, stacks[i]);
                        ps.setString(8, engine.instance);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    return null;
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            ctx.endTransaction();
            sqlMillis += System.currentTimeMillis() - t1;
            return true;
        } catch (RuntimeException e) {
            ctx.rollbackTransaction();
            jdbc = false;
            CaptureEngine.LOG.warn("LogFiles switches to the slower object writer: the batch insert failed with " + e);
            return writeObjects(batch);
        }
    }

    /** Slow path: Mendix objects committed in one transaction. */
    private boolean writeObjects(List<Line> batch) {
        IContext ctx = Core.createSystemContext();
        List<IMendixObject> rows = new ArrayList<>(batch.size());
        for (Line l : batch) {
            IMendixObject o = Core.instantiate(ctx, "LogFiles.LogLine");
            o.setValue(ctx, "Timestamp", new Date(l.timestamp));
            o.setValue(ctx, "Severity", l.severity);
            o.setValue(ctx, "Level", Levels.name(l.severity));
            o.setValue(ctx, "Node", l.node.length() > 200 ? l.node.substring(0, 200) : l.node);
            o.setValue(ctx, "Message", message(l));
            if (l.cause != null) {
                o.setValue(ctx, "Stack", stack(l.cause));
            }
            o.setValue(ctx, "Instance", engine.instance);
            rows.add(o);
        }
        ctx.startTransaction();
        try {
            Core.commitWithoutEvents(ctx, rows);
            ctx.endTransaction();
            return true;
        } catch (RuntimeException e) {
            ctx.rollbackTransaction();
            failed += batch.size();
            warn("LogFiles could not write " + batch.size() + " log lines: " + e);
            return false;
        }
    }

    private static String message(Line l) {
        return l.message.isEmpty() && l.cause != null ? String.valueOf(l.cause) : l.message;
    }

    /** Adds what was written (and dropped) since the last time to this instance's row per day. */
    private void flushStats() {
        Set<Long> days = new HashSet<>(pending.keySet());
        days.addAll(engine.droppedDays());
        for (Long day : days) {
            long[] c = pending.remove(day);
            long dropped = engine.takeDropped(day);
            if (c == null) {
                c = new long[3];
            }
            if (c[0] == 0 && dropped == 0) {
                continue;
            }
            try {
                IContext ctx = Core.createSystemContext();
                IMendixObject stat = Store.ownStat(ctx, day, engine.instance);
                if (stat == null) {
                    stat = Core.instantiate(ctx, "LogFiles.LogDayStat");
                    stat.setValue(ctx, "Day", new Date(day));
                    stat.setValue(ctx, "Instance", engine.instance);
                }
                stat.setValue(ctx, "Lines", Store.longOf(stat.getValue(ctx, "Lines")) + c[0]);
                stat.setValue(ctx, "Errors", Store.longOf(stat.getValue(ctx, "Errors")) + c[1]);
                stat.setValue(ctx, "Warnings", Store.longOf(stat.getValue(ctx, "Warnings")) + c[2]);
                stat.setValue(ctx, "Dropped", Store.longOf(stat.getValue(ctx, "Dropped")) + dropped);
                stat.setValue(ctx, "UpdatedAt", new Date());
                Core.commitWithoutEvents(ctx, stat);
            } catch (RuntimeException e) {
                long[] back = pending.computeIfAbsent(day, k -> new long[3]);
                back[0] += c[0];
                back[1] += c[1];
                back[2] += c[2];
                warn("LogFiles could not update the day statistics: " + e);
            }
        }
    }

    private static String stack(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > MAX_STACK ? s.substring(0, MAX_STACK) + "\n… (cut)" : s;
    }

    /** At most one warning a minute, and on our own node, which is never captured. */
    private void warn(String text) {
        long now = System.currentTimeMillis();
        if (now - lastWarning > 60_000) {
            lastWarning = now;
            CaptureEngine.LOG.warn(text);
        }
    }
}
