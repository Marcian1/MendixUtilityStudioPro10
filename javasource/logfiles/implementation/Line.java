package logfiles.implementation;

/** One captured log line on its way to the database. Immutable, small, created on the logging path. */
final class Line {
    final long timestamp;
    final int severity;
    final String node;
    final String message;
    final Throwable cause;

    Line(long timestamp, int severity, String node, String message, Throwable cause) {
        this.timestamp = timestamp;
        this.severity = severity;
        this.node = node;
        this.message = message;
        this.cause = cause;
    }

    /** Rough memory weight in characters, used to cap the queue by size and not only by count. */
    int weight() {
        return 64 + node.length() + message.length() + (cause == null ? 0 : 2000);
    }
}
