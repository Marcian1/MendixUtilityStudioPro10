package logfiles.implementation;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;

/** Day arithmetic. A log day is a UTC calendar day, the same on every instance whatever its time zone. */
public final class Days {
    public static final long DAY = 24L * 60 * 60 * 1000;
    public static final long HOUR = 60L * 60 * 1000;
    private static final DateTimeFormatter ISO_DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter LINE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private Days() {
    }

    public static long startOf(long millis) {
        return Math.floorDiv(millis, DAY) * DAY;
    }

    public static long todayStart() {
        return startOf(System.currentTimeMillis());
    }

    public static Date date(long millis) {
        return new Date(millis);
    }

    public static String isoDay(long dayStart) {
        return ISO_DAY.format(Instant.ofEpochMilli(dayStart));
    }

    public static String lineTime(long millis) {
        return LINE_TIME.format(Instant.ofEpochMilli(millis));
    }
}
