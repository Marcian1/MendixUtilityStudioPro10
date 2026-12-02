package logfiles.implementation;

import com.mendix.logging.LogLevel;

/** Maps between the runtime's log levels, the LogFiles.LogLevel enumeration and the numeric severity. */
final class Levels {
    static final String[] NAMES = { "Trace", "Debug", "Info", "Warning", "Error", "Critical" };
    static final int WARNING = 3;
    static final int ERROR = 4;

    private Levels() {
    }

    /** 0 Trace … 5 Critical, or -1 for NONE. */
    static int severity(LogLevel level) {
        if (level == null) {
            return -1;
        }
        switch (level) {
            case TRACE: return 0;
            case DEBUG: return 1;
            case INFO: return 2;
            case WARNING: return 3;
            case ERROR: return 4;
            case CRITICAL: return 5;
            default: return -1;
        }
    }

    /** The runtime level for an enumeration value name ("Debug"), or the fallback when empty or unknown. */
    static LogLevel fromName(String name, LogLevel fallback) {
        if (name == null) {
            return fallback;
        }
        switch (name) {
            case "Trace": return LogLevel.TRACE;
            case "Debug": return LogLevel.DEBUG;
            case "Info": return LogLevel.INFO;
            case "Warning": return LogLevel.WARNING;
            case "Error": return LogLevel.ERROR;
            case "Critical": return LogLevel.CRITICAL;
            default: return fallback;
        }
    }

    static String name(int severity) {
        return severity >= 0 && severity < NAMES.length ? NAMES[severity] : "Info";
    }
}
