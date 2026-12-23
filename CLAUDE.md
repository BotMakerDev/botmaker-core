# CLAUDE.md

Guidance for working in **botmaker-core**, the headless process that owns an open bot.

Read the umbrella `../CLAUDE.md` first, and `../docs/superpowers/specs/2026-11-04-java-and-core-design.md` for why
this module exists.

## What this module is

The one owner of an open project: it opens it, edits its Java (through `botmaker-java`), compiles and runs it, loads
its plugins and serves the MCP. Studio is a client that draws what the core says and sends what the user does; the
assistant is another. Until the plan's phase 10 Studio calls it in-process; from then on it is its own process, one
per user.

- `edit`: what a client asks. `Edit` is a sealed set of records, the shape `edit_code` takes: `Insert`, `SetSlot`,
  `Move`, `Delete`, `Rename`. An `EditRequest` names the file (below the source root) and its edits in order; an
  `EditResult` is `Accepted` with each `ChangedMethod`, or `Refused` with its reason. A node is addressed by its
  `BlockId` path, as a string. Undo and redo are a `HistoryStep`, sent alone: the history is the project's, a
  request one file's.
- `event`: what the core tells every client. `CoreEvent` is sealed: `MethodsChanged` (the methods whose source or
  id changed, and the ids removed), `Diagnostics` (a run's check tells them), `RunState`, `RunOutput`, `RunLogged`, `RunTraced`, `RunFrame`, `RunProcess`, `RunsStarted` (what a start of several runs started, 2026-11-16), `DebugSession`,
  `DebugPaused`, `DebugFollowed`, `SourcesChanged`, `InputAsked` (with its plugin's card), `InputAnswered` (an ask
  taken from any client, the Remote Pilot's phone too, so every other drops it; a second answer is refused,
  2026-11-29), `RunStatus` (a plugin's
  status of a run, by run id, 2026-11-29; kept in the run registry's entry, pictures as files beside it, and shown as
  one desktop notice per waiting run by `server.WaitNotices`), `Recording` (a run recorded as a video by
  `runview.RunRecorder` from `RunCapture`'s frames through `ffmpeg`, kept in `AppPaths.recordings`, never published,
  2026-12-15; `BOXED` paints each picture by the run's views, `RunView.paint`, `PLAIN` the screen alone), `Status`, `LibrariesResolved`, `Refusal`, and
  `ToolCallStarted`/`ToolCallStep`/`ToolCallProgress`/`ToolCallEnded`, every MCP call and its device steps (shared's
  `DeviceSteps`, bound around each call) `ServedTools` serves (`server.ToolCallLog`, on its own thread, its
  last 500 told first), only to a channel that sent `Request.WatchCalls` (2026-11-11).
- `CoreJson`: the one mapper every protocol record is read and written with, strict on reading (a missing component
  or trailing text is refused); phase 10's channel carries exactly this.
- The rest came from Studio (phase 6a, 2026-11-05), each in the package it had there: `project` (the open project,
  its config, creation, repair, open-time migrations, settings), `plugin` (`PluginHost` and its gate), `services`
  (`MavenService`), `config`, `events` (`EventBus`), and the parts of `project.managed`, `project.params`,
  `project.vcs`, `sharing`, `runtime` and `parser.refactor` those need. Studio's `/botmaker/host.properties` is read
  by `config.AppVersion` and `HostContract` from the classpath: in-process it is Studio's; the core's own process
  (phase 10) needs its own. `ProjectVcs` and `MavenService` are the public methods only (2026-11-22), over
  package-private classes beside them: `Git*` by what git is asked, `Pom*`, `PluginShadows` and `MavenResolver`.
- The edit engine came too (phase 6b, 2026-11-05): `parser` (`CodeEditor`, its handlers, factories and guard),
  `state`, `project.managed`, `project.params`, `migrate`, `index`, part of `validation` and `nav`. `CodeEditor` reports
  through `parser.EditorOutput`, which `server.OpenProject` tells its clients (Studio's tests: `BusEditorOutput`). It is
  the public methods only (2026-11-22): each kind of edit is a package-private `*Edits` class over one `EditGate`.
- `edit.CoreEditor` (phase 6c, 2026-11-05) is the one way a typed edit reaches the open bot: it finds its target by
  `BlockId` in the tree. A request runs as an `EditSession`, over `EditStage`s it edits with `CodeEditor`: whole or not
  at all, one write. `EditRequest.Guard` says how far the compiler judges it: `EVERY_EDIT` for an assistant,
  `EDITOR_RULES` for what the user did by hand. A client's own session lands through `commit`. `Edit.Rename` renames a
  local only. `MethodsChanged` carries methods, not a file's imports or fields. `validation.SourceChecks` says what a
  tree lacks, `nav.SourceNavigation` where a thing is; neither knows a block.
- `edit.CanvasEdit` (phase 6d, 2026-11-05) is what the user did on the canvas, one record per gesture, each naming its
  nodes by `BlockId`. `CoreEditor.userEdit` runs one through `CanvasEditor` on one live `CodeEditor`, whose locks, guard,
  words and history labels it keeps, and goes alone under `EDITOR_RULES`; under `EVERY_EDIT` it is refused, so an
  assistant's `EditRequest` never carries one. Studio still sends two for an assistant's tool, Java the host built
  itself: the MCP `rename`'s refactor and a plugin tool's call in the overlay, as they ran before; phase 9 moves them. `EditPayloads` is how its `ResolvedType`, `JavaValue`, `BotType.Choice` and
  reflected `Type` cross as JSON.
- Since phase 6e (2026-11-05) a client redraws from `MethodsChanged`, which carries the file's whole new text beside the
  methods it reshaped (the user's call), and the project's history is the core's: `CoreEditor.step(HistoryStep)` undoes
  or redoes, `recordRewrite` records what a plugin already wrote, `rewritten` records an open-time migration, and
  `HistoryChanged` says what the Undo menu shows. An undo announces what it put back as `MethodsChanged` and records
  nothing. `EditorOutput.written` is the editor's own report; Studio draws nothing from it.
- `run` (phase 7a, 2026-11-05) compiles, runs, tries and debugs the bot: `CodeExecutionService` tells `CoreEvent`s to a
  `Consumer`, asks a `RunCheck` first (whose `Verdict`'s problems it tells as `Diagnostics`), and hands trace lines and
  frames to `RunTelemetry.Listener`; `DebuggingService` shows through `debug.DebugView`. `RunAgentJar` cuts the agent's
  jar from this module's classes by package path (`run/agent/`): a renamed package changes its strings too. `capture` is
  the window and desktop grabs; the overlay's monitor grab stays Studio's.
- The plugin host classes came in phase 8a (2026-11-05): `plugin` gains `HostServices`, `HostRuns`, `HostHistory`,
  `HostPluginValues`, the value, type, action and overlay contexts, `WriteSteps`, `EntryPoints`, `ToolCalls`;
  `services.upgrade` (plugin upgrade, `Removal` for leaving the pom) and `services.JitPackSearch` came too. They ask
  through ports (`Requests`, `Edits`, `Properties`) a client fills; a window comes through `UiPort`, attached by a
  client with a screen (`HostServices.attach`), and `UiPort.NONE` without one. Studio keeps the slot editors' contexts.
  `PluginHost` and `HostPluginValues` are the public methods only (2026-11-22), over package-private classes beside
  them: `Plugin*` by what the bound set is asked, `WritePerformer` and `*Writes` by what is written.
- `sharing` came whole in phase 9 (2026-11-05), with `services.LocalBuilds`, `project.ClassKind` and `run.RunEntries`.
- `parser.StatementKind` and `parser.StatementBodies` (phase 9a, 2026-11-05) say what a statement is and which bodies it
  holds; Studio's `BlockConverter` draws by them and `read_tree` reads by them, so a new statement kind goes there first.
- `assist` (phase 9b, 2026-11-05) is the MCP's tools: `McpTools.own` the core's edit tools over a `LiveBot`,
  `McpTools.all`/`studio` a client's (its screen, runs, versions, plugins), `HomeTools.served` what a client serves with
  no project open, `McpTools.admit` the check a client with a screen makes before each of the core's own tools runs.
  `McpEndpoint` is only the guard (HELLO proof, bearer token) and the URL: since phase 10d the core's server is the one
  MCP. A client with a screen attaches a `ToolGroup` (its tools, what waits on screen, whether Claude drives it);
  Studio's `StudioToolGroup` holds `ui` and `quit_studio`. `assist.Stubs` (tests jar) gives Studio's tests a tool's
  interfaces answering nothing.
- `server` (phase 10, 2026-11-05) is the core's own process: `CoreMain`, `CoreServer` (the MCP, `/core`, `/core/quit`,
  the `/studio` channels), `CoreLauncher` (find or start one core per user, `core.json` and `core.lock` in the cache
  directory), `ProjectLock` (`.botmaker/core.lock` per open project). A channel is a stream of JSON lines from the core
  and one post per message to it, not a WebSocket (only `pilot` has one). It carries
  `server.Request`s, each answered by a `Reply.Answer` holding an `EditResult`, and `Reply.Told` with each `CoreEvent`
  (phase 10a); a new request is registered in its `@JsonSubTypes` and round-tripped in `RequestJsonTest`. `OpenProject`
  runs a project's asks on its one thread, in arrival order, and saves each accepted change as it lands; `Projects`
  holds one project per core; `CoreClient` is a client's side. Studio edits through it since phase 10a1 (`CoreEdits`).
- Since phase 10d (2026-11-05) the core serves the MCP for every client: its own edit tools over the open project
  (`OpenProject.bot()`, an `AssistTurn` run on the project's thread and committed there), and each client's tools,
  registered over its channel (`Request.Tools`) and called back (`Reply.Call`, `RUN` or `ADMIT`; the client answers
  `Request.Called`). `ServedTools` keeps the list: own first, then the plugins', the home plugins', `CoreHome`'s, the
  held and lasting ones, then each client's, the first of a name wins; a client's tools go with its channel.
  `CoreLink` is a client's lasting tie: a core that stops is started again and `Rejoin`
  reopens what the client was on. The open-time passes (`ProjectOpenMigrations`) run in the core before it reads the
  sources, and a client hears what they did as `CoreEvent.Opened`. The core binds `McpConfig`'s port, else a free one.
- One core at a time (2026-11-28, plan `2026-11-28-core-bridge-fixes.md`): `CoreLauncher.running` and the cli's
  `CoreProcess.start` wait out a core that answers `ending` (gone from the port, its `core.json` removed) and never
  start beside it; `CoreMain` on a taken port says which pid holds it and exits. A launcher of another version uses a
  running core of the checkout (`core-command.json`) rather than quitting it. A channel close handler that throws must
  not end the heartbeat's schedule (`ChannelEndsTest`). An MCP session with no stream and no request for a while is
  closed (the SDK's `sessionSweepInterval`), so `notifyToolsListChanged` pushes to no dead session. `CoreLink.current`
  waits out a restart for an ask off the UI thread, so a plugin's tool never writes through the ended client.
- Every tool added or removed sends its own `notifications/tools/list_changed` (the MCP SDK's): a project switch sends
  about a hundred, the removals first and the additions some seconds later, all before `open_project` answers. A list
  taken in between lacks the plugins' tools; one after the answer is whole.
- A project's runs happen in `OpenProject` since phase 10b (2026-11-05): `Compile`, `Run`, `RunEntry`, `Try` and `Debug`
  are asks on its one thread, which only start the work. A `Try` carries a `run.trial.TrialAsk`, and the core plans it
  and writes its caller (phase 10c). A `Request.Control` (`Stop`,
  `Answer`, `Debugging`) runs on a thread of its own. What a run tells goes to every client as `CoreEvent`s; `RunProcess`
  gives the pid, once there is a process, and a run's end clears it. A run's check (`RunCheck`) is still a client's: here
  it is `NONE`, javac judges. A run or a fit writes to disk and `sourcesWritten` has the owner read back; what changed
  beside the open file is told by name (`SourcesChanged`), never its text: a parameter's value stays off the channel.
- Since phase 11 (2026-11-05) the MCP works with no client: `ServedTools` adds `CoreHome`'s tools (`list_projects`,
  `open_project`, the run tools over `Projects`' own `RunLog`), which no client's tool shadows. `Projects`
  keeps a project open with no client while the MCP opened it or a kept run goes (`Request.Close(keepRun)`), whatever
  client opened it too and left since (2026-11-30): only `close_project` ends the MCP's hold, and the kept run's end
  the keep. A client taking up a bot nobody is on resolves a changed `pom.xml` again
  (`OpenProject.reloadIfPomChanged`). `Projects.shown` is empty once no client is on that bot. The core stays up while one runs. `CoreLauncher` saves its start command as `core-command.json` for `botmaker mcp-bridge`.
- `read_trace`'s `from` (phase 12) is a cursor over `RunLog.since`: its first line `next= starts= ends= busy= skipped=`
  is read by `botmaker bot run` (the cli's `BotRun.HEAD`), so a change to that line changes both. The cli names its
  bot's folder as `project` on every call after its open, and ends its MCP session when it ends. Likewise
  `run_bot {runs}`'s first words, `K of N can run` for a dry run and `K of N started` (`PooledRuns.Outcome.words`),
  are read by `botmaker bot run --runs` (the cli's `SeveralStart`). `operations`' JSON keys (`assist.Operations`) are
  read by `botmaker tool` (the cli's `mcp.Operations`).
- `dashboard` (2026-11-21, spec `2026-11-21-core-dashboard-design.md`) is the read-only page the core serves at
  `/dashboard`: `DashboardFeed` keeps the last events, `server.CoreWatch` builds `Inside` (what the core is now),
  `DashboardServlet` serves the page and `DashboardEvents` the SSE stream at `/dashboard/events`, its frames `inside`,
  `seen` and `ended`. `DashboardAccess` lets a tab in by a one-time key (`CoreServer.dashboardLink()`, also given by
  `core_status` and `POST /dashboard-key`) traded for a cookie `bm-dashboard-<port>`; the MCP's bearer passes too. The
  page acts on nothing. `botmaker core` (the cli's `core.CoreFeed` and `CoreCards`) reads that stream with the bearer,
  by field name: `Inside`'s component names and each `seen` frame's keys (`type` first, `source`, `kind`, `atMillis`,
  `told`), so a rename changes both. Its acts are MCP tools by name: `core_status`, `quit_core`, `stop`,
  `open_project`, `close_project {keep_run, force}` and `reload_plugins` (`CoreHome.lasting`). A `tools/call` that the
  cli's bridge answers with no core carries `_meta {"botmaker/unreached": true}` (the cli's `McpBridge.UNREACHED`).
- An assistant session keeps its own bot (2026-11-30, plan `2026-11-30-core-coexistence.md`): `server.McpSessions`
  knows each MCP session by its `Mcp-Session-Id`, live for 30 s after its last request (the cli's bridge pings every
  2 s) and gone with its `DELETE`. `open_project` makes the bot the session's own, and `ServedTools` binds the session
  to each call (`callingSession()`), so a call naming no `project` means that bot, whatever Studio shows. A session
  that opened none follows Studio; one that did stays on it until it calls Studio's `show_project` (its
  `open_project` until 2026-11-30). A client's tool acts on the client's bot, so it is refused to a session on another
  (`ANY_SESSION` aside), and a plugin's screen tool goes only to a client on the same bot. A client is on the bot its
  channel opened, else the shown one: Studio registers its tools on a channel that opens nothing. A plugin's tool needs
  a screen when it throws for want of JavaFX, or refuses after asking the screenless context for the frame or the
  watched area. The client with a screen admits the core's own, plugin and `ON_A_PROJECT` tools on its bot, so its
  question or plugin move holds them. `close_project`,
  `quit_core`, `/core/quit` and so a restart refuse without `force` while another live session holds a bot they would
  close; Studio opening or closing a bot moves no assistant's.
- The core runs from a snapshot (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 3): both starters save the
  command with the original paths and start it through `CoreProcess.snapshotted` (copies under `<dir>/core-cp`),
  `CoreMain` holds them first (`CoreJars.hold`), and `PluginSet` opens a bind's class folders and `-SNAPSHOT` jars
  from `<cache>/plugin-cp`. A path from a class's code source may be a copy's: `ClasspathSnapshot.origin` it before
  showing, writing or comparing it (`PluginClasses.jarOf`). `PluginSet.admitted()` and `LoadedPlugin.jar()` are
  originals, which a dev reload watches; `DevReloads`' trial and `StagedPlugin` open the originals and close them.
- A stale core is replaced (phase 4): `/core/info` (`Hooks.stale`, `CoreJars.settledChanges`: a jar changed 5 s or
  more ago, one fresher may be half installed) ends a core `keepsRunning(false)` allows and answers `ending`, so
  every client that asks (`CoreLauncher.running`) waits it out and starts anew. Never end one in use. The saved
  `core-command.json` of a checkout (`-cp` with a folder or a `-SNAPSHOT` jar, all existing) is not replaced by a
  released command (`CoreLauncher.remember`).
- Plugins load in both processes since phase 10c (2026-11-05). The core alone resolves the pom and tells
  `LibrariesResolved`, and Studio binds its copy to it. Each copy's writes are `PluginWrite`s that the core makes on the
  project's thread (`Request.PluginWriting`, `Request.Batch`). Studio's copy forwards over the channel
  (`HostPluginValues.installForwarding`), and the core's performs (`perform`). The core shows no window: its `hasUi()` is
  false, and a plugin's windows are Studio's copy's. A new contract write needs a `PluginWrite` record, registered by
  `CoreJson` and round-tripped in `RequestJsonTest`. Every write leaves a copy through `HostPluginValues.send`, which a
  together (`History.together`, 2026-11-21) turns into a queue (`queued`); the queue goes whole as `Request.Together`
  and `performAll` makes it as one step or, at the first refusal, puts back every file `project.FileJournal` heard. A
  new way a write touches a file (a create, a delete) tells `FileJournal.heard` first, or a refused together leaves it.
- A rebind closes the outgoing plugin's windows before its loader closes (2026-11-28, `RebindWindowsTest`): a window
  outliving its loader failed at its next lazy class load. `PluginHost.swap` asks `PluginWindows.closeAll` (Studio's
  `FxWindows`; `NONE` headless) for each window kept by `Dialogs.keep`, and once the same project is bound again hands
  each key to the new copy's `reopen` holders (`PluginCalls.reopen`), later on the UI thread; a project switch or close
  reopens nothing. Keep the close before `closeOutgoing`.
- `pilot` (2026-11-27, spec `2026-11-26-pilot-in-core-design.md`) is the Remote Pilot, started by `Pilot` (tunnels in
  `pilot.transport`, token and way in `pilot.properties` of `UserDirs.config()`) on `Request.ForPilot`,
  `Reply.Pilot` or `POST /pilot` (bearer only; `botmaker core pilot` reads the cli side by field name of `PilotState`;
  never an MCP tool, so no assistant reads the link; a public way is never a fallback):
  `PilotServer` serves the phone's page and WebSocket (Jetty's own websocket jar, one stack with the rest of the core),
  `runview.RunViews` holds what the plugins show (a set per run, one while idle) and asks it on the project's thread,
  never from the frame loop (a view reads the project's values), `runview.RunRoutes` turns that into a
  `runview.RunRoute` and `runview.TargetCapture`, `PilotVideo` and `PilotInputService` work on it. `runview` is the
  run's capture, shared by the pilot and whatever else shows a run (2026-12-15, plan `2026-12-15-explore-live-runs.md`);
  it imports nothing of the pilot. A missing window or emulator is a `RunRoute.Missing` with its reason, never the
  desktop: the pilot may be on a public link. The wire is the phone
  app's (`pilot-wire/wire-golden.json`, byte-identical in botmaker-app); a `telemetry.` message is the view's, and
  the SDK keeps its own corpus of those. Each run's cards and open ask go out as `status` (`PilotStatuses`, from the
  registry's statuses and the project's open asks; the first picture inline, 512 KiB at most), and a phone's
  `answer` goes through the same `Request.Answer` as Studio's (2026-11-29). The asks are those of every open bot,
  renumbered (`server.OpenAsks`, each run counts its own from 1). A phone sets up and starts any bot of this PC through
  `PilotBots` (2026-12-22, `server.PhoneBots`): a value crosses as `PhoneParameter`'s typed text, never Java, and is
  checked here by the declaration's type; no secret crosses, only that it is one; a start opens the bot in the core for
  its run (`Projects.startFromPhone`), since a Home run has no channel for a picture or a question. A
  parameter the phone has no control for opens in its own editor (2026-12-23, umbrella `docs/display-pipeline.md` §11):
  `PhonePicker` carries touches and pictures, `picker.Pickers` starts and ends the client's `PickerProgram`, found by
  `ServiceLoader`, so no JavaFX and no Studio type is named here; its writes go through `BotValues`. Several runs: the list is `PilotRuns`/`RegistryRuns` (the run registry;
  another process's run gets no picture, and stop, pause and resume are a signal to its pid), each run with a view is
  a `PilotStage`, and each phone picks its own. Nothing may cross from one run to another: `tell` sets the client's
  stage before queueing `runs`, a frame or packet is queued only while the client is still on the stage it was
  grabbed for (`SendQueue.frame`'s `wanted`), and a command's `run` must be the one the phone is shown (disarming
  Interact excepted). The page a browser gets is the committed build under `resources/com/botmaker/core/pilot/web`,
  not yet pinned to a pilot release. The default way is `transport.RelayTransport` (2026-12-20, the relay at
  `pilot.botmakerhub.com`, system property `botmaker.pilot.relay` for another): `relay.RelayClient` keeps the PC's
  identity and control socket, `relay.PhoneBridge` joins each phone's encrypted data socket to the local `/ws`, with
  explicit demand both ways. Its Javadoc is the phone's protocol; `FakeRelay` (tests) mirrors the relay's.
- JavaFX stays `provided` because the contract's signatures name it: `PluginHost` binds slot editors that return a
  `Node`, and `HostServices` implements `StudioServices`, whose `Theme` and `Dialogs` name `Scene` and `Window`.
  Import no javafx and construct no Node here.
- The `tests` jar (`TestPlugins`, `TestValues`, `TestValue`, `TestOutcome`, `MigrationTypes`, `TestScreen`) is what Studio's tests
  load plugins and values with: keep those public. `parser.EditorFixture` is the core's own: a `CodeEditor` over a source
  string with no block drawn; `TestSources` gives the classpath and source root a test parses against.

- A call's values are Java (2026-12-03), keyed by `ParamKey` (2026-12-04, phase 5b): `CallAsk.Value` carries the
  key's parts and `java`, read through `key()`. Write no per-type code in the call path. Core code is as typed as the
  contract: a group is a `GroupName`, a bot a `Coordinate`, a fact folder a `FactScope`; text only at a true edge (a
  file name, javac's input, a run channel's JSON fields read through one accessor, a refusal's words). A build javac
  refuses is `Variants.NotCompiled`: branch on the type, never on `getMessage()`. `RunWriterJar` puts the host's writer jar last on a run whose classpath brings no `ValueSpeller`.
- The agent answers no parameter (2026-12-04, plan `2026-12-04-params-variants.md`): the `class#method` value path
  (`RunValues`, `ParamAdvice`, `RunPlan.Pooled`, stored values and facts) is deleted; a run's values are compiled into
  it as a variant (`run.variant.RunVariants`: the values on this PC, then a pool row, over the base; every start path
  builds its classpath there).
- A call tree's values are the top bot's (2026-12-04, phase 5): `calls.CallTree` flattens the top's links (one per
  coordinate), `calls.TreeVariants` compiles each called bot's variant before the top starts (its values in the top's
  `BotValues.calls(coordinate)`, then the shared pool row filtered to its own keys, then a type pool's picks into its
  own parameters of that type, `RunVariants.byType`, 2026-12-06, then its own facts) and derives a call's
  sets at the call. `CallRunner.prepare()` is that compile; a start path that gives a run a call channel prepares it
  first. Never read a called bot's values from the called bot's own project.
  `BotJvm` passes `-Dbotmaker.bot=<groupId:artifactId>`, the owner of the bot's `ParamKey`s.
- The user's values live in `run.values.BotValues`, the Parameters window reads and writes them through
  `project.params.ThisPcValues`; a group method's body in the bot is the author's default only. A bot that is not
  open runs on `run.variant.Variants` (a base per source hash, a variant of changed groups over it, below
  `target/botmaker-variants/`), never `target/classes`; the open bot's base is its own compile (`Variants.over`). A
  run's change of a `DURING_RUN` parameter comes back as a `RunKept.KIND` ask, kept by the run's `RunTelemetry.Keeper`.
  Values per identity (2026-12-05, phase 5f): the bot's first parameter of a `Key.Identity` type is the run's identity
  (`run.variant.Identities`); its own edits are `BotValues.identity(<hash>)`, laid between this PC's values and the
  pool row, the identity itself read without them; a called run's keys read its caller's sets too (2026-12-05), so a
  called bot's facts are filed under the account its caller set. The Parameters window's pick is bound around its own calls only
  (`ThisPcValues.as`, a `ScopedValue`), never kept in `ProjectState`: the Runner, a run page and the assistant always
  see this PC's values.
  A fact is kept too (2026-12-05, phase 5e): a group carrying bot-api's `params.Facts`, the bot's whatever its plugins
  (the user's call), whose `scope` names the key types it is filed by (`run.variant.FactGroups` reads it off the base's
  classes by binary name, the bot's copy not being the core's class; a scope that does not read drops the group). Its
  scope is the run's start scope (`PoolSources.Start`, filled with the run's keys): every axis part, and the key parts
  the group names; owned when it holds every part of a lock of capacity one the run already holds
  (`RunVariants.Facts.held`: a pooled run, and a lone run, which opens its `HeldRun` before its start), else shared; a
  debug run or a try holds none (`Facts.unheld`), so it owns nothing and never commits an owned scope's leftovers. A lone run closes its `HeldRun` after
  `stopTelemetry` (its facts committed first). It is kept in
  `run.values.FactStore`, one git project per declaration owner under `<config>/facts/<groupId>/<artifactId>/`, a
  folder per scope named by `ScopeHash` (an HMAC keyed by this PC's `scope-hash.key`, so no value is in a path), each
  fact with its read time (`@Param.Kept`). Owned: written at once and committed at the run's end, that folder only
  (`ProjectVcs.checkpointOnly`), a leftover at the next start of that scope. Shared: the newest reading wins, committed
  a minute after its first write and at a run's end. A run's end is its channel's close, always through
  `RunTelemetry.close`: the keeper's `ended` runs after the changes already heard. A called run keeps its facts only
  (`Kept.factsOnly`) and, like a tree's, starts on no plugin's start (`PoolSources.Start.NONE`); a side or Home run
  opens no channel and keeps none.
  A library-bot (2026-12-05, phase 5h) is a linked bot whose pom sets `<botmaker.library>true</botmaker.library>`:
  `calls.LinkedLibraries` compiles it against the linking bot's jars, its pom inside as `META-INF/maven/<g>/<a>/`
  (how a run's `ParamKey.of` knows the library owns its marker), and puts it on the bot's classpath; it is never
  called. Its markers own their ids (`ParamIds.Owners.libraryMarkers`), so its facts are one store under its
  coordinate for every bot linking it; a newer library version than any that asked repairs once, never an equal one,
  and an older one may not write a fact the store holds as another type, both under the store's lock (`FactStore.at`).

## Rules

- Imports nothing above it: no `javafx`, no `com.botmaker.studio`, no SDK (`CoreLayersTest`).
- Edits cross as typed commands; Java text crosses only core → client, as source to draw. A slot's value is what
  its editor gives, read by the slot's type, never Java the core splices. The one exception is the user's own hands: a
  `CanvasEdit` may carry Java the user typed, pasted or restored, and only under `EDITOR_RULES`.
- A protocol record that changes is a protocol change: its JSON round trip is in `EditJsonTest` or
  `CoreEventJsonTest`, and a new subtype is registered in its `@JsonSubTypes`. A `CanvasEdit` is registered by `CoreJson`
  from its permitted classes, and its round trip is in `CanvasEditJsonTest`.
- Write Java with JDT trees, never strings; no plugin vocabulary.
- **A bot's `.java` reaches the disk through `project.SourceWriter` or the edit pipeline** (2026-12-01, plan
  `2026-12-01-source-writer.md`, audit `docs/audits/2026-12-01-botmaker-core-audit.md` in the umbrella): a batch is
  parsed first (`Check.PARSE`; `COMPILE` with an injected compiler for a writer that removes or rewrites code;
  `NONE` only for the user's own half-typed text), written whole through a temp file, journaled (`FileJournal`),
  one safety snapshot, and put back whole when one file fails. Never `Files.writeString` a bot's source by hand.
  What stays outside, and why: the edit pipeline (`OpenProject`'s three saves, guarded by `EditSession`), project
  creation (`ProjectCreator`), a plugin upgrade (`PluginUpgradeService`, its own rollback; the bot compiled on the new
  versions after it lands, a failure said), `BotSources.write` (journals itself) and the host's own projects
  (`HostValues`, `BotValues`). The generated `Bots.java` goes through `SourceWriter` with `COMPILE` (2026-12-05): a
  link whose bot would break it is not kept. `SourceWritesTest` names every class that writes a file, with why; a new
  writer goes through `SourceWriter` or onto that list.
- `botmaker-studio-api` is a plain dependency here: the core is a host, like Studio.
- **A project has a kind** (2026-12-19, umbrella `docs/refactor/24-plugin-platform.md` §18): `ProjectKind.of(folder)`
  says `BOT` or `PLUGIN`, and an open plugin is an `OpenPlugin` beside the open bots, never a mode of `OpenProject`.
  A tool or request that works on a bot gets its project from `Projects.resolve` (or `resolveBot`), which refuses a
  plugin by name; a new bot tool goes through it, never around it. What a plugin project gets is the engine's view
  and edits (`Request.PluginLook`/`PluginEdit`/`PluginTry`, `CoreEvent.PluginViewed`), its versions and its publish
  (`PublishRequest.kind()`).
