package logfiles.implementation;

import java.util.Date;
import java.util.List;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * Once a minute, on the instance that runs scheduled events: keeps today's LogDay, adds up the per-instance
 * counts, writes the file of a finished day, ends expired Debug/Trace levels and sets the daily-limit flag.
 * Also the place the header numbers are read from.
 */
public final class Housekeeping {
    private static final long BUILD_AFTER_MS = 5 * 60 * 1000L;
    private static final long LOST_BUILD_MS = 30 * 60 * 1000L;

    private Housekeeping() {
    }

    public static void run() {
        IContext ctx = Core.createSystemContext();
        long now = System.currentTimeMillis();
        long today = Days.todayStart();
        IMendixObject settings = Store.settings(ctx, true);
        Store.logDayOrCreate(ctx, today);
        TextIndex.ensureInBackground();

        for (IMendixObject day : Core.createXPathQuery("//LogFiles.LogDay[Status = 'Live' or Status = 'Building']").setAmount(100).execute(ctx)) {
            long start = ((Date) day.getValue(ctx, "Day")).getTime();
            if ("Building".equals(day.getValue(ctx, "Status"))) {
                Date began = day.getValue(ctx, "BuildStartedAt");
                if (!DayFiles.isBuilding(start) && (began == null || now - began.getTime() > LOST_BUILD_MS)) {
                    day.setValue(ctx, "Status", "Live"); // the build was lost (restart); it is redone below or next minute
                    Core.commitWithoutEvents(ctx, day);
                }
                continue;
            }
            long[] sum = sums(ctx, start);
            if (sum[0] != Store.longOf(day.getValue(ctx, "LineCount")) || sum[1] != Store.longOf(day.getValue(ctx, "ErrorCount"))
                    || sum[2] != Store.longOf(day.getValue(ctx, "WarningCount"))) {
                day.setValue(ctx, "LineCount", sum[0]);
                day.setValue(ctx, "ErrorCount", sum[1]);
                day.setValue(ctx, "WarningCount", sum[2]);
                Core.commitWithoutEvents(ctx, day);
            }
            if (start + Days.DAY + BUILD_AFTER_MS <= now) {
                DayFiles.buildInBackground(start);
            }
        }

        List<IMendixObject> expired = Core.createXPathQuery("//LogFiles.NodeLevel[Until != empty and Until < " + now + "]").setAmount(500).execute(ctx);
        if (!expired.isEmpty()) {
            Core.delete(ctx, expired);
            CaptureEngine.get().reloadNow();
        }

        long max = Store.longOf(settings.getValue(ctx, "MaxLinesPerDay"));
        boolean limited = max > 0 && sums(ctx, today)[0] >= max;
        if (!Boolean.valueOf(limited).equals(settings.getValue(ctx, "LimitReached"))) {
            settings.setValue(ctx, "LimitReached", limited);
            Core.commitWithoutEvents(ctx, settings);
        }
    }

    /** {lines, errors, warnings, dropped} of all instances for a day. */
    static long[] sums(IContext ctx, long dayStart) {
        long[] sum = new long[4];
        for (IMendixObject s : Store.stats(ctx, dayStart)) {
            sum[0] += Store.longOf(s.getValue(ctx, "Lines"));
            sum[1] += Store.longOf(s.getValue(ctx, "Errors"));
            sum[2] += Store.longOf(s.getValue(ctx, "Warnings"));
            sum[3] += Store.longOf(s.getValue(ctx, "Dropped"));
        }
        return sum;
    }

    /** Fills a LogFiles.Overview object for the page header. */
    public static void fillOverview(IContext userCtx, IMendixObject overview) {
        IContext ctx = Core.createSystemContext();
        long today = Days.todayStart();
        IMendixObject settings = Store.settings(ctx, false);
        long[] t = sums(ctx, today);
        long stored = t[0];
        for (IMendixObject d : Core.createXPathQuery("//LogFiles.LogDay[Day < " + today + "]").setAmount(1000).execute(ctx)) {
            stored += Store.longOf(d.getValue(ctx, "LineCount"));
        }
        boolean enabled = settings == null || Boolean.TRUE.equals(settings.getValue(ctx, "CaptureEnabled"));
        boolean limited = settings != null && Boolean.TRUE.equals(settings.getValue(ctx, "LimitReached"));
        Object retention = Core.getConfiguration().getConstantValue("LogFiles.RetentionDays");
        long days = retention instanceof Number ? ((Number) retention).longValue() : 14;
        overview.setValue(userCtx, "State", !enabled ? "Paused" : limited ? "Limited" : "On");
        overview.setValue(userCtx, "LinesToday", t[0]);
        overview.setValue(userCtx, "ErrorsToday", t[1]);
        overview.setValue(userCtx, "WarningsToday", t[2]);
        overview.setValue(userCtx, "DroppedToday", t[3]);
        overview.setValue(userCtx, "StoredLines", stored);
        overview.setValue(userCtx, "RetentionDays", (int) days);
        overview.setValue(userCtx, "NextCleanupBefore", new Date(today + Days.DAY - days * Days.DAY));
        if (settings != null) {
            overview.setValue(userCtx, "LastCleanupAt", settings.getValue(ctx, "LastCleanupAt"));
            overview.setValue(userCtx, "LastCleanupLines", settings.getValue(ctx, "LastCleanupLines"));
            overview.setValue(userCtx, "LastCleanupFiles", settings.getValue(ctx, "LastCleanupFiles"));
        }
    }
}
