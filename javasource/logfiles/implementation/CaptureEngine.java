package logfiles.implementation;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.mendix.core.Core;
import com.mendix.logging.ILogNode;
import com.mendix.logging.LogLevel;
import com.mendix.logging.LogMessage;
import com.mendix.logging.LogSubscriber;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * Captures the runtime log of this instance into LogFiles.LogLine.
 *
 * The logging path only does cheap checks and puts the line in a bounded queue; one background thread writes
 * batches to the database. When the queue is full a line is dropped and counted: the app never waits for the log.
 * Levels are per node and only for this subscriber, so a node at Debug here does not change what the platform
 * log (stdout, the cloud portal) receives. Settings are read again every 30 seconds, so every instance follows a
 * change made on any of them.
 */
public final class CaptureEngine {
    static final ILogNode LOG = Core.getLogger("LogFiles");
    static final String OWN_NODE = "LogFiles";
    /** Not "LogFiles": the runtime keys subscriber settings by name, and that is our log node's name. */
    private static final String SUBSCRIBER = "LogFilesCapture";
    /** The table prefix in SQL text: query logs about our own writes are never captured (that would feed itself). */
    private static final String OWN_TABLES = "logfiles$";
    private static final int QUEUE_LINES = 50_000;
    /** About 64 MB of text at most waits in memory. */
    private static final long QUEUE_CHARS = 32L * 1024 * 1024;
    static final int MAX_MESSAGE = 16_000;
    /** Hard daily ceiling for ALL severities, as a multiple of MaxLinesPerDay (the soft limit only stops lines below Warning). */
    private static final long HARD_FACTOR = 2;
    private static final long RELOAD_SECONDS = 30;
    private static final long SEEN_NODES_SECONDS = 60;
    private volatile int savedNodeCount = -1;

    private static final CaptureEngine INSTANCE = new CaptureEngine();

    final String instance = hostName();
    final ArrayBlockingQueue<Line> queue = new ArrayBlockingQueue<>(QUEUE_LINES);
    final AtomicLong queuedChars = new AtomicLong();
    /** Lines dropped per day start (queue full), taken by the writer for the day statistics. */
    final Map<Long, AtomicLong> droppedPerDay = new ConcurrentHashMap<>();
    /** Every node this subscriber was ever attached to; the runtime has no API to list nodes. */
    private final Set<ILogNode> knownNodes = ConcurrentHashMap.newKeySet();
    /** Lines accepted since the last settings read; added to dbToday for the daily limit. */
    private final AtomicLong acceptedSinceReload = new AtomicLong();
    private final AtomicLong droppedTotal = new AtomicLong();

    private volatile boolean enabled;
    private volatile boolean limited;
    private volatile long maxPerDay = 2_000_000;
    /** Lines of all instances today as stored in the day statistics at the last settings read (survives restarts). */
    private volatile long dbToday;
    private volatile long today = Days.todayStart();
    private volatile LogLevel defaultLevel = LogLevel.INFO;
    private volatile Map<String, LogLevel> nodeLevels = Collections.emptyMap();

    private LogSubscriber subscriber;
    private boolean registered;
    private ScheduledExecutorService control;
    private LineWriter writer;

    private CaptureEngine() {
    }

    public static CaptureEngine get() {
        return INSTANCE;
    }

    /**
     * Starts capture on this instance. Never throws: a failure here must not stop the app's startup, and the minute job
     * calls it again. Each part (writer, subscriber, timers) is created once, so a half-finished start is continued by
     * the next call and never doubles the writer or the subscriber.
     */
    public synchronized void start() {
        try {
            if (control != null) {
                reloadNow();
                return;
            }
            try {
                reload();
            } catch (Throwable t) {
                LOG.warn("LogFiles could not read its settings at start, using the defaults until the next try: " + t);
            }
            if (writer == null) {
                LineWriter w = new LineWriter(this);
                w.start();
                writer = w;
            }
            if (subscriber == null) {
                // Registered at INFO so the runtime attaches it to every existing node (at NONE it attaches to none, and
                // there is no API to list nodes); applyLevels then sets each node to the level wanted.
                subscriber = new LogSubscriber(SUBSCRIBER, LogLevel.INFO) {
                    @Override
                    public void processMessage(LogMessage message) {
                        try {
                            onLog(message);
                        } catch (Throwable t) {
                            // never let the log path fail
                        }
                    }
                };
            }
            if (!registered) {
                Core.registerLogSubscriber(subscriber);
                registered = true;
            }
            applyLevels();
            ScheduledExecutorService c = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "LogFiles-control");
                t.setDaemon(true);
                return t;
            });
            c.scheduleWithFixedDelay(this::reloadSafely, RELOAD_SECONDS, RELOAD_SECONDS, TimeUnit.SECONDS);
            c.scheduleWithFixedDelay(this::saveSeenNodesSafely, 20, SEEN_NODES_SECONDS, TimeUnit.SECONDS);
            control = c; // last: only a complete start counts as started
            LOG.info("LogFiles capture started on " + instance + " (" + (enabled ? "on, default level " + defaultLevel : "off") + ", "
                    + knownNodes.size() + " log nodes).");
        } catch (Throwable t) {
            LOG.warn("LogFiles capture could not start completely, it is tried again within a minute: " + t);
        }
    }

    /** Reads the settings again and applies them now, on this instance. Others follow within 30 seconds. */
    public synchronized void reloadNow() {
        reload();
        applyLevels();
    }

    /**
     * Re-reads the settings one second from now. Called from a microflow: its own commit is only visible to
     * other transactions after the microflow ends, so reading at once would still see the old values.
     */
    public void reloadSoon() {
        ScheduledExecutorService c = control;
        if (c == null) {
            start();
            return;
        }
        c.schedule(this::reloadSafely, 1, TimeUnit.SECONDS);
    }

    // ---- logging path: keep it cheap ---------------------------------------------------------------

    private void onLog(LogMessage m) {
        if (!enabled || m == null || m.node == null) {
            return;
        }
        int severity = Levels.severity(m.level);
        if (severity < 0) {
            return;
        }
        String node = m.node.name();
        if (OWN_NODE.equals(node)) {
            return;
        }
        long ts = m.timestamp > 0 ? m.timestamp : System.currentTimeMillis();
        if (ts >= today + Days.DAY) {
            rollDay(ts);
        }
        if (limited && severity < Levels.WARNING) {
            return;
        }
        String text = m.message == null ? "" : String.valueOf(m.message);
        if ((node.startsWith("ConnectionBus") || node.startsWith("DataStorage")) && text.indexOf(OWN_TABLES) >= 0) {
            return;
        }
        if (text.length() > MAX_MESSAGE) {
            text = text.substring(0, MAX_MESSAGE) + " … (cut, " + text.length() + " characters)";
        }
        long max = maxPerDay;
        if (max > 0) {
            long soFar = dbToday + acceptedSinceReload.get();
            if (severity < Levels.WARNING && soFar >= max) {
                limited = true;
                return;
            }
            // Warnings and errors pass the daily limit, but not without bound: an error loop must not fill the database
            // (it is the app's own). From HARD_FACTOR times the limit on, everything is dropped and counted.
            if (soFar >= max * HARD_FACTOR) {
                limited = true;
                countDropped(ts);
                return;
            }
        }
        // The Throwable itself is never kept: it can reference a large object graph and a deep stack. A bounded text is.
        String stack = m.cause == null ? null : Line.stackText(m.cause);
        if (text.isEmpty() && m.cause != null) {
            text = String.valueOf(m.cause);
        }
        Line line = new Line(ts, severity, node, text, stack);
        int w = line.weight();
        if (queuedChars.get() + w > QUEUE_CHARS || !queue.offer(line)) {
            countDropped(ts);
            return;
        }
        queuedChars.addAndGet(w);
        acceptedSinceReload.incrementAndGet();
    }

    private void countDropped(long ts) {
        droppedTotal.incrementAndGet();
        droppedPerDay.computeIfAbsent(Days.startOf(ts), k -> new AtomicLong()).incrementAndGet();
    }

    private synchronized void rollDay(long ts) {
        if (ts < today + Days.DAY) {
            return;
        }
        today = Days.startOf(ts);
        acceptedSinceReload.set(0);
        dbToday = 0;
        limited = false;
    }

    // ---- settings ----------------------------------------------------------------------------------

    private void reloadSafely() {
        try {
            reload();
            applyLevels();
        } catch (Throwable t) {
            LOG.warn("LogFiles could not read its settings, keeping the previous ones: " + t);
        }
    }

    private void reload() {
        IContext ctx = Core.createSystemContext();
        IMendixObject settings = Store.settings(ctx, false);
        boolean on = settings == null || Boolean.TRUE.equals(settings.getValue(ctx, "CaptureEnabled"));
        LogLevel def = settings == null ? LogLevel.INFO : Levels.fromName(settings.getValue(ctx, "DefaultLevel"), LogLevel.INFO);
        Long max = settings == null ? null : settings.getValue(ctx, "MaxLinesPerDay");
        Map<String, LogLevel> levels = new HashMap<>();
        long now = System.currentTimeMillis();
        for (IMendixObject nl : Store.all(ctx, "LogFiles.NodeLevel", 1000)) {
            String node = nl.getValue(ctx, "Node");
            java.util.Date until = nl.getValue(ctx, "Until");
            LogLevel level = Levels.fromName(nl.getValue(ctx, "Level"), null);
            if (node != null && !node.trim().isEmpty() && level != null && (until == null || until.getTime() > now)) {
                levels.put(node.trim(), level);
            }
        }
        long stored = Store.linesOfDay(ctx, today);
        this.defaultLevel = def;
        this.nodeLevels = levels;
        this.maxPerDay = max == null ? 0 : max;
        this.dbToday = stored;
        this.acceptedSinceReload.set(0);
        this.limited = this.maxPerDay > 0 && stored >= this.maxPerDay;
        this.enabled = on;
    }

    /** Subscribes to every node at the level wanted for it. Changing a level elsewhere (admin API) is undone here. */
    private void applyLevels() {
        LogSubscriber s = subscriber;
        if (s == null) {
            return;
        }
        LogLevel def = enabled ? defaultLevel : LogLevel.NONE;
        Map<String, LogLevel> levels = nodeLevels;
        // While off, new nodes still attach at CRITICAL (nothing is kept: onLog returns at once), so they stay known.
        s.setAutoSubscribeLevel(enabled ? defaultLevel : LogLevel.CRITICAL);
        Map<ILogNode, LogLevel> current = new HashMap<>(s.getSubscriptions());
        knownNodes.addAll(current.keySet());
        for (String name : levels.keySet()) {
            knownNodes.add(Core.getLogger(name));
        }
        for (ILogNode node : knownNodes) {
            String name = node.name();
            LogLevel want = !enabled || OWN_NODE.equals(name) ? LogLevel.NONE : levels.getOrDefault(name, def);
            if (current.get(node) != want) {
                node.subscribe(s, want);
            }
        }
    }

    private void saveSeenNodesSafely() {
        try {
            LogSubscriber s = subscriber;
            if (s == null) {
                return;
            }
            if (knownNodes.size() == savedNodeCount) {
                return;
            }
            Set<String> names = new HashSet<>();
            for (ILogNode n : knownNodes) {
                if (!OWN_NODE.equals(n.name())) {
                    names.add(n.name());
                }
            }
            Store.saveSeenNodes(Core.createSystemContext(), names);
            savedNodeCount = knownNodes.size();
        } catch (Throwable t) {
            LOG.debug("LogFiles could not save the node names: " + t);
        }
    }

    // ---- for the writer and the overview ------------------------------------------------------------

    long takeDropped(long dayStart) {
        AtomicLong a = droppedPerDay.get(dayStart);
        return a == null ? 0 : a.getAndSet(0);
    }

    List<Long> droppedDays() {
        return new ArrayList<>(droppedPerDay.keySet());
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isLimited() {
        return limited;
    }

    public long droppedSinceStart() {
        return droppedTotal.get();
    }

    public String status() {
        return "enabled=" + enabled + " limited=" + limited + " queue=" + queue.size() + " queuedChars=" + queuedChars.get()
                + " dbToday=" + dbToday + " acceptedSinceReload=" + acceptedSinceReload.get() + " dropped=" + droppedTotal.get()
                + (writer == null ? "" : " " + writer.status());
    }

    private static String hostName() {
        try {
            String h = System.getenv("HOSTNAME");
            if (h != null && !h.isEmpty()) {
                return h;
            }
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "instance";
        }
    }
}
