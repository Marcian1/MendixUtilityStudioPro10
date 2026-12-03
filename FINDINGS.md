
## 2026-11-20 FlowScope: memory-per-flow experiment, grid and detail popup

- **Per-thread allocation cannot be read from FlowScope's hooks.** Measured on Mendix 10.24 / JDK 21: the
  MicroflowEngine log subscriber runs on `Thread-0` and the IProfiler database hook on `ProfileUtil-N`; the
  request itself runs on `JettyServer-N`. `ThreadMXBean.getThreadAllocatedBytes` is per thread, so neither hook
  can read it for the flow. `IProfiler.enterRuntime` was never called, and a `UserActionListener` registered
  through `Core.getListenersRegistry()` never fired. Experiment code was removed again.
- Local run without PostgreSQL: `./mxcli run --local --db-type hsqldb --detach`. Security is effectively off
  locally (only the Anonymous user exists), the demo-user login fails with "unknown user" and is not needed.
- Executions overview is now a Data grid 2 (sort + per-column filters) with a detail popup
  (`FlowScope.Execution_Detail`); `IsExpanded` and `NAN_ToggleExpanded` dropped.
- Regression caught by testing: `RunWriter` still set `IsExpanded` after the attribute was dropped, which made
  every save fail silently (nothing captured). Fixed.
- Verified in the running app: detail popup scrolls, sorting asc/desc on Duration, text filter on Microflow,
  Playground scenarios captured (fast one correctly not). Number and date filters not clicked through.
- Heap start/end/delta removed (grid column, detail fact, attributes, capture code): the value was the whole JVM's
  heap and misled. Capture re-verified afterwards (PLAY_Slow captured). Overview, detail popup and Playground
  restyled in `themesource/flowscope/web/main.scss` only; no widget or feature removed.

## 2026-11-20 MemoryWatch: heap-pressure notes saved for later reading

- New module `MemoryWatch` (Java in `javasource/memorywatch/implementation`, MDL in `mdlsource/20-24`, tests in
  `tests/memorywatch.test.mdl`). When the old generation is still above a threshold after a GC (JVM collection
  usage threshold on the old pool), it saves one `MemoryEvent`: heap level, the microflows running, and the
  threads that allocated most in the last minute. A per-minute memory floor is saved from GC notifications.
- The running flows come from FlowScope's microflow log hook (`CaptureEngine.runningFlows()`, read by reflection,
  so FlowScope stays optional). With FlowScope capture off the event says "unknown", not "none".
- Found by testing: a heap notification arrives after the collection, so a flow that allocates and ends in
  between was missing. FlowScope now also reports flows finished in the last 3 s, marked "Finished just before".
- Found by testing: allocation per thread must include threads born since the last sample and the part since the
  last 10 s tick, or the busiest thread of a fresh spike is missed.
- The project has one after-startup slot (FlowScope's). MemoryWatch is started by a scheduled event every
  minute that re-applies the saved settings, so after a restart it is on within a minute.
- Verified in the running app (G1 Old Gen, 8 GB): single flow, two flows at once (innocent plus guilty),
  big Mendix object list, leak steps (floor), churn (busy thread, 40 GB allocated, no event), debounce, kill
  switch, FlowScope off, test event, settings applied on save. Microflow tests: 5 pass (use
  `--db-type hsqldb --app-port 9081 --admin-port 9091 --serve-port 7544`, with the dev app stopped).
- Lint score fell from 61 to 48 because the new module carries the same convention warnings as the others
  (no business keys, create/delete grants, Java calls with rollback handling in playground flows).
- Not measured: overhead under real load. The sampler reads allocation counters every 10 s without stack traces.
- Heap delta restored on request (`mdlsource/15`, `16`; Java capture code back in `CaptureEngine`/`RunState`/`RunBuilder`/
  `RunWriter`). Still the whole JVM's heap, so the detail tile is labelled "JVM heap, start to end". Adding the Data
  grid column via `ALTER PAGE` with `filter name { numberfilter }` wrapped the filter in a container and the grid
  showed "filter widget must be placed inside the column" errors at runtime (check passed): put `numberfilter` directly
  in the column instead. ALTER scripts 15/16 are not idempotent (re-exec fails on existing attributes).
  Verified in the running app: column shows 19 MB for SAMPLE_RunFlow, detail popup shows "87 to 106 MB (19)",
  ascending sort works. Number filter on the new column not clicked through.

## 2026-12-02 LogFiles: in-app log capture, search, day files, 14-day cleanup

- New reusable module `LogFiles` (Java in `javasource/logfiles/implementation`, MDL in `mdlsource/30-33`, playground in
  `mdlsource/34` (MyFirstModule, not part of the module), docs and measurements in `LogFiles/README.md`, package
  `exports/LogFiles.mpk`). App glue: `MyFirstModule.ASU_App` is now the after-startup flow (calls FlowScope's and LogFiles').
- A `LogSubscriber` created at level NONE is attached to no node, and the runtime has no API to list nodes: register it at
  INFO, keep the nodes from `getSubscriptions()`, then set each node with `ILogNode.subscribe(sub, level)`. A node's level
  for our subscriber does not change the platform log (5,000 Debug lines captured, 0 in runtime.log).
- Mendix delivers log lines to subscribers on its own thread: capture adds no measurable cost to the logging thread.
- `Core.commitWithoutEvents` of LogLine objects wrote ~3,100 lines/s; a JDBC batch insert with ids from `Core.instantiate`
  ~10,000/s. Mendix's `contains()` is `ILIKE '%x%'`: a rare word over 14 days of 5.3 M rows took 15.8 s, with a pg_trgm GIN
  index 38 ms. The module builds it with CREATE INDEX CONCURRENTLY (writes go on, verified).
- A Java action that re-reads settings inside the calling microflow sees the old values (the microflow's commit is not
  visible yet): reload one second later (`reloadSoon`).
- Bugs found by testing and fixed: daily limit reset by a restart (now from stored day totals), non-localized day shown
  one day early with `formatDateTimeUTC` (use `formatDateTime`), node picker could not offer a node that never logged
  (now free text plus suggestions).
- Import test: `LogFiles.mpk` into a copy of GenAI Showcase gives only CE0463 (other Data widgets/Combobox versions);
  Studio Pro "Update all widgets" is needed, `mxcli widget sync` and `mx update-widgets` on a partial copy did not clear it.
- Not tested: two instances at once; security level On (project is Off).

## 2026-12-02 MemoryWatch removed

- Module `MemoryWatch` dropped (entities, 21 microflows, pages, Java, theme, scripts 20-24, `tests/memorywatch.test.mdl`, menu item). `mdlsource/35_memorywatch_removed.mdl` removes it from a copy that still has it. History is in git (earlier entries above describe how it worked).
- Left on purpose: `FlowScope.CaptureEngine.runningFlows()` and the "recently finished" list were added for MemoryWatch; nothing calls them now, they are harmless and can go with the next FlowScope change.
- `LogFiles.Settings` now has CREATE for `LogFiles.Admin` (found while preparing the Atlas Light install: this project runs security Off, so the missing right was invisible here; Atlas runs Production).

## 2026-12-03 DarwinPlayground (Darwin request console)

- Module: a Postman-like console for the Darwin Document Management REST API. The OpenAPI spec (350 operations) ships in `resources/darwinplayground/` and is imported on first start; "Import API spec" in Settings replaces it (YAML or JSON). Scripts `mdlsource/40`-`43`.
- Dependencies: one jar, `userlib/snakeyaml-2.2.jar` (YAML reading, used only by `SpecImporter`). Everything else is the JDK (HttpClient, crypto) and the JSON classes Mendix already bundles. Layouts come from Atlas_Core (`Atlas_Default`, `PopupLayout`); entities extend `System.FileDocument`.
- Tested in the running app against the DarwinServer mock: sign-in (OTDS+IGAM, service ticket), GET/POST/PUT/DELETE/HEAD, search, folder create/rename/delete, upload and download, 404/401/503, Direct route, wire format, headers add/remove, Settings save, spec import (bad file, JSON file, bundled file).
- Bugs found by testing and fixed: Create node listed 44 fields (listview page size is ignored for non-persistent objects; now a "Show all fields" toggle plus CSS to hide emptied rows); "Get IGAM token" / "Get service ticket" reused a cached token the server had already rejected (they now always fetch a new one); a bad spec file showed the generic error dialog (the Java action now answers with a message and nothing is replaced).
- Known limits: Send does not retry after a 401 (press the Get buttons); credentials are stored as plain text; certificate (JWT) sign-in and security level On are untested; CONV013 warnings (Java actions use Rollback error handling) were left, they catch their own errors.
- Review fixes (2026-12-03): the request URL follows a changed base address; a settings change also removes the sign-in headers; Send refuses a ticked file field without a file; file rows are always shown; typing a header value ticks it; `ShowAllFields` moved into script 40 and script 44 removed (40-43 replayed on a clean copy of HEAD, mxbuild 0 errors). Verified against the mock. Testing note: in a hidden browser pane, values set by script in the Settings pop-up are not saved; type them with real input.
- Module package: `mpks/DarwinPlayground.mpk` (see `mpks/README.md`). `userlib/snakeyaml-2.2.jar.DarwinPlayground.RequiredLib` makes `mx create-module-package -l` take only that jar.

## 2026-12-03 LogFiles: new styling, node levels up to 30 days

- `LevelDuration` gained D2/D5/D14/D30; `Overview` gained `WarningsToday`; header, tiles, tabs, grids and the add pop-up restyled.
- Changing a Data grid 2 column from attribute to custom content with `create or modify page` left a hidden column value
  (CE0463 on `gridLevels`). `drop page` + create in one script cleared it.
- Client expressions reject `formatDecimal(...)` in a text template (CE0117), so the tile numbers have no thousands separators.
- `exports/LogFiles.mpk` rebuilt with these changes (import into another app not re-tested). Export again from the project folder:
  `mx create-module-package -m -l -e "^(widgets|vendorlib|resources)" -d exports MendixUtilityStudioPro10.mpr LogFiles` (without `resources` in the exclude, -l also packs DarwinPlayground's API spec).
