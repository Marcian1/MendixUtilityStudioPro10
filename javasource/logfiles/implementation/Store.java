package logfiles.implementation;

import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/** Small database helpers on the LogFiles entities. DateTime values go into XPath as epoch milliseconds. */
final class Store {
    private Store() {
    }

    static List<IMendixObject> all(IContext ctx, String entity, int max) {
        return Core.createXPathQuery("//" + entity).setAmount(max).execute(ctx);
    }

    static IMendixObject first(IContext ctx, String xpath) {
        List<IMendixObject> found = Core.createXPathQuery(xpath).setAmount(1).execute(ctx);
        return found.isEmpty() ? null : found.get(0);
    }

    /** The single Settings object; created with its defaults when asked to and missing. */
    static IMendixObject settings(IContext ctx, boolean create) {
        IMendixObject s = first(ctx, "//LogFiles.Settings");
        if (s != null || !create) {
            return s;
        }
        s = Core.instantiate(ctx, "LogFiles.Settings");
        s.setValue(ctx, "DefaultLevel", "Info");
        Core.commitWithoutEvents(ctx, s);
        return s;
    }

    static IMendixObject logDay(IContext ctx, long dayStart) {
        return first(ctx, "//LogFiles.LogDay[Day = " + dayStart + "]");
    }

    static IMendixObject logDayOrCreate(IContext ctx, long dayStart) {
        IMendixObject d = logDay(ctx, dayStart);
        if (d != null) {
            return d;
        }
        d = Core.instantiate(ctx, "LogFiles.LogDay");
        d.setValue(ctx, "Day", new Date(dayStart));
        d.setValue(ctx, "Status", "Live");
        d.setValue(ctx, "Name", "app-log-" + Days.isoDay(dayStart) + ".txt");
        Core.commitWithoutEvents(ctx, d);
        return d;
    }

    static List<IMendixObject> stats(IContext ctx, long dayStart) {
        return Core.createXPathQuery("//LogFiles.LogDayStat[Day = " + dayStart + "]").setAmount(500).execute(ctx);
    }

    static IMendixObject ownStat(IContext ctx, long dayStart, String instance) {
        List<IMendixObject> found = Core.createXPathQuery("//LogFiles.LogDayStat[Day = " + dayStart + "][Instance = $i]")
                .setVariable("i", instance).setAmount(1).execute(ctx);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Lines of all instances for the day, as stored in the day statistics. */
    static long linesOfDay(IContext ctx, long dayStart) {
        long sum = 0;
        for (IMendixObject s : stats(ctx, dayStart)) {
            sum += longOf(s.getValue(ctx, "Lines"));
        }
        return sum;
    }

    /** Adds the node names that are not stored yet. */
    static void saveSeenNodes(IContext ctx, Set<String> names) {
        if (names.isEmpty()) {
            return;
        }
        Set<String> known = new HashSet<>();
        for (IMendixObject s : all(ctx, "LogFiles.SeenNode", 5000)) {
            known.add(s.getValue(ctx, "Name"));
        }
        List<IMendixObject> created = new java.util.ArrayList<>();
        for (String n : names) {
            if (!known.contains(n) && n.length() <= 200) {
                IMendixObject o = Core.instantiate(ctx, "LogFiles.SeenNode");
                o.setValue(ctx, "Name", n);
                created.add(o);
            }
        }
        if (!created.isEmpty()) {
            Core.commitWithoutEvents(ctx, created);
        }
    }

    static long longOf(Object v) {
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    static <T> List<T> orEmpty(List<T> l) {
        return l == null ? Collections.emptyList() : l;
    }
}
