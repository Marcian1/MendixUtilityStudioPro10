package logfiles.implementation;

/** One captured log line on its way to the database. Immutable, small, created on the logging path. */
final class Line {
    final long timestamp;
    final int severity;
    final String node;
    final String message;
    /** Bounded stack text, or null. */
    final String stack;

    Line(long timestamp, int severity, String node, String message, String stack) {
        this.timestamp = timestamp;
        this.severity = severity;
        this.node = node;
        this.message = message;
        this.stack = stack;
    }

    /** Rough memory weight in characters, used to cap the queue by size and not only by count. */
    int weight() {
        return 64 + node.length() + message.length() + (stack == null ? 0 : stack.length());
    }

    private static final int MAX_FRAMES = 40;
    private static final int MAX_CAUSES = 5;
    private static final int MAX_STACK_CHARS = 8_000;

    /** Exception text with at most 40 frames per exception and 5 causes, cut at 8,000 characters. Cheap and bounded. */
    static String stackText(Throwable t) {
        StringBuilder b = new StringBuilder(512);
        int depth = 0;
        for (Throwable c = t; c != null && depth < MAX_CAUSES && b.length() < MAX_STACK_CHARS; c = c.getCause(), depth++) {
            if (depth > 0) {
                b.append("Caused by: ");
            }
            b.append(c).append('\n');
            StackTraceElement[] frames = c.getStackTrace();
            for (int i = 0; i < frames.length && i < MAX_FRAMES && b.length() < MAX_STACK_CHARS; i++) {
                b.append("\tat ").append(frames[i]).append('\n');
            }
            if (frames.length > MAX_FRAMES) {
                b.append("\t... ").append(frames.length - MAX_FRAMES).append(" more\n");
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return b.length() > MAX_STACK_CHARS ? b.substring(0, MAX_STACK_CHARS) + "\n… (cut)" : b.toString();
    }
}
