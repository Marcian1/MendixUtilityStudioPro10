# LogFiles: application logs you can search and download, inside the app

Status 2026-12-02: **built and tested locally** (Mendix 10.24.23, PostgreSQL). Module `LogFiles` in this project,
package `exports/LogFiles.mpk`. The first draft and mockup are in `mockup/` (kept for reference; the live stylesheet
is `themesource/logfiles/web/main.scss`).

For Mendix for Private Cloud and any setup where you cannot download the platform log: the module captures the
runtime log itself and gives a TechAdmin:
* a search page;
* one downloadable text file per day;
* per-node Debug/Trace that switches itself off;
* a daily line limit;
* cleanup after 14 days.

## Install in another app

1. Import `LogFiles.mpk`. Needs only platform modules: Atlas_Core layouts and the Data widgets package. If the
   app has another Data widgets version, use Studio Pro's **Update all widgets** once (CE0463 otherwise).
2. Call **`LogFiles.ASU_LogFiles`** from the app's after-startup microflow. Every instance must run it; a
   scheduled event only runs on one instance.
3. Give the module role **`LogFiles.Admin`** to TechAdmin only: the log holds user names and SAML claims.
4. Add page **`LogFiles.Logs`** to the TechAdmin navigation.
5. Optional constants:
   * `LogFiles.RetentionDays` (default 14);
   * `LogFiles.FastTextSearch` (default true: on PostgreSQL it builds trigram indexes and needs the `pg_trgm` extension).

## How it works

```
runtime log ─> LogFilesCapture subscriber (each instance, own level per node, never the platform log's)
               │ cheap checks only; drops its own SQL logs (no feedback loop)
               ▼
             bounded queue (50,000 lines / ~64 MB; full = line dropped and counted, the app never waits)
               │ writer thread, low priority: JDBC batch insert of up to 2,000 lines per transaction,
               │ short pause after a full batch so the app's own requests come first
               ▼
             LogFiles.LogLine (indexed on Timestamp; trigram indexes on Message and Node on PostgreSQL)
SE_Housekeeping (every minute, one instance): today's LogDay, day totals, expires Debug/Trace levels,
                daily-limit flag, writes the file of a finished day (00:05 UTC)
SE_Cleanup (01:00 UTC): deletes lines, day files and day totals older than RetentionDays
```

## Measured locally (laptop: app, PostgreSQL and browser on one machine)

| What | Result |
|---|---|
| Cost on the logging thread | not measurable: Mendix hands lines to subscribers on its own thread (log call ≈1–3 µs, capture on or off) |
| Debug on one node | 5,000 Debug lines captured, **0** reached the platform log |
| Write speed | ~4,000 lines/s sustained with both indexes (~10,000/s without). The 2 M/day limit is 23/s on average |
| Extreme burst | 200,000 lines in 0.45 s: 64,000 kept, 136,000 dropped and counted, app unaffected |
| App requests while the writer clears a 45,000-line backlog | p50 23 → 24 ms, p95 25 → 44 ms |
| Search, 5.3 M lines, 14 days, Info and up | 50 ms |
| Search for a rare word in the message, 14 days | 15.8 s without the trigram index → **38 ms** with it |
| Search for a rare node, 14 days | 2 s → 1.3 ms with the node index |
| Errors only, 14 days | 28 ms |
| Day file, 312,500 lines (44 MB) | 1.6–3.6 s, streamed (flat memory) |
| Cleanup of one day (312,499 lines + file) | 2.1 s, deleted in 1-hour slices |
| Disk | ~230 bytes per line + ~110 bytes for the two trigram indexes |

## Pages
- **Search**:
  - time window (15 min to 14 days, or custom) and "level and above";
  - every column sorts and filters: Time by day, Level exact value, Node and Message contains (Level sorts by name);
  - **Export to Excel**: all rows matching the window, level and column filters, in the chosen order (not only the
    loaded ones), built in the browser by `DataWidgets.Export_To_Excel`. Narrow the window for very large sets:
    Excel holds about 1 million rows;
  - newest first, Load more (no total count: that is the slow query on millions of rows);
  - row click shows the full line and stack trace.
- **Day files**:
  - one row per UTC day with lines, errors, warnings and file size;
  - Download, plus Build file for today.
- **Settings**:
  - per-node Debug/Trace for 1, 2, 4, 8, 12, 16 or 24 hours, or 2, 5, 14 or 30 days;
  - capture on/off;
  - level for all nodes;
  - maximum lines per day (above it only Warning and higher);
  - retention with Clean up now;
  - per-node levels: any node name, also one that has not logged yet. Debug/Trace end after 1 hour to 30 days.

## Known limits
- Not tested with two instances at once locally (the design keeps per-instance counters in separate rows).
- Lines logged before `ASU_LogFiles` runs (early startup) and lines still in the queue at shutdown are not captured.
- Security level of this project is Off, so the module role's access rules were checked by mx check, not by a login.
- On other databases than PostgreSQL there is no trigram index: searching message text over long windows is slower.
