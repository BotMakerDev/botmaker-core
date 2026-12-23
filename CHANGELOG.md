# Changelog

All notable changes to `botmaker-core`.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this module uses
[semantic versioning](https://semver.org/). `release.sh` refuses to cut a version with no section here.

## [0.9.0] — 2026-12-23

### Added

- `project.params.Secrets`: whether a value may hold a secret, wherever it is in its type: a list, a plugin's type or
  the bot's own record.
- `BotValues.replace`: writes a parameter's value only over the one its writer was shown, so a picker on a phone never
  undoes what was set on the computer meanwhile.
- `pilot.picker.Pickers`: starts the program that draws a bot's parameters for a phone, one per phone and two at most on
  this PC, and ends it when the phone leaves, stays away for a minute or opens another bot's. One that hangs, stops or
  does not start is ended and said in a sentence. The program is the client's (`PickerProgram`, found by
  `ServiceLoader`), reached over a socket of this PC with a one-time token given on its input, and ends by itself when
  the core is gone.
- **A phone opens a parameter in its own editor** (the pilot's `open-picker`): one it cannot type is of kind `picker`
  where this PC can draw it, and `pc-only` elsewhere as before. Its pictures go to that phone alone, told from a run's
  by their first byte, the next only once the phone shows the last. A secret is never opened, at any depth.
- `pilot.ValueWords`: a parameter's value in a few words (*Tap yes*), sent to the phone beside its Java, which the app no
  longer shows.
- `run.JavaCommand`: the command line of a program of this same Java and class path, the core's own and the picker's.
- `HostValues.refuseWrites`: a process whose user is not at this PC reads this PC's values and writes none.

### Fixed

- The first value a bot is given on this PC is written under the file lock too, so two processes giving one at once lose
  neither.
- **A bot on an older plugin version reads that plugin's values of this PC, for real** (`HostValues.open`): 0.8.0 read
  them with the bot's own grammar but still asked for the newer version's class, so the SDK's account book still read as
  nothing and GoogleSignIn was dealt no account.

### Changed

- Built against botmaker-sdk 1.15.2 (was 1.15.1).
- Built against botmaker-shared 0.14.1 (was 0.14.0).
- Built against botmaker-session 0.12.1 (was 0.12.0).
- Built against botmaker-plugin-host 0.17.1 (was 0.17.0).
- Built against botmaker-cli 0.17.2 (was 0.17.1).
- Built against botmaker-java 0.8.0 (was 0.7.0).

## [0.8.0] — 2026-12-22

### Added

- **A phone on another page of the app is sent no picture** (the pilot's `watch` command): it stays connected and hears
  its runs, and nothing is grabbed or encoded for it until its live screen is back.
- `BotValues.writtenAt()`: when each of a bot's kept values was last written, for a window that shows them.

### Fixed

- **A bot on an older plugin version reads that plugin's values of this PC** (`HostFolders.opening`): once a newer
  version served them, the older one's bot was handed the newer one's objects, which read as nothing. GoogleSignIn was
  dealt no account, and the account book said it could not be read. The folder is still created and repaired by the
  newest version alone.

## [0.7.1] — 2026-12-22

### Fixed

- **A plugin's values are read once per change of the bot, not once per question** (in 0.7.0, unsaid there):
  `JavaManagedValues` walked the whole bot for each value asked for, which held Studio's window for up to 1.5 s about
  once a minute.
- **The tests no longer race JGit's garbage collection** (`ForegroundGitGc`): a push or merge started it on a thread of
  its own, whose `gc.log.lock` could keep JUnit from deleting a test's temporary folder (`PublishPushTest`, red on
  `main` after 0.7.0). Tests only.

## [0.7.0] — 2026-12-22

### Added

- **The phone sets up and starts any bot of this PC** (2026-12-22, `PilotBots`, `PhoneBots`): the pilot lists the bots,
  tells one's parameters with the value a person would type (`PhoneParameter`), and takes a new value as text, checked
  against the parameter's own type and kept like the Parameters window's, in this PC's values and never in the bot's
  code. Text, numbers, yes or no and choices are set there; any other type is only shown, and a secret says that it is
  set on the PC. A bot started from the phone is opened by the core for its run and closed at its end, so its picture
  and its questions reach the phone. One that runs already, from here or apart, is not started again. While such a run
  goes, the bot the pilot was started on stays open too, since the pilot stops with it.

### Changed

- **The phone sees the questions of every open bot** (2026-12-22, `OpenAsks`), not only of the one the pilot was started
  on, each under a number of its own.
- Built against botmaker-sdk 1.15.1 (was 1.15.0).
- Built against botmaker-cli 0.17.1 (was 0.17.0).

### Fixed

- **A run that waits on its user wakes the phone** (2026-12-21): the Remote Pilot pushed a closed phone for a question
  only, so a page such as Google's "tap 45 on your phone" sent nothing. A status that waits now pushes too
  (`PilotWakes`), once per run, words and picture caption, so a resent number pushes again and a blank frame between
  two looks does not. The cap of one push a minute stays, but a push it held back, or one the relay's link lost, now
  goes once it can while the question or the wait is still open; it was dropped before.
- **A run still waiting after the phone's app was closed wakes the phone** (2026-12-22): what a connected phone had shown
  counted as known for good, so leaving the app with the run still waiting sent nothing. It now pushes once, a minute
  after the last phone left.
- **The phone names a run by its bot, not by its folder's path** (2026-12-22, `RegistryRuns`).
- **A plugin's values of this PC follow an annotation it moved to another package** (2026-12-21, `HostUpgrade`): the
  folder's import named a class that was gone, so every value read as absent and every write was refused, the account
  book's too. It works for a folder copied from the plugin's former coordinate, which has no older jar to compare.
- **A bot's own marks follow such a move too** (2026-12-21, `MovedMarkers`): at the bind, before anything is told
  missing. A mark that was not read made its value look absent, so blank holders were written beside the bot's own.
- **A renamed plugin finds the files it kept in a bot** (2026-12-21, `BotFolderRename`): its folder of the resources
  (the SDK's pictures) and its state folder are named by its coordinate, and move to the new one's at the bind.
- `BmkExportTest` asks no network: `BmkExport` takes the `Central` it asks (package-private overloads), and the test
  gives one that serves nothing. It failed CI on Maven Central's 429.
- The Remote Pilot's watchers hear changes in the order they happened: each change is taken and queued under one
  lock, so two threads' changes no longer reach the publisher swapped, leaving an older state told last.
- A dashboard tab gone before its headers is no longer counted: a failed `flushBuffer` drops the page it registered.

## [0.6.0] — 2026-12-21

### Added

- **Bots sent from the website wait as offers** (2026-12-21, plan `2026-12-21-website-account.md` phase 3): the relay's
  `open-bot` on the control socket (`PcAccount.botsSent`) is checked against the signed catalog, off the relay's
  thread; a repository the catalog lists as a bot becomes a `BotOffer` built from the catalog's row, kept 24 h in
  `BotOffers`, the last one per repository, in memory only. A client hears them by `Request.OfferWatch`
  (`CoreClient.watchBotOffers`: the waiting ones first, then each new one, as `AccountNote.BotOffered`) and lets one go
  by `Request.OfferDismiss` (`dismissBotOffer`). A plugin or an unlisted repository is offered nothing.

### Fixed

- **A dashboard page opened just before the core ends hears `ended`** (2026-12-21): `DashboardEvents` counts a page
  before its headers go, so a close right after the page's 200 no longer cuts its stream (`CoreServerTest`
  `closingTheCoreEndsTheStream` failed on CI for it).
- **The Remote Pilot's watchers hear each change** (2026-12-21): `Pilot` tells a change as the state was when it
  happened, so a quick bring-up no longer hides `STARTING` (`PilotTest` failed on CI for it).
- **Account sign-in and relay errors name their cause** (2026-12-21, plan `2026-12-21-accounts-in-production.md`):
  a refused Firebase sign-in gives Firebase's code (`INVALID_IDP_RESPONSE`, where it showed a bare HTTP 400), and
  the account link to a relay whose accounts are off (its 404) says so instead of "cannot be reached".

### Changed

- **The plugin window's filter is kept** (2026-12-19, plan `2026-12-19-plugin-window-guidance.md` phase 4):
  `ProjectPreferences.pluginFilter(repository)` and `savePluginFilter(repository, fields)` keep it by the plugin
  repository's folder in `botmaker-config.json` (`pluginFilters`), each field as Studio's `PluginFilter` writes it.
- **A plugin edit's answer is short, and its stages are told** (2026-12-19, plan
  `2026-12-19-plugin-window-guidance.md` phase 2): `CoreEvent.PluginViewed.said` holds one line per edit (the engine's
  `Answer.summary()`, then a try's reinstall), and its new `report` the edit's whole report, for a client to show on
  request. The new `CoreEvent.PluginChecking(plugin, stage)` tells each stage of an edit as it begins (reading the
  plugin, writing, building, then reading again before the view, which ends them whatever the edit did). A refused
  edit's reason holds every `Left …` and `Put every file back` line, one per line; an edit that throws is refused with
  its first `[ERROR]` line only.
- **A plugin project publishes as a plugin** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 9):
  `PublishRequest.kind()` reads the folder (`ProjectKind`), and `BotPublisher`'s run hands the cli's publish library
  `EntryPath.Kind.PLUGIN` for a plugin project, with no systems written to its pom (`pomWrites()`). `StudioChecks`
  checks a plugin as `plugin publish` does (the cli's `PluginChecks`, on the folder and on the published jar), where it
  refused every plugin before.
- **A plugin project is tried in a bot** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 8):
  `Request.PluginTry` (`CoreClient.pluginTry`) installs the plugin repository into `~/.m2`, turns the bot's dev mode
  on and pins its plugin module at the local `-SNAPSHOT` (`server.PluginTry`; a `${property}` pin moves its
  property), reloads the bot when the core holds it open, and does both again after each accepted edit. A blank bot,
  or closing the plugin, puts back the pin and dev mode as they were. A bot that does not use the plugin is refused.
  `PluginViewed` gains `trying`, the bot's folder; both round-tripped in their JSON tests.
- **`PluginViewed` names the easy gaps** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 7): its view carries
  the cli engine's `PluginView.easy`, round-tripped in `CoreEventJsonTest`.
- **A plugin edit fixes a gap or adds a call fact** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 6): the
  engine's `GlueEdit.Fix` and `GlueEdit.AddFact` cross `Request.PluginEdit` like the other edits, and each type of
  `PluginViewed` lists its library members with their roles.
- **`CoreClient.pluginLook` and `pluginEdit`** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 5): a client's
  side of phase 4's requests; Studio's plugin window looks through it.
- **A plugin project's channel** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 4): `Request.PluginLook`
  opens a plugin project when it is not and tells the channel its view (`CoreEvent.PluginViewed`, the cli engine's
  `PluginView` with a version) now and after each read; `Request.PluginEdit` writes typed `GlueEdit`s, refused when
  the plugin was read again since the version the edit names or its files moved since the last read. While a channel
  looks, `OpenPlugin` watches the repository's sources, poms and `check.txt` (once a second) and reads a change again.
  `CoreJson` carries the engine's `GlueEdit` and `Point` by an `is` field.
- **`plugin_engine {action: edit}`** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 3): the cli engine's
  edits that are no gap's fix, by kind and words, as `botmaker plugin fix --edit`.
- **A plugin project opens in the core** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 1): `ProjectKind`
  (`BOT`, `PLUGIN`, `UNKNOWN`) reads a folder's poms; `open_project` on a plugin's repository, or its `-plugin`
  module, holds it as an `OpenPlugin` (its lock, its history, one engine call at a time) beside the open bots. Every
  bot tool refuses it by name ("… is a plugin project: this tool works on a bot"), `close_project` closes it, and
  `list_projects` lists the plugin repositories under the projects folder, marked `(plugin)`. A client's bot open of a
  plugin folder is refused.
- **Versions in a submodule are tested** (2026-12-19, plan `2026-12-19-plugin-project.md` phase 2):
  `SubmoduleVersionsTest` saves, lists, reverts and pushes a version of a project whose `.git` is a file, and checks
  the umbrella's history is untouched. No behaviour changed: the history already followed `gitdir:`.
- **`plugin_engine`, the plugin engine as an MCP tool** (2026-12-19, plan `2026-12-19-plugin-engine.md` phase 9):
  `check`, `fix` and `point` on a plugin folder given by `path`, with no bot open, answering as
  `botmaker plugin check` and `plugin fix` print (the cli's `PluginEngine`). Served with the lasting tools.

- **A run's trace marks come from the plugins' palette steps** (2026-12-19, plan `2026-12-19-plugin-engine.md`
  phase 4): `PluginHost.traceMarks()` gathers each plugin's `untraced` and `readsScreen` members, `BotJvm` hands
  them to the agent in `TracePlan` as `class#name+descriptor` keys, and `TracedCalls` marks a call by its key; no
  annotation is read. The palette is each plugin's `catalog()`, built from its steps; jar discovery is gone.
- **A new bot gets the SDK at its new coordinate** (2026-12-19, plan `2026-12-19-sdk-split.md`):
  `com.github.BotMakerDev.botmaker-sdk:sdk-plugin` (`MavenService.SDK_GROUP_ID`, `SDK_ARTIFACT_ID`). A bot on the
  former `com.github.BotMakerDev:botmaker-sdk` is moved by the upgrade, through the plugin's former names.
- The local builds a dev-mode project offers skip the example plugin at its new coordinate,
  `com.github.BotMakerDev.botmaker-plugin-archetype:greeter-plugin` (2026-12-19).
- Built against botmaker-sdk 1.15.0 (was 1.14.0).
- Built against botmaker-shared 0.14.0 (was 0.13.0).
- Built against botmaker-session 0.12.0 (was 0.11.0).
- Built against botmaker-studio-api 0.24.0 (was 0.23.0).
- Built against botmaker-plugin-host 0.17.0 (was 0.16.0).
- Built against botmaker-cli 0.17.0 (was 0.16.2).
- Built against botmaker-java 0.7.0 (was 0.6.0).
- Built against botmaker-bot-api 0.3.0 (was 0.2.0).

### Added

- **A plugin's showcase bot** (2026-12-20, plan `2026-12-19-plugin-window-guidance.md` phase 7): `server.Showcases`
  makes `<config>/showcases/<g>/<a>/` on first use, a blank bot of this PC pinned to the plugin's local build, dev mode
  on, a git project with each fill a commit; a second use reuses it and moves its pin. `ShowcaseFill` writes the
  plugin's declared `Showcase` steps when it is made (a step that fails is left out and said) and, on every bind,
  `com.showcase.Looks`: one `static void <type>()` per plugin type holding a local set to its declared sample, else
  its fresh value, else none, said. `Request.PluginShowcase` asks for it (`CoreClient.pluginShowcase`);
  `CoreEvent.PluginViewed.showcase` carries its folder, empty before it is asked, and each accepted edit installs the
  plugin and binds the showcase again, off the plugin's own lock. The showcase opens held and prepared, as
  `open_project` opens a bot, closes with its plugin, and counts as new until a fill succeeds. The plugin must be at a
  `-SNAPSHOT` version.
- **A bot follows a renamed plugin** (2026-12-19, `24` §10 *Former names*): adding a plugin whose pom names an
  installed plugin in `botmaker.plugin.formerly` removes the old entry (`MavenService.Shadowed.Why.RENAMED`); at the
  bind the values on this PC name the new coordinate (`BotValues.followRenamed`, its identities and calls too) and
  this PC's folder of the new coordinate starts as a copy of the former's, its classes in the new package
  (`HostFolderRename`). The bot's own files move by the move banner as before.
- **The assistant declares facts and choices** (2026-12-18): the `params` tool's `add` takes `during_run` (the
  parameter is `@Param.Shown(changes = DURING_RUN)`) and `facts` (its group is marked `@Facts`, made when missing,
  `JavaParameters.markFacts`), and `add_choice` writes a `@Choices` class's method
  `Choice.from(Fact::list).ranks(Group::param)` by JDT (`project.params.ChoiceEdits`, `JavaChoices.put`), read back by
  `ChoiceReader` before anything is written, so a refusal leaves no file behind. The Parameters window no longer heads
  a `@Choices` class or the bot's marker annotation as an empty group (`JavaParameters.holdsGroup`).
- **The names a choice offers** (2026-12-18): `project.params.JavaChoices` reads the bot's `@Choices` classes, finds
  the one ranking a parameter, and gathers the names its list fact holds in every scope folder of its `FactStore`,
  read only, never repairing the store.
- **A run answers in its own window** (2026-12-18): the run's agent takes a plugin's `AskWindow` beside the host's
  ask, whichever answers first wins; an answer given in the window is told to the core, which closes the question for
  every client and refuses a later answer as answered elsewhere.
- **The assistant answers what a run asks** (2026-12-18): `run_state` lists each open question with its id, kind,
  prompt, choices, and a value's type and start; the new `answer` tool answers one by id, a choice by its label, an
  ordered one by its labels ranked, a value as typed or as a slot takes it. The answer is checked first; the first
  answer from any client wins and closes it everywhere. A secret is never answered by tool.

### Changed

- **A run asks the contract's questions** (2026-12-18): `PluginChannel` sends a `Question` with its kind, labels, type and
  spelled start (`CoreEvent.InputAsked` gains `type` and `start`). A client still answers a choice by its label and a
  plain value by its text; `run.AskAnswers` turns that into the position or the Java the run reads, refuses what does
  not answer it, and says which older kind a client draws the ask as. A value no line answers (a `Duration`) is not
  sent to the phone, and Studio says to answer it in the run's window, until that window comes.

- A plugin's value added to an open set is checked by plain equality against what its Java reads back (2026-12-17):
  botmaker-java's `Alike` is gone, and a chain type is asked of `Chains`.

- A run's telemetry frame says which run it came from (`CoreEvent.RunFrame` gains `runId` and `lone`), and a run of
  several started at once now tells its frames too, marked not lone: the one run's listeners hear only the lone run's,
  as before, and the dashboard keeps only the lone run's (plan `2026-12-15-explore-live-runs.md`).
- A run's capture leaves the pilot: `RunViews`, `TargetCapture` and the routes (`PilotRoute`, `PilotRoutes`, now
  `RunRoute`, `RunRoutes`) move to `com.botmaker.core.runview`, for whatever else shows a run. No behaviour changes.

### Added

- A bot that skips releases meets each one's rules (2026-12-16, `migrate.Walk`): an upgrade walks the released
  versions between the one it leaves and its target whose sources jar ships a rule, a deprecated element's own body
  being one, oldest first and in memory, before the move it always made. The bot's own rules go first and win at every
  step; default rules are seeded only at the end, for what is still broken against the jars the bot left. A release
  that cannot be listed, fetched or resolved is passed over and said; the result says what each release carried over
  (`PluginUpgradeService.Repaired.carried`). A downgrade walks nothing.
- An upgrade never does twice, or loses, what a use's part does (2026-12-16): a part holding a call, a `new`, an
  assignment, `++` or `--` that a rule's body puts in more than once, leaves out, puts under a condition, a loop or a
  lambda, or puts before a part the bot evaluates first, is left as written and its function marked, with why. A lambda, a method reference, a value's factory (a static method answering its own type),
  a record's constructor, wither or accessor count as doing nothing, so `Node.of(x).after(List.of(…))` still drops its
  parents. A rule whose last parameter is varargs takes a call's trailing arguments as written, none included.
- An upgrade rewrites the uses of a plugin's deprecated element by the element's own body when no `@Migrate` rule
  names it (2026-12-16): `holding(x) { return members(x); }` is its own rule. The bot author's rule wins, then the
  plugin's, then `@Migrate.Dropped`.
- A run can be recorded as a video (`Request.Record`, `CoreEvent.Recording`, `runview.RunRecorder`): what its views
  show, 12 pictures a second through the `ffmpeg` on the `PATH`, into `~/Videos/BotMaker/<bot>/` (the XDG videos
  folder) and never published. Its look (`CoreEvent.Recording.Look`) is `BOXED`, each picture painted by the run's views
  (`RunView.paint`) with what the run found and clicked, or `PLAIN`, the screen alone; the bot's own run's telemetry now
  reaches its views for that. Turned on before a run it records that run from its start; during one, from there; it is
  off again once the video is saved. `run_bot {record: boxed|plain}` records the run it starts, and `run_state` says
  whether one is recorded and where the last video is.
- A plugin lists the open bot's live runs and watches any one (`Runs.going`, `onGoing`, `watch`, served by
  `HostRuns`): the runs of this PC's run registry, oldest first, rechecked once a second while anyone listens; a watch
  hears its own run's telemetry only, and, in a client with a screen, pictures of what the run's views show
  (`runview.RunCapture`: one grab thread per watched run, `run-capture-<runId>`, at most 12 a second, gone with its
  last watcher). Each watched run's views hear its telemetry (`RunView.telemetry`), so a run of several that picked
  its own device can say which.

### Fixed

- **A rename reaches the values on this PC** (2026-12-18): `run.values.ValueRenames` plans, before a rename in the bot
  lands, the stored values that use the renamed name (an enum constant a list holds, a class they import), found by
  binding against the bot as it is, and writes them as one commit of `BotValues` once it landed
  (`BotValues.sources`, `BotValues.rewrite`). A renamed enum constant left this PC's value naming the old one, so the
  next run's variant did not compile. Values kept for a called bot are left alone. A write that fails puts back the
  files it already wrote, so the values change whole or not at all.
- A migration rule whose body declares a name (a lambda's own `a`) leaves a use that reads the bot's `a` as it was and
  says so (2026-12-16); it was put inside the lambda, where `a` is another.
- A plugin source that only marks an element `@Migrate.Dropped` no longer hides that element from the upgrade.
- A bind moves a plugin's parameter that the plugin now declares as a value of the bot out of `params/` into its
  holder class, `static`, its body kept and its `@Param.Shown` dropped, or removes the group's copy when the holder
  has it already (`MisplacedParams`). The SDK's eleven tuning values (confidence, delays, patience…), values since
  2026-12-03, had stayed in bots' `params/…/Settings.java`: the Parameters window still offered them, a value kept
  on this PC overrode the bot's in runs, and the map's tools read the bot's, so a run and a tool disagreed on a
  screen.
- A plugin's parameter no longer says it is declared by `com_github_botmakerdev` (the folder's mangled groupId): it
  says only that its value is yours to change, under the plugin's name the window already shows.

## [0.5.2] — 2026-12-15

### Fixed

- Linking a published bot as a call works: no Maven repository serves a bot's `.bmk`, so a release no copy on this
  PC holds is now downloaded as the signed catalog lists it, from the author's GitHub release, checked against its
  pinned sha256, and kept in `~/.m2` where a compile finds it (`calls.CatalogReleases`).

### Changed

- Built against botmaker-cli 0.16.2 (was 0.16.1).

## [0.5.1] — 2026-12-14

### Changed

- Built against botmaker-cli 0.16.1 (was 0.16.0).

## [0.5.0] — 2026-12-14

- **A Point edits again** (2026-12-14): `ConstantValues.chained` refused `set(Object)` for any class with a method
  answering itself, the SDK's `Point` (`offset`) included, so OK in its *Edit values…* dialog wrote nothing.
  A class a plugin declares is written whole by its factory, so it is no longer refused; a value only its calls build
  still is.
- **A plugin block picked on the canvas lands again** (2026-12-14): a palette pick crosses to the core naming its
  facade class, and the core read that name with its own loader only, which holds no plugin's classes; every plugin
  call picked in Studio (Wait ▸ seconds) was refused unread and nothing was drawn. `EditPayloads` now reads a class
  name through the bound plugins' loader when the core's own lacks it.

- **Which constant an expression names** (2026-12-14, plan `2026-12-14-tools-read-expr-parts.md` phase 1):
  `HostPluginValues.member(set, named)` reads a `HostExpr` constant's node through `ManagedConstants.Lookup`, as
  javac resolves it (`HOME.market` inside `Screens`, `Screens.HOME.market` elsewhere), and a nested class's constant
  (`HOME`, `Screens.HOME`) by its name in the class carrying the set (`BotExprs.member`).

- **Imports cross as nodes** (2026-12-14, plan `2026-12-13-plugin-expressions.md` phase 11): every writer of a value's
  imports (`ManagedHolders`, `NestedClasses`, `JavaParameterEdits`, `PoolEdits.Shape`, `BotMethods`, `MigrationSteps`,
  `BotExprs`, `ManagedConstants.Lookup`, `EditSession`, `BotValues`, …) carries `Name` nodes. Text is read into a node
  only at an edge: `EditPayloads`' and `CanvasEdit.InsertStatement`'s JSON, a binding's or a class file's name, and a
  `@Migrate` rule's; and back to text only for javac's input (`TrialCaller`) and `Canonical`'s output.
  `JavaManagedEdits` lost its own import writer for `ImportManager.addImportReplacing`.

- **A value context answers its refusal from `set`** (2026-12-14, plan `2026-12-13-plugin-expressions.md` phase 10):
  `HostValueContext.set(Object)` answers why not and still tells the status line; `write(Object)` and the `Object`
  overload of `HostPluginValues.addClass` are gone with the contract's. `source()` stays a public method of the host's
  own, no longer the contract's.

- **No weave step, and a run's unwritable value is refused by name** (2026-12-14, plan
  `2026-12-13-plugin-expressions.md` phase 9): the pom runs no weaver; a host value the grammar cannot write
  (`HostValueContext`, `ConstantValues`) fails with `ValueGrammar.unwritable`'s message, naming the type.

- **The host hands back what a write made** (2026-12-14, plan `2026-12-13-plugin-expressions.md` phase 8b part 2):
  `StudioServices.parameter(type, ParameterWrite)` and `component(type, set, record, component)` find the declared
  parameter and record accessor by their declarations (`BotExprs.component`, `NestedRecords.holderName`), and
  `PluginValues.runParameter(Expr)` reads the owner and name off the expression's node (`BotExprs.named`), never off
  a label. Asked as a `Params.Of`, every parameter fits and reads as its stand-in, so a readout can hold the fact a
  write declared. A plugin's class reference (`Map.Entry::getKey`) is found among the grammar's classes by its path, so a
  plugin qualifies nothing.
- **The host finds a bot's method or enum constant as typed** (2026-12-14, plan `2026-12-13-plugin-expressions.md`
  phase 8b): `StudioServices.reference` reads the reference with JDT and looks it up in the bot's sources
  (`BotExprs.reference`), its nesting and arity, its receiver counted, and writes it with its import.
- **The host names a plugin's constants and parameters** (2026-12-13, plan `2026-12-13-plugin-expressions.md`
  phase 8): `StudioServices.constant(type, set, member)` answers the bot's constant of a plugin's open set as an
  `Expr` (`BotExprs.constant`), `parameter(type, runParameter)` its parameter; a plugin matches no label.
- **A plugin declares a constant, a field or a class from its calls** (2026-12-13, plan phase 4):
  `PluginValues.add(set, member, Expr)` and `addClass(set, member, Expr)` write the expression whole, checked by the
  type it builds (`DeclaredValues.notAnElement` by class), nothing evaluated.
- **A plugin gives and takes an `Expr`** (2026-12-13, plan `2026-12-13-plugin-expressions.md` phase 3):
  `HostValueContext` answers `expression(Type)` and writes `set(Expr)` as an edit of the value as it stands;
  `set(Object)` of a value its calls build is refused, naming `expression`. `StudioServices.constants`/`parameters`
  list the bot's constants and its parameters and facts of a type, each an `Expr` naming it with its import
  (`BotExprs`), and a written `Farm::name` reads back as a parameter. `PluginValues.appendCall(method, Expr)` writes
  the call whole (`PluginWrite.AppendCall` carries it as one `JavaValue`).
- **A parameter of the bot's own enum can be set** (2026-12-12, plan `2026-12-11-press-first-of.md` phase 4): a group
  method returning `List<TwoStepWay>` was read-only ("type argument TwoStepWay is not a known value type"); its body is
  now read through the bot's own names (`BotEnums.holds`), its type resolved with the bot's enums
  (`BotRecords.enumNames`), so the row is editable.
- **The bot's own enums and their parameters, by tool** (2026-12-12, plan `2026-12-11-press-first-of.md` phase 3):
  `add_enum` writes an enum of the bot's own in `params/bot/` (`BotEnums`); `params add` takes the bot's own types
  (`List<TwoStepWay>`) and an optional starting value, read with the bot's constants. A plugin's new record is
  checked against its read-back by `Alike`, so a plugin's stand-in of the bot's enum no longer refuses the write.
- **A bot's own enum reads in a plugin's value** (2026-12-12, plan `2026-12-11-press-first-of.md` phase 2): every
  top-level enum of the bot no plugin marks is a set of `ManagedConstants.Constant`s, each holding botmaker-java's
  `EnumStandIns` copy, so `Do.pressFirst(Running::twoStepWays, TwoStepWay.TAP_YES, …)` reads and is spelled
  `TwoStepWay.TAP_YES` with its import; before, the whole step read as nothing.

- A migration's parts are its factory's alone (2026-12-12, plan `2026-12-11-recorded-chains.md` phase 8):
  `MigrationSteps.parts` no longer counts declared links, which the contract dropped.

- **A plugin value's chain is edited in place** (2026-12-11, plan `2026-12-11-recorded-chains.md` phase 4):
  `HostValueContext.write` passes the value as it stands (`current()`) to `ConstantValues.write`, which hands it to
  `ValueGrammar.rewrite`, so a tool's edit of a chain read from the bot keeps its comments and line breaks. A woven
  value with no calls is refused with "Do has no calls: build it by Do.press(…) and its links." The pom weaves the
  test fixture of `core.plugin.chainfixture`.
- **A refused start says why in the MCP's trace** (2026-12-09): what the core says while a start goes (its compile, a
  refusal such as a value that does not compile) is a `[BotMaker]` line of the run log, so `run_bot` and `read_trace`
  show it instead of an empty "It did not start".
- **A pin sets a parameter no pool fills** (2026-12-09; a lone run first, then each of several runs by its row and a
  dry run's count): `run_bot`'s pin of a marked parameter no pool
  fills, spelled as a plugin's pool is (`com.botmaker.sdk.api.bot.SdkValue$Id.PLAN=Plans.LINK_GOOGLE`), is that
  parameter's value for this run only, laid over the dealt row and the kept facts (`RunVariants.split`); the values
  on this PC are not touched. A pin of a parameter a pool fills is refused, naming the pool; one naming neither a pool
  nor a parameter is still refused by the dealer.
- **`Bots.X` is a constant a plugin's value may hold** (2026-12-09): `ManagedConstants` reads each `CalledBot` of the
  host's `calls/Bots.java`, so `Do.then(Bots.GOOGLE_CHOOSE_ACCOUNT)` reads as that bot and is written back as the
  constant; `PluginValues.calledBots()` lists the pom's call links by name.
- **Two open bots each read this PC's values** (2026-12-09): the one copy serving a plugin's values of this PC read
  with the latest bind's grammar, so after a second bot bound the SDK the first one's account book read as the other
  loader's classes and came back unread (its run dealt no account and the reference device). A read now uses the
  asking project's grammar when its set binds the serving build (`HostFolders.asking`), and
  `HostServices.hostValues()` runs each call inside that project's set. A start of several runs (and so `run_bot`'s
  dry run) dealt with the services of the bot Studio showed, its `keepsState` among them: it now runs in its own
  bot's set (`OpenProject.runSeveral`).
- **A called bot gets its caller's plugin values** (2026-12-09): a called bot that keeps no values on this PC had no
  marker owners, so the row's plugin parameters (the place) never reached it and it ran on its own reference device.
  `run.variant.ClasspathMarkers` reads the `@ManagedMarker` annotations off its classes and their owner off the jar's
  pom. The picks of a pool lent to calls (`PluginPool.lentToCalls`) are laid over every called bot last but its sets
  (`RunVariants.lent`, `TreeVariants`).
- **`ProjectVcs.sinceNearestTag`** (2026-12-09): the nearest tag `HEAD` contains and how many versions past it, which
  Studio's call picker shows for a dev copy.
- **A bot may call several versions of one bot** (2026-12-09, plan `2026-12-09-called-bot-copies.md` phases 2–3): a
  call link is a pom property `botmaker.call.<NAME>` = `groupId:artifactId:version`, not a `<type>bmk</type>`
  dependency, so Maven never picks one version. Each link is a copy: its own constant in `Bots.java`, its own node of
  the call tree, found by its own version (no nearest-wins). A copy's default name is the artifact's for the first,
  then `_<version>` or `_DEV` (`calls.LinkNames`); a name taken, a copy linked twice, a cycle or a bad name is refused.
  Values stay the bot's: every copy runs on the values the top keeps for that bot. `LinkBot`, `UnlinkBot` and
  `ApplyUpdate` name the link (`name`, blank for the default); linking drops an old bmk dependency of that bot. A
  library-bot stays a bmk dependency, one version. A pom's old call dependencies are not moved: relink them.
  `calls.CallCandidates` (phase 4) lists what a bot could link: this PC's projects (a dev copy each, its pom's
  version) and the catalog's bots (each release not yanked, by its tag), one row per coordinate, the caller left out;
  offline, the projects only. The MCP tool `bot_calls` (phase 5, `assist.BotCallsTool`) lists the open bot's links
  and where each copy is, lists candidates, and links or unlinks through the same `LinkBot`/`UnlinkBot` as Studio.

- **A plugin's value may name the bot's own constants** (2026-12-09): a managed method is read through the bot's
  names (`ManagedConstants.Lookup`), as a parameter is, so the SDK's `shades()` holding `States.Blocks.LOADOUT_1` or
  `Screens.HOME` is editable. It was read as written by hand, and every write to it was refused ("no shades value
  BotMaker can write").
- **A bind removes a value its plugin no longer declares** (2026-12-07): a mark whose id is gone (the SDK's
  `DO_SETUP`) is removed, or kept unmarked while the bot names it, on every bind
  (`ManagedRepairs.leftoverFields`), as an upgrade does. A dev-mode reload of the same `-SNAPSHOT` runs no upgrade,
  so such a bot stopped compiling.
- **An upgrade retypes a declaration a new return type left behind** (2026-12-07): a method that kept its name but
  now returns another class (the SDK's `Button.types(…)`, a `TextField` now) breaks no element for a rule, so its
  field or local of one variable set by a jar's call is declared as the class its value now has (`migrate.Retypes`), kept only when every
  retype ends its error and the bot breaks nowhere new.

- **An upgrade repairs a type that only moved package** (2026-12-07): a whole type the new jars lack by its old name is
  seeded as a `@Migrate(kind = TYPE)` rule to its move (`migrate.MovedTypes`: the one top-level class of the new
  classpath with its simple name, kind, superclass and every public member and nested type), so finishing rewrites
  its uses and imports; its members get no rule of their own, and `new Old(…)` keeps its call under the new name. The contract's `Param`, `Pools`, `Pool` and `Claims` imports, already broken before the move,
  are pointed at bot-api by `JavaParameterEdits.moveContractImports`, and a `@Param.Shown` written twice on one method
  is dropped (`JavaParameters.stripRemovedMembers`).

- **A plugin's run pins are values** (2026-12-06): `HostRuns.start` writes each `Pin.of` value with the bot's grammar
  as the dealing writes an element (`Canonical`), hands a `Pin.written` one on as its user wrote it, and refuses the
  start, on the status line, when a value does not write.
- **A run rests a pool's candidate** (2026-12-06, plan `2026-12-06-tool-walks-and-rests.md` phase 2): the agent
  serves bot-api's `Rests` (`RunRests`), which rests what the run, or a run that called it, holds for a parameter, else
  by its type's pool, in the run registry's `.rests` file, written under its lock; a rest past its time is dropped as
  it is read. Every dealing leaves a resting candidate out (`Dealer.Request.resting`), a pin's too, and says
  "… rests until 21:40: why" (`Reason.Kind.RESTING`) where it is why fewer runs fit; a dry run lists every rest of the
  bot's pools. The core's MCP tool `rests` lists them (an e-mail address masked) and clears one by its id, or all.
- **A run rests its identity** (2026-12-06, phase 3): a held run's plan names the bot's parameters in declaration
  order (`RunPlan.parameters`, read from its sources), and `Rests.restIdentity` rests what the run holds for the first
  of a `Key.Identity` class, as `KeyTypes` chooses it, its own pool's hold first, then its type's. The SDK's end screen
  asks it, so the run knows no parameter of the bot.
- **Every lone run is dealt a row** (2026-12-06, the user's call; plan `2026-12-06-tool-walks-and-rests.md` phase 1):
  ▶ Run, `run_bot` without `runs` and a plugin's run entry deal one row as `runs:1` does (`PooledRuns.dealOne`),
  under the registry's lock, against the live runs and the deal history; the run's variant compiles that row, its calls
  get it, and its `HeldRun` holds it until the run ends. With nothing free it is refused in the dealer's words. Before,
  a lone run held no candidate, so a pooled parameter (a Google account) kept its blank default. `Request.Run` and
  `Request.RunEntry` carry `pins`, `run_bot` takes `pins` without `runs`, and `HostRuns` serves the contract's
  `Runs.start(entry, arguments, pins)`. A debug run and a ▶ Try stay undealt. A registry folder that cannot be written
  now refuses a lone run ("the live runs could not be read"), where it used to start with its claims unchecked: a
  dealing without the live runs could put two runs on one account.

- A pool for a type fills the whole call tree (2026-12-06, the user's call): what it dealt a pooled run (the SDK's
  `type:GoogleAccount`) is written into each called bot's own parameters of exactly that type too, in their order
  (`RunVariants.byType`, `TreeVariants`). A caller writes `Calls.call(Bots.X)` with no set, and the bot it calls signs
  in or out with the run's account. Before, a called bot's own parameter kept its blank value: the row was keyed by
  the top bot's marks only.
- `calls/Bots.java` offers setters for a called bot's own parameters only (2026-12-06, the user's call): a plugin's
  parameter (the SDK's capture, confidence, launch target…) is no longer a caller's to set; the called bot runs on
  what its top bot keeps for it. A builder of the GoogleSignOut bot went from about 25 setters to 3. Studio's *Bots it
  calls* lists the same.
- `device install` with a file on the reference device keeps the game as a layer (2026-12-06, shared's
  `Layers.fromFile`). While the reference runs, the install is refused, because it boots the AVD writable once no
  copy of it runs. A Play-page install (`pkg`) on a reference is refused: a running copy forgets it.
- A called bot's facts follow the account its caller set (2026-12-05, plan `2026-12-04-params-variants.md` phase 10):
  a called run's keys read the call's sets too, so `Bots.x().account(a).run()` files what the called bot read under
  `a`, and a call for another account starts without it. Before, every called run of a bot shared one folder.
- `mark_params` (2026-12-05, plan `2026-12-04-params-variants.md` phase 10, the user's call): an MCP tool that gives
  each parameter of the bot with no id a constant of the bot's own marker (`BotMarks.markAll`), the marker written
  first when the bot has none. A bot made before ids had no way to run or be called: phase 8 removed the open-time
  pass. It reads and answers no value; nothing runs it on open.
- Java that compiles, enforced (2026-12-05, plan `2026-12-04-params-variants.md` phase 9): `calls/Bots.java` is written
  through `SourceWriter` with `Check.COMPILE` (a `CompileGuard` over the bot: an error the file gains refuses it, the
  old file stays, a WARN says why; `PARSE` until the classpath is resolved). A link, unlink or update whose
  `Bots.java` would not compile is not kept: the pom goes back and the ask is refused with the error. A plugin upgrade
  compiles the bot on its new versions after the pom moves (`ProjectUpgrade.run(rows, writer, Compiles)`,
  `Compiles.BASE` by `Variants.base`); a failure is a line of what is left for the user, nothing rolled back
  (the user's call); *Migrate first* compiles nothing. `SourceWritesTest` names every main class that writes a file,
  with its reason. `CoreLayersTest` read only up to each file's first line comment (its pattern ran to the end of the
  file); fixed, it found two `ASTNode.copySubtree` calls, now `JavaLevel.copy`. Both tests now skip text blocks,
  strings and chars as well as comments. A link change is judged against the `Bots.java` the links made before it,
  so an earlier broken link does not block another; a regenerated `Bots.java` takes no safety version. The upgrade's
  compile runs on a thread of its own. A call's sets are laid after the called bot's facts (`RunVariants.called`):
  a kept fact no longer silently beat a caller's set.
- The Parameters window's tree (2026-12-05, plan `2026-12-04-params-variants.md` phase 7): `SharedGroups.bots` (was
  `read`) is public, so a window reads the tree once and asks `of(List)` again after each edit; a `Bot` carries each
  plugin's version (from its jar's repository folder) and a `Member` its `pluginVersion`, its Java for showing
  (`java()`), `set` for one bot and `follow` back to its author's default; `SharedGroups.own` lists a bot's own
  parameters. `JavaParameters.tree`, `key` and `setShared` (a `SharedSet`: the row as stored and why a bot was not written) serve
  Studio's window.
- Shared plugin parameters (2026-12-05, plan `2026-12-04-params-variants.md` phase 6): `project.params.SharedGroups`
  groups the plugin parameters of a top bot and the bots it calls by key and `TypeShape`, each bot read with its own
  plugins (its base build loaded, its plugins' markers found by their jars' poms); a bot's own parameter is never
  shared. `Group.set` writes every member in the top's private project in one commit, one undo
  (`BotValues.writeAll`); `mixed()` says their values differ. A new link (`Request.LinkBot`) is seeded with each
  group's edit its other members agree on (`SharedGroups.seedLink`). The Parameters window shows them in phase 7.

- Facts shared across bots (2026-12-05, plan `2026-12-04-params-variants.md` phase 5h): a library-bot is a bot whose
  pom says `<botmaker.library>true</botmaker.library>`, linked as a called bot is (`<type>bmk</type>`).
  `calls.LinkedLibraries` finds each one the bot links (its folder in dev mode, else its `.bmk` unpacked below the
  cache), compiles it against the bot's jars with its pom as `META-INF/maven/<g>/<a>/pom.xml`, and puts its classes and
  resources on the bot's classpath (the open project's resolve and `Variants.Libraries.MAVEN`). A library is never
  called: the call chain and `Bots.java` leave it out. Its markers own their ids in every bot that links it
  (`ParamIds.Owners.libraryMarkers`), `BotMarks.declared` holds its groups, and a variant reads a library group's source
  from the library. So two bots using one library's facts read and write one store, under the library's coordinate;
  a bot's own facts stay its own. The store records the newest library version that asked (`FactStore.NEWEST`): a
  newer version repairs once (its read drops facts it no longer declares or declares as another type; never at an equal
  version, so a library half-edited in dev mode wipes nothing), and an older version may not write a fact the store
  holds as another type; both decided under the store's lock. A side run gets the libraries too. A library's `.bmk` is
  unpacked whole or not at all, its pom written atomically, and its parsed `params/` reused until a file changes.
- Shared readings reach live runs (2026-12-05, plan `2026-12-04-params-variants.md` phase 5g): a reading a run keeps in
  a shared fact scope is pushed to every other live run reading in that scope, never back to its writer
  (`RunTelemetry.push`). A run waits for pushes by a `RunPushed.KIND` ask the core holds open and answers once a reading
  comes; a reading waiting for the run's next ask is replaced only by a newer one of the same fact. Only a reading the
  store kept is pushed, never one a newer stored reading won over (`FactStore.newest`). The run holds it only when newer
  than its own and than its forget (`ParamsMemory.heard`); one whose parameter it cannot find yet (before the runtime
  gives its groups, or while a generation reloads) waits and is tried each second. A forget is not pushed.
- Values per identity (2026-12-05, plan `2026-12-04-params-variants.md` phase 5f): a bot's first parameter whose type
  implements bot-api's `Key.Identity` is the run's identity, and each identity keeps its own edits in the bot's values
  on this PC, under `identity/<hash>/` (`BotValues.identity`, the folder an HMAC of the identity's value under this PC's
  secret). A run starts on this PC's values, then its identity's edits, then its pool row, then its facts
  (`RunVariants.Start.identity`); a change it makes during the run of a parameter its identity has an edit of goes to
  that edit. The identity comes from this PC's values and the row, never from its own edits. `ThisPcValues` shows and
  edits the identity bound around a call by `ThisPcValues.as` (the Parameters window's own calls only); the identity
  parameter is never edited per identity, nor made the starting value from one.
  `CodeExecutionService.identities` lists the identities the Parameters window offers: the parameter's value now, then
  its pools' candidates, read off the last compile.
- Fact scopes (2026-12-05, plan `2026-12-04-params-variants.md` phase 5e): a run's facts are filed by its scope, not by
  its starting values. A facts group is one marked by bot-api's `params.Facts`, so a bot with no plugin keeps facts
  too; its scope is the run's start scope, every axis part and the key parts the group names, owned when it holds a
  lock of capacity one the run already holds, else shared. A lone run now holds its locks before it starts; a debug
  run or a try holds none, so it owns no scope and never commits an owned scope's leftovers; a lone run's facts are committed before its locks
  go. A shared fact forgotten is kept when
  a newer reading is stored. The canvas locks a `@Facts` group by bot-api's name, no plugin loaded. `run.values.FactStore` keeps them under `<config>/facts/<groupId>/<artifactId>/`,
  a folder per scope named by `ScopeHash` (HMAC with this PC's secret); an owned scope is committed at its run's end,
  that folder only, a shared one keeps the newest reading and is committed on a one-minute timer. `FactKey`, the facts
  in `BotValues` and the live-run count are gone; facts kept before are not read.
- The dealer sees session locks (2026-12-05, plan `2026-12-04-params-variants.md` phase 5d2): a complete candidate row
  asks the start step its locks (`Dealer.Request.starting`, `Dealer.StartLocks`, filled with the row's keys and asked
  once per row by `PooledRuns`); a row whose session lock is full goes on to its next candidate instead of being dealt
  and refused at its hold, and the dealing says which lock closed it. Within one dealing a scope holds no more rows
  than the least capacity any dealt row asked of it.
- A run's keys (2026-12-05, plan `2026-12-04-params-variants.md` phase 5d): every parameter whose type implements
  bot-api's `Key` gives the run a key, its value the last layer's body (or the author's default) hashed with its type
  (`run.locks.RunKeys`, `run.variant.KeyTypes`); the first of a `Key.Identity` type keys it under `Key.Identity`'s
  name too, and a value written `Type.none()` keys nothing. A plugin's lock with a key part (`ScopeKey.Part.key`) is filled from
  them before the hold, and the run's keys join its scope; a lock naming a key the run lacks is not taken. A lone run
  now asks the plugins' start step too, and is refused with a status line when a lock it needs is full
  (`HeldRun.Busy`).
- Typed locks (2026-12-04, plan `2026-12-04-params-variants.md` phase 5c): `run.locks.LockRegistry` counts the
  plugins' `Lock`s of every live run of this PC, every bot's, value by value and up to each lock's capacity, kept in
  the run registry's entries (`LiveRun.locks`, `LiveRun.scope`), so they go with the run's process. A pool's
  candidate brings its locks to the dealing (`Dealer.Source.locks`), a plugin's start step gives a pooled row its
  scope and session locks at the hold, setup holds take the pool's locks too (`RegistryHolds`), and a run's agent
  serves `RunLocks` (`RunLocksService`). A bot's own `Claims` key conflicts only with another claim; no element is
  claimed by its text key any more.
- Typed values path (2026-12-04, plan `2026-12-04-params-variants.md` phase 5b): a bot is a `Coordinate`, a group a
  `GroupName`, a fact folder a `FactKey`, a parameter a `ParamKey` from a run's change to a call's sets
  (`RunKept.Change`, `CallAsk.Value`, `TreeVariants.forCall`, `RunVariants.keep`). No `pkg.Group#method` key is left
  in the values path. A run's change of a parameter with no id lasts the run, saying so. A build javac refuses is
  `Variants.NotCompiled`; `CallAsk.Answer`'s ending is an enum.
- Call trees (2026-12-04, plan `2026-12-04-params-variants.md` phase 5): a called bot's values are the top bot's, kept
  in its private project under `calls/<groupId>/<artifactId>/` (`BotValues.calls`). Before a run starts, its links are
  flattened into a `CallTree` (one entry per coordinate) and each bot's variant is compiled (`TreeVariants`): those
  values, then the run's pool row for the plugin parameters the bot shares, then the bot's own facts; a value that does
  not compile refuses the start, naming the bot. A call's sets are a variant derived at the call; one that is not a
  parameter, or does not compile, ends the call `Failed`. A plugin's call (`HostCalls`) runs the bot on its own values
  with the plugin's over them. `CallAsk` carries the sets only: the caller's own values (followed parameters) are gone.
- Facts in the private project (2026-12-04, plan `2026-12-04-params-variants.md` phase 4): a fact a run reads is kept
  in `BotValues` under `facts/<key>/` with its read time (`@Param.Kept`), written at once and committed once at the
  run's end (or at the next run's start, after a core that stopped mid-run). The key is a `FactKey` hash of the
  starting values of the parameters the group's `@Param.KeyedBy` names, `default` with none, so no value is in a path;
  `run.variant.FactGroups` reads both marks off the base's classes. A run starts with its key's facts compiled into its
  variant (`RunVariants.start`, whose `Start.facts` its keeper files facts by); a fact whose parameter is gone or
  changed type is left on disk and not answered. The run's change goes as `RunKept.Change`, its time included
  (`CallAsk.Value` lost `json`/`read`). The commit waits for the changes already heard (`RunTelemetry.close`, the
  keeper's `ended`) and for the bot's last run keeping facts (`RunVariants.Kept`); a called run keeps its facts too. A
  key value is written one way, and one equal to its declared default counts as none.
- Parameter ids (2026-12-04, plan `2026-12-04-params-variants.md` phase 0): `ParamIds` reads each parameter's
  `ParamKey` off its one mark and refuses an unmarked parameter, two marks, two parameters of one id and a bot whose
  coordinate is a plugin's. `BotJvm` passes `-Dbotmaker.bot=<groupId:artifactId>`.
- Parameter ids written (phase 0b): the bot's first parameter writes its marker, `params/bot/<Entry>Param.java`
  (`<Entry>BotParam` when that name is taken), and each new parameter of the bot's own, or one a plugin adds unmarked,
  gets a constant of it (`BotMarker`, `BotMarks`). A method rename keeps the id and writes no rule
  (`JavaParameterEdits.renamedInGroup` is gone); `BotMarks.renameId` renames a constant, moves its marks and writes a
  `@Migrate(kind = FIELD)` rule in the marker's `Id`, which upgrade rules skip. Once the plugins are bound, the open says
  what `ParamIds.check` refuses (or a pom with no coordinate, `NO_COORDINATE`), and the core's run check refuses a
  run for it.
- No compatibility with older parameter storage or older bots (2026-12-04, the user's call; plan phase 8 done early,
  with no migration): `BotApiMigration`, `CalledCopies`, `FieldParameters`, `FieldAudience`, `LeftoverFields` and
  `BotMarks.markUnmarked` are gone, so an older bot is no longer repaired on open and an unmarked parameter is
  refused, not marked. The assistant's `params` reset and `delete_field` tools went with the leftover `@Param` fields.
  `CalledInputs` reads a called bot's `params/` package only. `RunWriterJar` brings bot-api's `ValueSpeller`.
- A bot's values on this PC (phase 1): `run.values.BotValues` keeps the parameters the user changed in a private
  project under `<config>/bots/<groupId>/<artifactId>/` (pom, git, a commit per change, undo by `history()`), each a
  method of its group's class carrying its mark, found by `ParamKey`. `refit` follows an edit through a moved method
  and the marker's rename rules; one whose id is gone or whose type changed shape becomes an orphan
  (`src/orphans/no_key|shape/`), which `match` gives to another parameter and `discard` drops. On open and on each
  plugin reload (`BotValuesFit`) the values are refitted. An older bot's `.botmaker/values.lines` is not read (no
  compatibility with the older storage, the user's call). `plugin.ValueProject` is the pom, git and commit half that `HostProject` and `BotValues` share;
  `HostFolderHistory` serves both.
- The Parameters window edits the values on this PC (phase 2): `JavaParameters.scan` shows a group's parameter with
  the user's value (`ThisPcValues`), an edit and *Forget* go to `BotValues`, never into the declaration's body (the
  author's default), and *Make this the starting value* writes the body, then drops the value on this PC.
  `JavaParameters.orphans`, `matchOrphan` and `discardOrphan` serve the window's orphans. `JavaParameterEdits.setReturned`
  is gone. Until phase 3 no run reads the values on this PC: every run takes the declared defaults.
- Base and variant builds (phase 2): `run.variant.Variants` compiles a bot whole once per source hash (`base-<hash>`)
  and the parameter groups some values change over it (`var-<hash>`, in-process `javax.tools`), both below
  `target/botmaker-variants/`, kept from pruning while a run `use`s them; `VariantSource.merge` writes each changed
  group's Java from its declaration and the layers of values, the last winning, refusing a key no parameter has.
  `SideRunner.buildForCall` and `CallBuild` are gone: a call, a run of a bot that is not open and a side run start on
  a `Variants.Variant` or `Base` (a side run no longer compiles into `target/classes`).
- Runs start on variants (phase 3): `run.variant.RunVariants` lays the values on this PC, refitted first, then a pool
  row over the bot's base, and every start compiles its variant there: the open bot's run, ▶ Try, Debug, several runs
  (one variant per row), Home's runs, a side run and a call. The open bot's base is its own compile
  (`Variants.over`). A value that does not compile refuses the run, naming the group. `PooledRuns.Launcher` takes the
  run's row. A change during a run (`Params.set`, `Params.forget` of a `DURING_RUN` parameter) goes to the core as a
  `kept` ask (`run.agent.run.RunKept`) and into the values on this PC, labelled with the run (`RunTelemetry.Keeper`,
  on a thread of its own, so a commit never stalls the run's frames); a run's forget puts back the value it started
  on. The bot's folder is not touched. Debug keeps its changes too; Home's runs, side runs and calls keep none yet:
  they have no channel.
- Removed, before release, the per-run value path (`ParamAdvice`, `ParamServe`, `PooledMethods`, `PooledValues`,
  `WrittenValues`, `RunPlan.Pooled`, `StoredValues`, `StoredParameters`, `ValueLayers`, `FactStore`, `FactKeeper`,
  `FactWriter`, `RunRow`, `CallValues`, `DealtValues`, `ParamsMigration`): until the variants plan's phases 3–5, a
  pool deals claims only, a call's sets and a run's kept facts reach no run, and a Parameters edit writes the body.
- Facts are remembered per run (2026-12-04, spec `2026-12-04-per-run-values-design.md`): a run's kept value goes to the
  core as a `fact` ask on its channel (`FactWriter` in the bot's JVM, `FactKeeper` the one writer), into
  `<bot>/.botmaker/runs/<row>/facts.lines`; a row is what the run was dealt, hashed (`FactKeeper.rowOf`), none the
  `default` row. The next run of the row finds them, with their times, under the user's values in its values file.
- A parameter is declared once: `params/` is versioned (git no longer excludes it) and is the bot's only copy.
  Compile, a side build and a called bot's inputs read the declarations as ordinary sources; a bot still holding
  `starting-params/` is moved (`ParamsMigration`) before a home or side build. Bind, new groups, pools, renames,
  Forget and *Make this the starting value* write that one file (`JavaParameters.rewriteStarting` and `startingFile`,
  `MisplacedParams.Moves.starting` and `FieldParameters.Plan.starting` are gone). Forget no longer clears a
  `@Param.Kept` time from the declaration.
- A bot with no `starting-params/` keeps a group parameter's value as data: the Parameters window shows, sets and
  forgets a line of `.botmaker/values.lines` (`StoredParameters`), and *Make this the starting value* writes the
  shown value into the declaration's body and spends the line. A value `Canonical` cannot write is refused, said on
  stderr. The open-time pass `ParamsMigration` runs on every open of a bot still holding `starting-params/`, and
  reports what it moved. A bot not yet migrated keeps the old body edit.
- An ordinary run (a plain run, a pooled run, a run of a bot not open) hands its agent the bot's stored values
  (`.botmaker/values.lines`) as a file beside its plan; a run handed none of its own gets them, and a stale file is
  removed when none are stored.
- `ParamsMigration` moves a bot from `params/` + `starting-params/` to a declaration and stored data: the starting copy
  becomes the committed declaration, each changed value a private line of `.botmaker/values.lines`, both old folders
  copied to `.botmaker/old-params/` first, and `/src/main/java/**/params/` leaves the bot's git exclude. A value
  `Canonical` cannot write keeps its group's file as the declaration. Not run on open yet.

- A plugin parameter that follows its caller reaches the called run as the first layer of its values (`CallValues.followed`,
  the call's sets over it), read by the run's own grammar, not as a class rewrite; the called run's own calls still read
  it as handed. Plugin slices applied by `ManagedParam.appliedBy` are not done: the SDK still reads its parameters by mark.

- A call's sets are the last layer of the called run's values (`RunValues`, served by one agent advice over every
  `@Param` method) instead of class rewrites; a set of a missing parameter or to nothing refuses the call naming the
  key. A called bot's inputs are read off its declarations (`CalledInputs`), so `calls/Takes.java`, `TakesFile`,
  `TakesRead` and `CallInputs` are gone.

### Added

- **Every run can write a value** (2026-12-03): a bot whose classpath brings no `ParamsWriter` (one without the SDK)
  runs, tries, debugs and is called with the host's writer jar last on its classpath (`RunWriterJar`).

### Changed

- **A call's values are Java** (2026-12-03): the caller's grammar writes them and the called run's reads them against
  the parameter's declared type, with no per-type code between. A type no plugin of the called bot declares (a
  `Duration` without plugin-basics, an undeclared enum) now fails the call.
- Built against botmaker-sdk 1.14.0 (was 1.13.0).
- Built against botmaker-shared 0.13.0 (was 0.12.0).
- Built against botmaker-session 0.11.0 (was 0.10.0).
- Built against botmaker-studio-api 0.23.0 (was 0.22.0).
- Built against botmaker-plugin-host 0.16.0 (was 0.15.0).
- Built against botmaker-cli 0.16.0 (was 0.15.0).
- Built against botmaker-java 0.6.0 (was 0.5.0).
- Built against botmaker-bot-api 0.2.0 (was 0.1.0).

### Removed

- Beside it, a call sets a parameter of **any type** (2026-12-03): `Takes.java` has a setter for every parameter
  but one of a type the called bot declares itself, and a plugin's value or a list crosses as Java the caller wrote.
- **The `@Param.FromCaller` matching** (2026-12-03, spec `2026-12-03-called-bot-takes-design.md`; none of it was
  released): `CallChecks`, `CallTakes`, `ChainUpdate`, the matching of `CallInputs` and `CallValues`' caller-file
  layers, and what `CallLinks.link` added to the caller. A call hands only what it sets (`CallAsk.sets`, failing closed)
  and the plugin parameters that follow the caller; the entries below that name `FromCaller` are void.

### Changed

- **A call hands the called bot what it marks `@Param.FromCaller`** (2026-12-03, spec
  `2026-12-03-called-bot-inputs-design.md`): `calls.CallInputs` reads the marked parameters off the called bot's
  `starting-params/` and matches each by type (`TypeNodes.same`) to the caller's parameter, the call's `with` choosing
  among several; none, or several and none named, fails the call before it starts, saying which. The caller's value is
  what its run set, else was dealt, else its `params/`, else its `starting-params/`. Nothing else of the caller reaches
  the called bot: the copy's values and `calls/Links.java` are no longer read at a call. `CallAsk` carries `with`, and
  its values are the caller's own parameters, by their group's qualified name.
- **Linking a bot adds what the caller lacks** (2026-12-03, same spec): for each type the called bot marks
  `@Param.FromCaller` that the caller has no parameter of, `CallLinks.link` adds one to the caller's own group of the
  called bot's group's name, both copies, its value the type's blank; `Outcome.Linked` names them (`added`). Refused,
  nothing written, when two marked parameters take one type ("give them distinct types"), when one changes during a run
  or is a run-written group's, or when no bound plugin writes the type. `ChainUpdate` keeps only the version update and
  that step: `Change`, `Choice` and the copy's decisions are gone, `Update.adds` names what the caller gains, and
  `Request.ApplyUpdate` carries no choices.

### Fixed

- **A called bot keeps its own plan and settings** (2026-12-03): a call handed every parameter of the caller's plugin
  whose plugin had one that follows the caller, so a called bot ran on its caller's `plan()` (often none) instead of its
  own. Only the followed ones (the place, the capture) and what the called bot marks `@Param.FromCaller` are handed now
  (`CallValues.marked`).
- **A run of several can call a bot** (2026-12-03): each run `run_bot {runs}` starts gets its own channel, so its calls
  are served with what it was dealt and its cards are kept (`HeldRun.dealt`); a dealt run's call failed with *calls are
  served only in a BotMaker run*.
- **A called bot's lines show in its caller's console** (2026-12-03): each line of a called run, and of the runs it
  calls, reaches the console of the run that called it, its source named by the called bot first (`GoogleSignOut ·
  Emulator`); they went to the called bot's own log only, so a run of a calling bot printed nothing.
- **A `-SNAPSHOT` plugin's `@Migrate` rules are read** (2026-12-03): the migration cache keeps the plugin's sources jar
  beside its copy of the jar, where the rules are read. Before, `migration list` named none of them. Sources older
  than their jar, an earlier build's seen mid-install, wait for the next load.
- **A group of the bot's own beside a called bot's copy of the same name** (2026-12-03): `JavaParameters.add` judges
  the name and finds the group only in the bot's own folders of `params/`, so a caller adds `Google.account` to its
  own `params/bot/Google.java` while a called bot's copy has one too. It was refused, as if the copy's name were taken.

### Added

- **A call the core cannot hand its inputs is a compile error** (2026-12-03, spec
  `2026-12-03-called-bot-inputs-design.md`): before each compile `calls.CallChecks` matches every
  `Calls.call(Bots.X)` and `Calls.bot(Bots.X).with(…).run()` of the bot against what the called bot marks
  `@Param.FromCaller`, read on this PC without the network, and a call with no parameter of a marked type, several
  and no `with` naming one, or a `with` naming a method the caller lacks fails the compile at its line, told as
  `Diagnostics`. A called bot that cannot be found or read is not judged.
- **Open removes the old copies** (2026-12-03, same spec): `project.CalledCopies.clean`, an open-time step, backs up
  to `.botmaker/values-removed/called-copies-<ms>/` and deletes each called bot's copy (a `starting-params/` folder
  marked `.called-bot` and its `params/` twin) and `calls/Links.java`, saying one line per removal.
- **`calls.CallTakes`** (2026-12-03, same spec): what a called bot takes from its caller, as a client shows it — each
  marked parameter's name and type with the caller's parameters of that type, read off both bots' `starting-params/`.
- **`params add`** (2026-12-03): the MCP's `params` tool declares a bot's own parameter (its type read as
  `add_method` reads one, `SignatureNames.valueType`), through `StudioDriver.addParam`, which Studio serves.
- A plugin parameter declared `followsCaller()` that both bots bind takes the caller's value at a call.
- **A plugin's pool for a type is dealt** (2026-12-02): `PluginPool.fills(GoogleAccount.class)` fills every
  parameter of exactly that type in the bot's own groups that changes outside a run (`BoundMethods.ofType`), each a
  different element, held under `type:<class>` so no two runs or bots hold one; it deals after the pools listed
  before it, and a bot's own pool on one of those methods is refused as for a parameter pool. Its offers are listed
  when too few are free.

### Removed

- **A called bot's copy of its parameters and the links** (2026-12-03, spec `2026-12-03-called-bot-inputs-design.md`):
  `calls.ChainParams` (each compile's copy of a called bot's `params/bot/` groups into the caller's
  `params/<g>/<a>/`), `calls.ParamLinks` and `calls/Links.java`, `Request.LinkParam` and `UnlinkParam`
  (`CoreClient.linkParam`, `unlinkParam`), and the MCP's `params link` and `unlink` (`StudioDriver.linkParam`). A
  called bot takes from its caller only what it marks `@Param.FromCaller`, matched by type at each call.

### Fixed

- A called bot's parameter group marked by a plugin's annotation whose import does not cross (the SDK's `@Facts`) is
  not copied into its caller, each of its parameters noted *callers cannot set it* (2026-12-02): the copy did not
  compile, and each compile reset it.

### Changed

- A slot of a type no plugin declares takes one of the bot's own static constants of it (2026-12-02), so *Call a Bot*'s
  slot is set to `Bots.GOOGLE_SIGN_OUT` by `edit_code` and shows as writable in `read_tree`; any other text is refused
  with the constants it could be.
- In dev mode a bot's `botmaker-bot-api` pin moves to the host's own `-SNAPSHOT` on open (2026-12-02), as its plugins
  do, so it compiles against what the editor offers (*Call a Bot*); out of dev mode a `-SNAPSHOT` pin goes back to the
  release. A released pin outside dev mode stays the author's.
- Linking, unlinking or updating a bot this one calls writes `calls/Bots.java` and the called bots' parameter copies
  at once (2026-12-02), not at the next run's compile: a block can name a bot as soon as *Bots it calls* lists it.
- A bind writes a method value its holder lacks (2026-12-01, the user's call), as it already did a parameter: with its
  first value, never over one the bot has. A value a newer plugin declares (the SDK's `density()`) reaches a bot made
  before it on the next open or reload; one the author deleted comes back.

### Added

- A plugin's during-a-run parameter may hold rows (2026-12-01): `ParameterWrite.rows` writes
  `List<Holder.Record>` of the bot's nested record, starting `List.of()`, in `params/` and `starting-params/`, refused
  when the bot has no such record. `PluginWrite.AddRunParameter` carries it as `RowsOf(id, record)`.
- `project.SourceWriter` (2026-12-01, plan `2026-12-01-source-writer.md` phase 2): a batch of a bot's source files
  parsed in memory, optionally compiled, snapshotted once, journaled, written atomically and put back whole when one
  write fails. `ProjectWrites` (a Java file that does not parse is refused) and `ProjectState.Snapshot.writeSources`
  (one journaled, atomic batch, `Check.NONE`: the editor's text is the user's own) use it since phase 3; the other
  writers move onto it in phases 4 to 6.

### Fixed

- **A plugin's tool acts on the bot it was called on** (2026-12-02). With two bots open on one plugin (GoogleSignIn and
  GoogleSignOut on the SDK), the core looked each served tool up in the shown bot's plugins and ran it there, so
  `which_screen` on one bot read the other's map. Each project's tools are now looked up and called within its own
  plugins.
- **An upgrade breaks only what the new jars lack** (2026-12-02, the user's report): a chain whose last call now
  answers another type (`Button…typesSecret(…)`, now a `TextField`) flagged its type and every member of it as gone,
  and finishing the upgrade seeded rules for each and set every `Button` field of GoogleSignIn to `null`. An error whose
  spot still binds to the same element in the new jars no longer counts that element as broken.
- A value written into a set of classes names a class the holder hides in full (2026-12-01): `Account::login` written
  into `Screens`, which has an `Account` screen, imported the SDK's `Account` and named the screen, so the bot no
  longer compiled. `NestedClasses` writes it `com.botmaker.sdk.api.signin.Account::login` (`ShortNames.fittedTo`).
- `ChainParams` (2026-12-01, plan `2026-12-01-source-writer.md` phase 6): a called bot's group copy drops a member whose
  body or initializer still names an import the copy removed (it kept the method and lost the import, so the caller
  stopped compiling), and each copy is written through `SourceWriter` (atomic, parsed, journaled) and each removal
  tells the `FileJournal`. Not done, a decision: no whole-bot `COMPILE` check here; the fit has no compiler, and the
  pre-compile fit is followed by the compile itself.
- `BotApiMigration` (2026-12-01, plan `2026-12-01-source-writer.md` phase 5) moves a bot's imports to botmaker-bot-api as
  one `SourceWriter` batch: journaled, with a snapshot before it, every file or none, and a file that does not parse
  already is left as it is instead of rewritten.
- A refactor or signature change that rewrites other files (`MemberEdits`, 2026-12-01, plan `2026-12-01-source-writer.md`
  phase 4) writes them as one atomic, journaled `SourceWriter` batch before the open file publishes, and puts them back
  if the publish refuses; a file that fails to write no longer leaves the others half-changed.
- `ProjectManager.deleteProject` and `restoreProject` refuse a name that is not one folder directly under the archive
  (2026-12-01, plan `2026-12-01-source-writer.md` phase 1): `../Live` no longer reaches a live project.
- A bot without bot-api keeps its run log (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 6): the run's agent
  serves claims and calls only when the bot's classpath has bot-api's `Claims.Service` and `Calls.Service`; it no
  longer fails to start the log with `this run keeps no log`.
- A core on jars rebuilt since it started is replaced (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 4):
  `/core/info` ends a core nothing uses (no window, no run, no held bot) once a jar changed over 5 s ago, and answers
  `ending`, so the client that asked starts a fresh one on the new jars. One in use stays, and `open_project` says
  which jars were rebuilt. A released Studio's start never replaces the saved `core-command.json` of a checkout whose
  folders and `-SNAPSHOT` jars still exist.
- The core runs from a private copy of its class folders and `-SNAPSHOT` jars, and opens a project's dev-build
  plugins from one too (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 3): a `mvn install` under it no
  longer fails it with `NoClassDefFoundError`, and `core_status` still names what was rebuilt.
- A bot the MCP opened stays open when Studio, having opened it too, leaves it: only `close_project` or the core's end
  closes it. Studio then shows it no more (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 2).
- A run kept past its client goes on when a later client opens the bot and leaves it. The keep ends with that run.
- A client opening a bot the core kept open with no client on it gets the libraries of the `pom.xml` now on disk: a
  changed one is resolved again, so Studio reloading such a bot after a pull or a version restore binds the new plugins.

### Changed

- **An assistant session keeps its own bot** (2026-11-30, plan `2026-11-30-core-coexistence.md` phase 1): after
  `open_project`, a call naming no project means that bot, whatever Studio opens or shows. A session that opened none
  follows Studio.
- **A client's tool never replaces the core's.** `open_project`, the run tools and `reload_plugins` are the core's
  with Studio attached too. Studio's `open_project` is now `show_project`, which shows a bot in its window and makes
  the session follow it. Studio still holds the core's file, plugin and run tools on its bot while it asks its user
  a question or moves plugins.
- Studio's screen tools and a plugin's screen tools are refused to a session working on a bot Studio does not show.
  On Studio's bot, a plugin tool that needs the screen runs in Studio.
- The refusal of a newer core that is still in use names assistant sessions and `botmaker core quit --force`.
- `close_project`, `quit_core`, `/core/quit` and a restart refuse while another assistant session works on a bot they
  would close; `force` goes on anyway.

## [0.4.0] — 2026-11-30

### Added

- **`CoreClient.startRuns(bot, ask)`** (2026-11-30, plan `2026-11-29-run-page-and-open-bots.md` phase 5): a client
  starts runs of any bot, open or not, by `Request.StartRuns`, and gets the `RunsStarted` back as `runSeveral` does;
  Home's run page uses it.

- **A client links, unlinks and updates a called bot** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 10):
  `Request.LinkBot`, `UnlinkBot` and `ApplyUpdate` (`CoreClient.linkBot`, `unlinkBot`, `applyUpdate`) write the pom
  through `CallLinks` or `ChainUpdate` on the project's thread and reload its libraries; a bot crosses as
  `groupId:artifactId`, and `ApplyUpdate` plans again before it applies. `ChainUpdate.Choice` crosses as JSON
  (`choice`: `becomes` or `drop`). `LiveRunsView.Live` carries the run's `parent`, so a client nests a called bot's run
  under its caller.

- **Updating a called bot** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 9, spec §5.6):
  `calls.ChainUpdate.plan` lists what moving a link to another version does to the caller's copy of its parameters
  (`Added`; `Carried` by the called bot's own `@Migrate` rule, which the copy now keeps; `Gone` with its candidates),
  and `apply` moves the pin and keeps each answer in the copy's `.called-bot`: *becomes* writes the caller's rename
  rule, which wins over the bot's, *drop* lets it go with its value, and left unanswered the method stays while the
  caller's code names it (a method reference or a call on its class), noted *no longer used by <bot> <version>*. Each
  pre-compile fit applies them again. No cli command yet: the cli cannot reach the core.
- **A plugin calls a bot** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 8): `calls.HostCalls` serves the
  contract's `StudioServices.calls()` (installed by `CoreMain` and Studio, `HostServices.serveCalls`). Only a bot the
  calling plugin's jar pom links (`CalledBots.pluginLinks`); a `-SNAPSHOT` link runs its folder. The values are checked
  against the called bot's compiled `params/bot/` groups (by name and type), the named claims are claimed for the call
  before its start, and the call runs as a bot's does (`CallRunner.started`), with no caller: `start` answers once it
  started.
- **A bot calls another at run time** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 7): bot-api's
  `Calls.bot(...).run()` in a run the core started goes to the core as a `call` ask (`run.agent.run.RunCalls`,
  `CallAsk`), and `calls.CallRunner` runs the linked bot as its own process: compiled for calls into
  `target/botmaker-calls/<hash>/` (`SideRunner.buildForCall`, one compile per folder at a time, its `params/` and
  `target/classes` untouched), on the caller's values read off its `params/` by the grammar plus what its run set,
  typed (a `Secret` by name). The call is live under its caller (`RunRegistry.LiveRun.parent`), lent what its callers
  claim or hold, stopped when the caller's process ends, and shown on the caller's card as `waiting on <bot>`. Its end
  is the call's: done, `Ending.fail`'s words or an exception's (`run.agent.RunEnd`), stopped, or a compile's first
  error.

- **A caller keeps the parameters of the bots it calls** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 6):
  before each compile `calls.ChainParams` copies each chain bot's `starting-params/bot/` `@Param` groups, from its
  folder in dev mode or its `.bmk`, into the caller's `starting-params/<group>/<artifact>/` under the caller's
  package, and `params/` is fitted from it, so the caller's own values stay. A parameter of a type outside the JDK and
  `com.botmaker.bot` is left out, its note kept in the folder's `.called-bot` (`ChainParams.notes`); a bot that leaves
  the chain loses both copies, `params/`'s backed up in `.botmaker/values-removed`. The compile's resolve never asks
  the network (`CalledBots.Places.ofThisPcOffline`).

- **A bot links the bots it calls** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 5): `calls.CallLinks`
  writes a `<type>bmk</type>` dependency excluding `*:*` (`MavenService.linkBot`, `unlinkBot`, `readBotLinks`), and
  refuses, in words, a bot calling itself, a cycle, a called bot of the caller's base package, and a bot nobody serves
  at that version. `calls.CalledBots` resolves the chain, nearest link winning: dev mode's `-SNAPSHOT` is the bot
  list's project of that coordinate, else the run copy's `calls/<g>/<a>-<v>.bmk`, `~/.m2`, then JitPack. Before each
  compile the core writes `<base>.calls.Bots` from the pom's links when it differs. A `bmk` dependency is never put
  on the classpath nor listed as a user library.

- **A bot opened takes the bot contract** (2026-11-29, plan `2026-11-29-bot-calls-local.md` phase 4): the open-time
  pass `project.BotApiMigration` declares `botmaker-bot-api` in the pom (dev mode's `-SNAPSHOT`, else
  `MavenService.BOT_API_FALLBACK_VERSION`, pinned ahead to 0.1.0 and moved by sluice's text pin), sets the pom's
  coordinate to `com.github.<owner>:<repo>` for a bot whose `origin` is on GitHub (`project.BotIdentity`;
  `upstream` decides nothing), and renames each import of `Param`, `Pools`, `Pool`, `Claims`, `Params` and `Secret`
  to its `com.botmaker.bot.*` package in `src/` and `starting-params/`, through JDT, nothing else of the file
  changed. A second open changes nothing. A new project's pom names bot-api and the coordinate
  (`com.github.<login>:<folder>`, else `local.<folder>:<folder>`); bot-api never reads as a user library.

- **The Remote Pilot's phone sees each run's cards and answers its ask** (2026-11-29): `PilotServer` sends a
  `status` message per run when it changes (cards from the run registry, the first picture inline up to 512 KiB, the
  open ask), an ended run's once empty, and every held one on connect; the phone's `answer` command goes through
  `Request.Answer`. An ask is answered once across clients: the core tells `CoreEvent.InputAnswered(id)` to all,
  and refuses a second answer with *Answered elsewhere already.*

- **Each plugin's status of each run, kept and told** (2026-11-29, spec `2026-11-29-run-waits-on-you-design.md`,
  replacing the unreleased `RunWaiting` of 2026-11-28): a run's `Status` frame is told as
  `CoreEvent.RunStatus(runId, plugin, status)`, never relayed as bytes, and kept in the run's registry entry
  (`LiveRun.statuses`, `LiveRunsView.Live.statuses`; pictures as `<run id>~<random>.png` files beside it, deleted when
  replaced, cleared, released or no live run names them; an older entry reads with none). A run of several or a side
  run, which has no telemetry, writes its own entry from its agent. An ask carries its plugin's last status as its card
  (`InputAsked.plugin`, `card`) and the run's id; the agent's `ask(card, …)` shows the card, then puts the plugin's
  status back. At a run's end every status it told is told none. The core shows one desktop notification per live run
  of this PC that waits (`server.WaitNotices`, the registry read every 2 s), its first picture the icon, closed when it
  waits no more or ends.

- **A holder written by hand is marked, not refused** (2026-11-28): a plugin's `create` of a holder whose class is
  there without its mark (`Goals` written before the SDK knew it) adds the mark and its import and keeps the class's
  constants (`ManagedHolders.marked`), so the plugin's tools can edit it.

- **A plugin's set of records** (2026-11-27): the core lists and declares the records of a set a plugin declares
  `ofRecords()` (`PluginValues.records`, `addRecord`), a JDK class or another record of the set per component, alone
  or as a `List`, the whole bot compiled before it lands (`project.managed.NestedRecords`, the write
  `PluginWrite.AddRecord`).

- **Remote Pilot is the core's** (2026-11-27, pilot in core): the server, tunnels, token and phone page moved here
  from the SDK plugin. It is started from Studio's 🎮 Pilot window or `botmaker core pilot`, works on any project
  whose plugins name what a run shows (`views(…)`), shows every live run of this PC, and each phone picks its own. A
  phone paired with the SDK's pilot must scan the new code. The entries below are its steps.
- **The pilot's overview wire** (2026-11-27, pilot in core phase 6a): a `runs` entry names its `instance` (the first
  short element the run holds, else `""`); a phone's command `overview {on}` makes the core send, on a thread of its own
  and at most once a second per run, a `thumb {runId, jpeg}` (base64, about 160 px wide) of every listed run that has a
  picture. The frame loop never grabs for it, and a phone that never sends `overview` is sent none. The golden wire
  file gained `thumb` and the `instance` key.
- **A switched phone gets nothing of the run it left** (2026-11-27, pilot in core phase 6b): a picture or video
  packet grabbed before the switch is not queued after it, the new run's first picture is sent even when it looks like
  the last one, and disarming Interact is never refused.
- **`PilotQr.rows` is public** (2026-11-27, pilot in core phase 5b): Studio's pilot window draws the phone app's
  download QR from it, as it draws the pairing one from `PilotState.qr`.
- **Background mode in the pilot's protocol** (2026-11-27, pilot in core phase 5a): `PilotState.background` says
  whether the open bot offers a private display (`offered`), whether one is up (`running`, `display`, `game`, `size`)
  and the outcome of the last start or stop; `Request.PilotBackgroundStart`/`PilotBackgroundStop` (and
  `CoreClient.startBackground`/`stopBackground`) bring it up in the project's `BackgroundLauncher`, which the pilot's
  routes already read, and take it down with the project.
- A dealt row carries what a plugin's pool notes about it (`PluginPool.noting`, 2026-11-27): `Dealer.Row.notes`, each
  pool asked with the picks before it, carried by `CoreEvent.RunsStarted.Started.notes` and shown by `run_bot {runs}`
  after the row's picks with ⚠. A noting that throws fails the dealing with the plugin named.

- A phone sees and drives the runs this core starts beside the open bot (2026-11-27, pilot in core phase 4b-2): each
  such run (the Google sign-in per emulator) gets its own views, told the run's properties (`ViewedRun.properties`),
  and the pilot serves it from a stage of its own (picture, H.264, input), so two phones on two runs share no
  picture, encoder or held button. A side run has no overlay, trace, telemetry or background session, and its views
  exist only while a project is open to lend services.
- A phone can stop, pause and resume a run the open project does not hold (2026-11-27, pilot in core phase 4b): a
  signal to the pid the run registry gives for its id (Unix; the id must be listed, the open project's run and the
  core itself are refused), and the list says which runs the pilot paused. A run's views are told which run they are
  for (`RunView.start(services, ViewedRun, changed)`). Still no picture or input for a run of another process.
- The pilot lists the PC's live runs (2026-11-27, pilot in core phase 4a): a `runs` message from the run registry
  (each run by the core's run id, live runs only) and a `select` command, kept per socket; a `runId` on `state`,
  `video`, `trace` and `notice`; a command's `run` must name the run its phone is shown. The open project's run has
  the view; any other is "running" with the reason "no view of this run yet", and gets no picture, overlay or control.
  The released app, which sends and reads none of it, is shown the open project as before. Per-run views and control
  are phase 4b.

- The phone page (2026-11-27, pilot in core phase 2c): a committed build of BotPilot's web client under
  `com/botmaker/core/pilot/web`, moved from the SDK, so a browser opening the pairing link gets the page. Its pin to a
  pilot release's `web.zip` is owed: the core has no pinned-asset step yet.
- `pilot.Pilot` and `pilot.transport` (2026-11-27): the Remote Pilot's tunnels, token and preferences in the core.
  `Pilot` brings up the way the user picked (Tailscale, Tailscale Funnel, a Cloudflare quick tunnel, the local
  network); a public way is only ever the user's explicit pick, never a fallback. The Funnel shutdown hook and its
  marker are kept, and `PilotPreferences` keeps the token, the way and the Funnel owner in `pilot.properties` of
  `UserDirs.config()` (owner-only). The core serves it over `Request.PilotWatch/Start/Stop/Reset/Disconnect`, answered
  by `Reply.Pilot(PilotState)` to a watching channel, and `POST /pilot` (bearer only, never a dashboard cookie) with
  `{"act": status|start|stop|reset, "transport": id}`. The pairing link and its QR (ZXing `core` 3.5.3, so no client
  needs a QR library) are in `PilotState` but never in its `toString`; the pilot is not an MCP tool, so no assistant
  reads the link. A running pilot keeps the core from quitting.

- `pilot.RunViews` (2026-11-27): the core builds each plugin's `views(...)` view when a run starts, and one while no
  run goes, starts it with the project's services and drops it when the run starts or ends, so the Remote Pilot
  can ask what the project shows and draw each telemetry frame. What a view shows is asked on
  the project's thread, since a view reads the project's values; the pilot gets the last answer without waiting.
- `pilot.PilotServer` (2026-11-27): the Remote Pilot's server in the core, on Jetty's websocket, with its routes,
  capture, input, video and send queues. It shows what a view names, and a window or emulator that is missing as a
  reason, never the desktop.
- A plugin's pool deals a candidate to as many live runs as its `PluginPool.sharing` allows (2026-11-27), each
  held at that share in the registry; the plugin's order is kept, so a candidate with no limit (a desktop) takes the
  rows the ones listed before it leave, and a plugin lists it last. The dealer counts such a share as a long, so no limit never overflows.
- Every run is live in this PC's registry (`run.claims.HeldRun`): ▶ Run, `run_bot`, a plugin's own run and each side
  run, not only several runs at once. Each holds nothing, so its start is never refused, and its claims are served
  and checked against every other run's. Each held run reads a plan file of its own (`botmaker-run-<runId>.properties`,
  deleted at its end), and the plan says whether the run is one of several (`RunPlan.several`), so a dealt run whose
  claims cannot be checked stops even when it rewrites no method. A debug session and ▶ Try are not held.
- A run-time claim is checked against the other runs' pooled holds, and a hold against their claims:
  `RunRegistry.Hold.key()` (`owner/parameter/element`) is the claim that names a pooled element. A lone run on an
  instance a pooled run plays is refused, and the deal skips an instance a lone run claimed.

- A plugin's window starts its declared run with arguments (`Runs.start(entry, arguments)`): `HostRuns` checks them
  against the entry's parameters, says on the status line what does not fit, and hands their text to the run as
  the assistant's `run_bot` with `args` does (`HostRuns.Requests.startEntry` takes the arguments).

### Fixed

- **A field of a nested class names its own class's fields bare** (2026-11-29): `Screens.HOME.ore` written into
  `Home`'s own field read `HOME` while it was still being built, null, and the bot failed its class's init; it is
  written `ore` now (`NestedClasses.ownFieldsBare`).
- **What is written bare is read back** (2026-11-30): a plugin read `Do.press(ore)` as nothing, so a screen's action
  was no action of the map and served no goal. A field's value is read with each such name qualified.
- **A new field of a set of classes keeps its value's class** (2026-11-29): since the fix below, a button added to a
  screen was declared as the set's field type (`ScreenPart`), which `Do.press` does not take; only a set of constants
  declares a new one as its type now.
- **A new constant of an open set is declared as the set's type** (2026-11-29): `PluginValues.add` declared it as its
  value's class, so the SDK's `edit_goals` wrote `public static final Goal.Of SIGNED_IN = Goal.of(…)`. That did not
  compile, because `Goal.of` returns a `Goal`. Now the field takes the set's own type (`DeclaredValues.fieldType`).
- **A plugin's value written with a moved type replaces the old import** (2026-11-29): `JavaManagedEdits` and
  `NestedClasses` (a set's classes and their setups, through `ImportManager.addImportReplacing`) drop a single import of another type by the same simple name before it adds the value's, so a type a plugin moved to another
  package (the SDK's `NeedsYou`, `api.signin` to `api.screens`) no longer leaves two colliding imports.
- A plugin's window no longer fails after a rebind (2026-11-28, `PluginHost.swap`, `PluginWindows`): the outgoing
  loader closed under the plugin's open windows, whose next class load threw `NoClassDefFoundError` (2026-11-24:
  `GoalsView` in the Screens window after a dev Reload). Before the loader closes, every window a plugin kept
  (`Dialogs.keep`) is asked its key and closed; once the same project is bound again, each key goes to the new
  copy's `StudioPlugin.reopen`. After a project switch or a close they stay closed. Test: `RebindWindowsTest`.
- MCP sessions no client uses are closed (2026-11-28, `CoreServer`): one with no stream open and no request for ten
  minutes, a client gone without its `DELETE`, so a change of the tools is no longer pushed to dozens of dead sessions.
- An ask during a restart waits for the new core (2026-11-28, `CoreLink.current`): a client's ask that comes while a
  stopped core is replaced goes to the new one, instead of failing with "The core stopped." on the old.
- One core at a time (2026-11-28, `CoreLauncher`, `CoreMain`): a client that found the core ending started another at
  once, which found the MCP's port still held and served on a random one no MCP client looks at (five times in a
  week's log); the ending core is now waited out first. A core that still finds the port held by a live core its
  `core.json` names says so and ends rather than serve beside it; any other holder keeps the free-port fallback. A
  released client finding a checkout's core (`-SNAPSHOT`) uses it instead of quitting it: on a PC with a checkout the
  developer's core wins (the user's call).
- A Studio gone without a word stops counting (2026-11-28, `Channel`, `CoreServer`): a channel's close ran its handlers
  in a row, so one that threw stopped the rest and reached the heartbeat that closed it, whose schedule then never ran
  again; every client gone after that stayed attached, `quit_core` refused for "Studio is attached (3 windows)" with
  no Studio running, and the core never ended idle. Each handler runs on its own now, a failure is a warning, and the
  heartbeat never throws.
- A plugin's values of this PC read after a rebind (2026-11-28, `HostValues`): the copy serving them kept the grammar of
  the bind that made it, so after Reload plugins, or another bot bound with the same SDK, a value read was an object of
  the old classes and the asker's class refused it; the SDK's account book said "could not be read" and every other
  value fell back to its default. The copy now reads and writes with the grammar of the latest bind that loaded its
  build (`HostFolders.bound`), kept after the project closes or another project binds without the plugin.
- A plugin's `-SNAPSHOT` built again and reloaded serves its values of this PC (`HostFolders`): the first build bound
  kept serving until the core ended, so a value the rebuild added was never written and each run's write of it was
  refused.

### Changed

- **A plugin's pool for a type is read and deals nothing yet** (2026-11-30, spec
  `2026-11-30-linked-parameters-design.md`): follows the contract's `PluginPool.parameter()` becoming an `Optional`.

- **Each open project binds its own plugins** (2026-11-29, plan `2026-11-29-run-page-and-open-bots.md` phase 0a):
  `PluginHost`'s state is a `PluginSet` per bound project, so one process can keep several bots' plugins apart. Its
  statics answer for `PluginHost.current()`: the set `PluginHost.in` bound for the work in hand, else the one shown
  (`PluginHost.show`), the process's own until a host shows another. `OpenProject` holds its set, binds it, and runs
  its project and control threads inside it; `Projects` shows the open project's set and the process's own again on
  close, where the home plugins bind. One project behaves as before. Since phase 0b the project's values, run
  channel, history, dev reloads and plugin logs (`HostPluginValues`, `HostRuns`, `HostHistory`, `DevReloads`,
  `PluginLogs`) live in its set too, installed and cleared inside it, so closing one bot clears only its own; a
  project's `HostServices` answers for the set it was made in, on whichever thread a plugin asks, its calls of
  bots and its log too; the runs, values, history and calls it hands out make each later call inside that set too
  (a proxy), and a dev reload's restart thread runs in it. Since phase 0c `PluginWindows.closeAll` takes the set
  rebinding, so a client closes only that set's windows.
- **Which open bot Studio shows** (2026-11-29, plan `2026-11-29-run-page-and-open-bots.md` phase 4):
  `Request.Shown` (`shown`, `CoreClient.shown`) says a channel's bot is the one Studio shows, or that Studio left it
  for another bot or Home; a bot left stays open, and a tool call naming no project goes to the one shown.
- **Runs of a bot that is not open** (2026-11-29, plan `2026-11-29-run-page-and-open-bots.md` phase 3):
  `Request.StartRuns` (`startRuns`, on a channel with or without a project) and `run_bot {project}` naming a bot
  that is not open (its folder, or its name under the projects folder) start its runs without opening it.
  `calls.HomeRuns` builds it as a called bot is (`target/botmaker-calls/`, so `target/classes` and `params/` stay as
  they are), runs each on the runner's own `params/` values (the agent rewrites them; never opened: its starting
  values), deals the bot's own pools (not its plugins': they are not loaded), and holds each in the run registry, its
  output in `target/botmaker-several/<run id>.log`. An open bot's start goes through its project as its several runs.
  `run_state`, `stop` and `read_trace {run_id}` name such a bot too; it is not waited for, and `read_trace` reads it by
  `run_id` only.
- **MCP tools name their project** (2026-11-29, plan `2026-11-29-run-page-and-open-bots.md` phase 2): the core's
  file tools, its headless plugin tools, and `run_bot`, `stop`, `run_state`, `read_trace`, `reports`, `close_project`
  `reload_plugins` and `operations` take an optional `project`, an open bot's folder name (or its folder). A call naming none goes
  to the bot Studio shows, else the only one open; else it is refused with `Several bots are open (a, b): say which by
  project.` `ServedTools` serves one tool of each name and runs the named project's own (`ServedTools.Which`,
  `Projects.resolve`). Studio's own tools still act on the bot it shows (phase 4 routes them).
- **The core holds several projects at once** (2026-11-29, plan `2026-11-29-run-page-and-open-bots.md` phase 1):
  `Projects` keeps every open project by its folder. A client opening a bot no longer refuses or closes another: the
  one it was on stays open while another client, the MCP (`open_project`) or a kept run holds it, and each takes its
  own `.botmaker/core.lock`. The core's own tools act on the project opened last (or opened again), until phase 2 has
  them name theirs; `close_project` closes that one, and `Projects.closeProject(dir, keepRun)` any. `core_status` says
  `Open: a, b.` and `Studio shows: a.` with several; the dashboard's `Inside` gains `openProjects` and describes the
  project the tools act on, its plugins read in its own set. The Remote Pilot follows one project and stops with it.
  A plugin's `liveRuns()` and `sideRuns()` act in its project's set on any thread, `SideViews` keeps each project's
  lending apart, and a dev reload under way refuses a second only for its own project.
- **A parameter the bot writes during a run is set outside a run too** (2026-11-28, the user's call): the Parameters
  window and the `params` tool set its value like any other's, and the run starts from it; it was read-only, so a
  row a map way picks (`way_pick`) could not be chosen before a run. A plugin reads a string parameter
  (`PluginValues.runParameters`) as its text, not its quoted Java, so a way that picks a row by it finds the row.
- **A plugin's value of a set is set without the bot's whole index** (2026-11-28): `PluginWrite.SetMember` finds its
  member by a syntax-only parse of the one file carrying the set (`ManagedSets.memberBySyntax`), and the index only
  for a set no bound plugin declares. The index, rebuilt after every write, was about 350 ms of a 400 ms map edit
  on a 15-file bot (JFR on the core, 2026-11-27).

- The dealer holds what a plugin's pool claims beside a candidate (`PluginPool.claiming`, 2026-11-27): a row whose
  pick names a key another live run holds or claimed, or a row of the same dealing took, is not complete, and the
  reason names the key and who holds it (`pointer:this-pc/desktop is held by a run of Firestone`). The run holds the
  keys from its start (`LiveRun.claims`), so its own `Claims.claim` of one is granted and another run's is refused.
- Built against botmaker-sdk 1.13.0 (was 1.12.2).
- Built against botmaker-shared 0.12.0 (was 0.10.1).
- Built against botmaker-session 0.10.0 (was 0.9.1).
- Built against botmaker-studio-api 0.22.0 (was 0.20.0).
- Built against botmaker-plugin-host 0.15.0 (was 0.14.2).
- Built against botmaker-cli 0.15.0 (was 0.14.3).
- Built against botmaker-java 0.5.0 (was 0.4.2).
- Built against botmaker-bot-api 0.1.0.

## [0.3.3] — 2026-11-24

### Changed

- Built against botmaker-sdk 1.12.2 (was 1.12.1).
- Built against botmaker-studio-api 0.20.0 (was 0.19.1).
- Built against botmaker-plugin-host 0.14.2 (was 0.14.1).
- Built against botmaker-cli 0.14.3 (was 0.14.2).
- Built against botmaker-java 0.4.2 (was 0.4.1).

## [0.3.2] — 2026-11-24

### Removed

- A parameter's visibility, which the contract no longer has: `ParameterRow.visibility`, `isPublic` and `Visibility`.
  An upgrade and *Migrate first* take `visibility = …` off a bot's `@Param` and `@Param.Shown`, after reading which
  fields it named public: those become parameters, every other field a constant of its author, as before.

### Changed

- *Migrate first* also moves a bot's public `@Param` fields to `params/`, since which ones are public is not written
  after the move.
- Nothing the user sees: `CodeEditor` is split by kind of edit (`EditGate`, `MemberEdits`, `ExpressionEdits`,
  `CallEdits`, `SlotEdits`, `StatementEdits`, `SwitchEdits`, package-private) and keeps its public methods.
- Nothing the user sees: `ProjectVcs` is split by what git is asked (`GitFolder`, `GitVersions`, `GitMerges`,
  `GitBranches`, `GitRemotes`, `GitTransfer`, `GitTags`) and `MavenService` by what is done to a pom (`PomModel`,
  `PomDefaults`, `PomEdits`, `PluginShadows`, `MavenResolver`), all package-private; both keep their public methods.
- Nothing the user sees: `PluginHost` is split by what the bound plugins are asked (`PluginCalls`, `PluginDeclarations`,
  `PluginComposition`, `PluginSlots`, `PluginBars`, `PluginParts`, `PluginAssistant`, `PluginPalette`, `PluginClasses`)
  and `HostPluginValues` by what is written (`WritePerformer`, `HolderWrites`, `SetWrites`, `MethodWrites`, `BotWrites`,
  `DeclaredValues`), all package-private; both keep their public methods.
- Built against botmaker-cli 0.14.2 (was 0.14.1).

### Fixed

- The refusal journal names the edit that wrote broken code when it was an insert. It said `insert`, the helper every
  insert goes through.
- `edit_code` inserts a palette call into a `case`'s body: it wrote the call above the case label, which was refused as
  "Index -1 out of bounds". A call now lands where every other block does.

## [0.3.1] — 2026-11-22

### Added

- The core dashboard (2026-11-21): a read-only page at `/dashboard` with eight cards (the core, clients, projects,
  runs, companions, MCP, plugins, the JVM) and a live feed of what the core tells, filtered by kind and run
  (`dashboard`). It streams from `/dashboard/events` (SSE: `inside`, `seen`, `ended`). A tab gets in by a one-time key,
  traded for a cookie scoped to `/dashboard`; `core_status` prints the link. An open tab does not keep the core up.
- `close_project {keep_run}` and `reload_plugins` MCP tools (2026-11-21), for `botmaker core close` and `reload`; the
  MCP's bearer reads `/dashboard/events` too.

- Security advisories (catalog trust, phase 5): a plugin release or a run copy a catalog advisory names is refused
  until the user says *Run anyway* for that release alone, kept in `advisory-overrides.json` of the config folder;
  the check reads the last verified catalog, so it holds offline. Pickers leave affected releases out, each pulled
  with the advisory as its reason (`Advisories`, `CatalogIndex.advisories`). A release several advisories name is
  asked about each, worst first (phase 6's review): a *Run anyway* lets one through, not all, and a severity this
  build does not know ranks below `low` (`Advisories.WORST_LAST`).
- The catalog is signed (catalog trust, phase 4): `CatalogClient` reads `catalog.signed.json` and uses only a catalog
  whose Ed25519 signature `CatalogSignature` verifies against `catalog-keys.txt`. It keeps only a verified catalog on
  disk, as the signed file. A catalog that fails is treated like no answer: the kept one serves, `Reply.trust()`
  `UNVERIFIED`. A verified catalog built before the kept one never replaces it. The unsigned `catalog.json` kept before
  is deleted. `Reply` holds `Trust` (`VERIFIED`, `CACHED`, `UNVERIFIED`) in place of `fresh`, which stays as a method.
- A plugin's together (`History.together`, 2026-11-21): `HostPluginValues.queued` queues every write a plugin asks on
  the thread instead of making it, and `performAll` makes the queue as one step, or none of it. At the first refused
  write, `project.FileJournal` puts back every file the together touched (open buffer and disk), deletes a class it
  created, and the step records only what stayed, inside a held batch too. A client sends the whole queue as one
  `Request.Together` (`CoreClient.together`); `OpenProject` redraws the open file once at its end. `NestedClasses.namedIn`
  parses an unchanged holder once across a run of reads.

- A catalog row is found by a slug its repository had before a rename or a transfer (catalog trust, phase 3):
  `GalleryEntry` and `PluginRegistry.Plugin` carry `formerly` and `answersTo`, `CatalogIndex.botAt`,
  `GitHubGallery.find`, `PluginRegistry.entryFor` (by the old coordinate), a run copy's `CatalogCopies.copyOf` and
  `BmkOpen` (a `.bmk` naming the old slug) match by it; a row listed at the slug wins over another's former one.
  Plugins & Libraries offers no version for a project on the old coordinate.
- A yanked release (catalog trust, phase 2) is offered by no picker. A row's `tag` and `version` are its newest
  release not yanked, and are blank when every release was pulled. The row is still listed. `approvedTags()` skips
  yanked releases, and the home plugins never bind one. `GalleryEntry` and `PluginRegistry.Plugin` gain
  `yanked(tag)` and `pulledLine(installed)`, which give "v3 was pulled: <reason>. Newest: v2". `GalleryEntry` also
  gains `allPulled()`. Nothing is refused: when every release of a side-run bot was pulled, the copy kept before
  still serves.
- New methods read catalog schema 6: `GalleryEntry.downloads()`, `updatedAt()`, `runsHere(Os)`, `systemsLine()`
  and `factsLine(Instant)`, plus `PluginRegistry.Plugin.updatedAt()` and `CatalogIndex.updatedAgo`. A cached
  schema-5 catalog still reads; it has no counts or times, and every system is allowed.
- `PublishRequest.platforms` carries the systems the Publish sheet ticked. `StudioPublishHost.commitFiles` saves
  the pom as a *Published* version before the tag.

### Changed

- A batch of setup writes on one set of classes finds the set's holder once. The first write finds it the old way,
  which parses the whole bot with bindings. Each later write checks on that one file that the class is still there and
  still marked, then writes. The old lookup was two thirds of each write in the Screens map's ⋯ ▸ *Tidy* (63 writes).
  A write that creates a class forgets what was found. `NestedClasses.setupSetIn` is the one-file write.
- Reading a class's setup (`PluginValues.open` on a set of classes) checks first the one file its holder was last found
  in (`NestedClasses.namedIn`), and asks the whole bot only when the holder is no longer there, marked or a set. Each
  write changes the bot, so every read between a run of writes built the whole-bot index again.
- A value is matched against the bot's constants by the last lookup while the constants are equal and the grammar the
  same. A lookup spells each constant once, and a new one for each write spelled every constant again. With both
  changes, *Tidy* of 63 cards went from 10.4 s to 5.8 s.
- Built against botmaker-sdk 1.12.1 (was 1.12.0).
- Built against botmaker-shared 0.10.1 (was 0.10.0).
- Built against botmaker-session 0.9.1 (was 0.9.0).
- Built against botmaker-studio-api 0.19.1 (was 0.19.0).
- Built against botmaker-plugin-host 0.14.1 (was 0.14.0).
- Built against botmaker-cli 0.14.1 (was 0.14.0).
- Built against botmaker-java 0.4.1 (was 0.4.0).

## [0.3.0] — 2026-11-21

### Fixed

- A plugin's values of this PC with no class yet upgrade quietly: the check that they still compile no longer hands
  javac an empty list, which it refused with "no source files", warning that they did not compile.
- A bot that names no plugin keeps its run log and its wire to Studio again. Since run claims (2026-11-15) the run's
  inner half (`AgentRun`) failed to link without the contract on the bot's classpath, and every such run printed
  `this run keeps no log: java.lang.NoClassDefFoundError: …Claims$Service`. The call that serves claims now sits in
  `RunClaims`, which loads only for one of several runs.
- A plugin's dev reload (`StudioServices.devReload`) asked from a client's copy of the plugin, as the SDK's
  `explore reload_sdk` is while Studio is attached, is no longer refused as *not here*: the client forwards it
  (`DevReloads.installForwarding`, `Request.DevReload`) and the core's own copy reloads, with the same checks.
- A method value of a generic type is written with its arguments (`ManagedMethod.form()`): `List<Launcher>
  launchTargets()`, not a raw `List`, which the value grammar cannot read, so the Game window left it "written by
  hand" and a website could not be made the launch target. Bind repairs a raw one it finds, the bot's other code
  left as it was, in every bot created since 2026-11-04.

### Added

- The core starts a plugin's run companions (`RunEntries.Companions`): when a run of a declared `RunEntry` starts,
  each companion that serves it starts once, however many clients are attached, and stops when the run ends or the
  project closes. A bot's own run, a try or a debug run starts none.
- `StudioServices.devReload`, served for the open project in dev mode (`plugin.DevReloads`): a plugin restarts its
  own run on its rebuilt jar. Its jar is loaded first on a loader of its own, over only what the last bind admitted
  (`PluginHost.admitted()`), so no plugin the gate refused is constructed; a jar that does not construct, or no
  longer declares the run, is refused with the loader's words and nothing is stopped. Then the run is stopped (30 s
  at most), the plugins are bound again as *Reload plugins* binds them, and the run is started with no arguments.
- `operations`, served with or without Studio: every bound plugin's assistant tools (with the MCP name each is
  called by) and declared runs, each with its parameters' JSON schema, as one JSON answer, with the open project's
  folder. `botmaker tool` reads it, so its keys are read by the cli (`assist.Operations`).
- `run_bot` with `entry` takes `args`, a JSON object of what the plugin's run takes (`RunEntry.takes`). They are
  checked before the start, a refusal naming the field and listing what the run takes, and reach the run as one
  `-Dbotmaker.run.arguments` property; a refused or unknown entry lists each entry's parameters. An entry with a
  required parameter stays off the bar, and `Runs.start` refuses it. `Request.RunEntry` carries the arguments.

### Changed

- Every file states its license and copyright by REUSE (`REUSE.toml`, `LICENSES/`), every Java source starts with
  its SPDX header, and the `reuse` workflow checks both on each push.
- Licensed under PolyForm Noncommercial 1.0.0, copyright LiQiyeDev: free for any noncommercial use, commercial use
  needs a license from LiQiyeDev. Releases up to v0.2.1 stay CC0 1.0.
- Built against botmaker-sdk 1.12.0 (was 1.11.0).
- Built against botmaker-shared 0.10.0 (was 0.9.0).
- Built against botmaker-session 0.9.0 (was 0.8.0).
- Built against botmaker-studio-api 0.19.0 (was 0.18.0).
- Built against botmaker-plugin-host 0.14.0 (was 0.13.0).
- Built against botmaker-cli 0.14.0 (was 0.13.1).
- Built against botmaker-runlog 0.2.0 (was 0.1.0).
- Built against botmaker-java 0.4.0 (was 0.3.0).

## [0.2.1] — 2026-11-16

### Fixed

- A tag's release job no longer fails: it adds its files to the release page sluice wrote instead of refusing it.

### Changed

- Built against botmaker-cli 0.13.1 (was 0.13.0).

## [0.2.0] — 2026-11-16

### Added

- **The live runs of this PC as the Runs window shows them** (2026-11-16): `run.claims.LiveRunsView` reads the
  registry and groups its runs by bot (my bot, run copy, side run). Each run has its picks by pooled parameter and
  the last line it printed. It starts and stops nothing; any process may read it.
- **The bot's pools written from the Parameters window** (2026-11-16):
  - `project.params.PoolEdits` puts or removes one pool's method in an `@Pools` group, through JDT, and gives its
    Java line.
  - `JavaPools` writes both copies: `params/bot/<Group>Pools.java` with this PC's elements, and its starting copy
    with the same chain listing none.

- **A dry run, all or none, and pins for several runs** (2026-11-16): `run_bot {runs}` takes `dry_run` (says how
  many can run and what each would be dealt, "7 of 11 can run: …", holding and starting nothing), `all_or_none`
  (starts none unless all can) and `pins` (`pool=value` or `run:pool=value`, the pool and value as a dry run's picks
  write them). `Request.RunSeveral` carries a `run.claims.SeveralAsk` in place of its count; a count's
  `RunsStarted` lists each row that could run, with no run id.
- **Several runs from the MCP** (2026-11-16): `run_bot {runs: k}` starts k runs dealt by the bot's pools and answers
  what started, each run's id and picks, the warnings and what a plugin offers to cover a shortfall (listed, never
  run); `run_state`, `stop` and `read_trace` take a `run_id`. On the channel, `Request.RunSeveral` and
  `CoreEvent.RunsStarted`. The core stays up while several runs go.
- **A run keeps its plugins' values of this PC** (2026-11-15): before a run, each served plugin's method values are
  seeded (`HostValues.readyForRun`) and the run's plan names the folder (`RunPlan.hostValues`), which the agent serves
  through plugin-host's `RunHostFolders`; when the run ends, what it wrote is one commit, `Run of <bot>` (none when
  nothing changed), for a single run and for each of several.

- **What several runs claim is said to be decided while running** (2026-11-15, `run.claims.ClaimCalls`): a start of
  several runs finds the methods of the compiled bot that call `Claims.claim`, and its words end with "decided while
  running: the keys claimed in …", since the host can neither count nor deal those keys ahead
  (`PooledRuns.Outcome.claims`). Two live runs claiming one key, and a key a crashed run claimed, are tested over real
  run JVMs.
- **A plugin's setup work holds a pooled value** (2026-11-15, `run.claims.RegistryHolds`): the contract's
  `liveRuns()` holds the value in the registry of live runs under this process, as the plugin's pool's element, so a
  dealing finds it held; refused with the holding run's words. `HostServices.serveLiveRuns` installs it, in the core
  and in Studio; a parameter no bound plugin's pool fills holds nothing.
- **Several runs are dealt the plugins' pools too** (2026-11-15, `run.claims.BoundMethods`): `startSeveral` takes each
  loaded plugin's pools, binds each to the bot's group method carrying its parameter's mark (a conditional parameter
  only while it applies), and deals them before the bot's own.
- **Several runs of one bot started at once** (2026-11-15, `run.CodeExecutionService.startSeveral`,
  `run.claims.PooledRuns`): one compile, then k rows dealt from the bot's `@Pools` groups and held in the live runs
  under one lock, each run started with its row and run id, and its row freed when its process ends or at once when
  it never starts. Every pooled method is checked against the compile first, and one that is gone, changed its type
  or has no body refuses the start in words. Each run's output goes to `target/botmaker-several/<run id>.log`. While
  they go, neither a Run nor another start compiles over their classes, and no run takes the project's background
  session.
- **The run agent gives each run its dealt values** (2026-11-15, `run.agent.PooledMethods`, `PooledValues`,
  `WrittenValues`): only the listed methods are rewritten as their classes load, to return the value built once in
  the bot's JVM, so a bot reading its parameter by a direct call reads its own row. The agent builds each pool again
  and stops the run (exit 78, `RunAgent.STOPPED`) when it lists other elements than the core dealt from, or a value
  cannot be built; a stopped run ends as its main class initialises, before any of the bot's code (`MainStop`; an exit
  from `premain` takes 60 s on JDK 26 on Windows). A run of several serves `Claims` over the live runs (`RunClaims`)
  and stops when it cannot.
- **A pool's element written one way** (2026-11-15, `run.claims.Canonical`): every class fully qualified from the
  value's imports and each literal by its value (`1_000` and `1000` alike), the identity of an element in the live
  runs, `dealt.json` and a pin, and what the agent builds.
- **The live runs of this PC** (2026-11-15, `run.claims.RunRegistry`): one file per run under
  `UserDirs.data()/live-runs/`, with its bot, run id, the elements its row holds, its run-time claims and its process.
  Every check and write is under one lock shared by every process, a run whose process is gone is dropped as it is
  read, and a plugin pool's element is held for every bot on this PC.
- **Dealing several runs** (2026-11-15, `run.claims.Dealer`): each run asked for is dealt a row, one pick from every
  pool, the plugins' first then the bot's (`PoolSources`), going back on a dead end. It counts `take` and `each`,
  deals a pin as given, and keeps a row on what it held last unless its pool rotates (`DealHistory`, the bot's
  `.botmaker/runs/dealt.json`). The capacity is the rows found, with why there are fewer in words: too few elements,
  elements with nothing to go with, elements another run holds. A plugin that throws fails the dealing by name.
- **The bot's pools listed** (2026-11-15, `project.params.JavaParameters.pools`): every pool of its `@Pools` groups, read
  by botmaker-java's `PoolReader`. An element may be one of the bot's own records.
- **A bot run beside the open one** (2026-11-15, `run.SideRunner`): the contract's `sideRuns()`, served in the core
  and in Studio (`HostServices.serveSideRuns`). It resolves the folder's pom, compiles it with javac only when its
  sources or classpath changed (`botmaker-side-run.stamp`), filling each private parameter the folder lacks from
  `starting-params/`, and starts it with the run agent, its output in `botmaker-side-run.log`. A process still running
  when the host exits is killed.
- **A catalog bot's run copy for a plugin** (2026-11-15, `sharing.CatalogCopies`, the contract's
  `SideRuns.catalogCopy`): got as *Get* gets one (`BmkDownload`, then `BmkOpen.openGot`) into the same bots folder,
  for an official bot only. The listed tag's checked copy serves without a download; a newer listed tag is got and
  replaces it; only with GitHub out of reach does the newest copy kept serve. A bot the catalog, reached, no longer
  lists is not run, and a file that isn't the one it pinned (`BmkDownload.NotPinned`, new) is refused, never swapped
  for the old copy. One copy is got at a time, and the catalog is asked again on each, so a release since BotMaker
  started is got.

- **The `device` tool refuses another instance on the address** (2026-11-14): it connects through shared's
  `AdbDevice.connect(EmulatorInstance)`, which checks the instance's ID file.

- **`StudioProjectSettings.WorkspaceLayout.runChoice`** (2026-11-13): what Studio's Run split button last ran, kept
  in `settings.json` beside the rest of the window's layout; `withPublishDivider` and `withOpenFiles` keep it.

### Changed

- **A plugin's values of this PC read faster** (2026-11-14): `HostValues` parses a holder class again only when its
  text changed. Each value opened used to parse every class, so a window that opens several (the Emulators window's
  Accounts tab opens eight) took a second or more. A write by another process is still seen at once.
- **Words that named Studio's old tabs** (2026-11-13): a refused update, an upgrade's summary, a `.bmk` export refused
  for want of a commit and the `checkpoint` tool's description now say the Versions window. The `hidden_trace`
  setting says the Run tab's Trace.
- Built against botmaker-sdk 1.11.0 (was 1.10.1).
- Built against botmaker-shared 0.9.0 (was 0.8.1).
- Built against botmaker-session 0.8.0 (was 0.7.1).
- Built against botmaker-studio-api 0.18.0 (was 0.17.1).
- Built against botmaker-plugin-host 0.13.0 (was 0.12.1).
- Built against botmaker-cli 0.13.0 (was 0.12.1).
- Built against botmaker-java 0.3.0 (was 0.2.1).

## [0.1.1] — 2026-11-13

### Added

- **A plugin's folder of this PC is never opened as a project** (`plugin.HostFolders.ownedByAPlugin`, 2026-11-13):
  `Projects.opened`, the one way a project opens (`open_project`, Studio's argument, the last project reopened),
  refuses a folder under `UserDirs.config()/plugins/`, saying the plugin's own windows show and change it; real paths
  are compared, so a short name or a link is refused too. `ProjectPreferences` never records one as a recent or the
  last project, and forgets one it remembered.
- **A repair of this PC's values that fails serves them read-only** (`plugin.HostValues`, 2026-11-13): what it
  rewrote is put back, nothing is recorded or committed, and each write or undo is refused with the repair's reason
  until the plugin is loaded again. The commit "Before the upgrade to <version>" holds the values as the older
  version left them. The folder's repository gets `* -text` in `.git/info/attributes`, unversioned, so a restore on a
  PC with `core.autocrlf` puts back LF, not CRLF.
- **Undo of this PC's values** (`plugin.HostFolderHistory`, `StudioServices.hostHistory()`, 2026-11-13): ↶ puts the
  tree of the commit before the current step back as a new commit, "Undo Set GREETING", and ↷ does the step again
  the same way, so nothing is rewritten. Steps go down to the newest upgrade or first commit, never past it. A write
  made since an undo drops what could be redone. A batch commits its writes once, under its own label.
  `ProjectVcs.restoreTo` takes the new commit's origin and label.

- `device` gets `accounts`: the Google accounts signed in on a running instance, by email (the user's call,
  2026-11-12), read only. While BotMaker signs an instance in to Google or out of it, every action that shows,
  touches or changes it is refused (`screenshot`, `shell`, `logcat`, the taps, the app and install actions, `stop`,
  `push`, `pull`; shared's `SignInsRunning`): a password is typed there. Its reads stay open. Nothing in the tool
  signs in, applies a configuration or manages instances.
- `plugin.HostValues`: a plugin's values of this PC (`HostHolder`) kept as Java in
  `<config>/plugins/<group>/<artifact>/`, read and written as a bot's are. The folder is a project the plugin manages
  (`plugin.HostProject`): a `pom.xml` naming the plugin at the version that last wrote, the classes in
  `src/main/java/<group>/<artifact>/`, and its own git, in which each accepted write is one commit labelled with the
  value (`Set GREETING`). An older folder (classes at its root, `.history/`, `host.properties`) is moved into that
  layout once, committed as "Moved from the folder of this PC". Each write is compiled against the plugin's classpath
  and refused with javac's sentence when it would not compile, committing nothing; the pom's version refuses a write
  from a version older than the last writer (a `-SNAPSHOT` is older than its release). Method values only so far. A
  write locks the folder across processes (`.lock`).
- `StudioServices.hostValues()` is served, with or without a bot open (`plugin.HostFolders`): the newest version of a
  plugin bound in this process serves its values of this PC, and a project pinning an older one gets that copy.
- A newer plugin version repairs its host folder before its first read or write (`plugin.HostUpgrade`), as a bot's
  values are on that plugin's upgrade: its `@Migrate` rules when the older jar is on this PC, then a gone id removed and
  a value that no longer compiles reset and marked `@Refactor`. What it replaces is committed first ("Before the
  upgrade to …") and the repair is one commit ("Upgraded to …"), the version recorded only once it succeeded.
- A bot's values never hold a value of this PC: a bind plans no host holder, and `pluginValues()` neither reads,
  opens nor creates one.
- `device`'s `focus` names the home app and marks an app in front that is the emulator's own (its launcher, store or
  ad), and reads the resumed activity when no window has the focus.
- `device` no longer lists or starts GameLoop (2026-11-12, dropped with shared's support for it).
- `device`'s `checks` and `fix` cover BlueStacks, LDPlayer, MuMu and MEmu (shared's
  `WindowsEmulatorChecks`); `fix` with `undo` puts back the last Fix of the check it names.
- `CoreClient.watchCalls()` asks for every MCP call (`Request.WatchCalls`), as Studio's Assistant window does.
- Every MCP call the core serves is told to each client that asks (`Request.WatchCalls`), with or without a project
  open: the `CoreEvent`s `ToolCallStarted` (tool, plugin, arguments, when) and `ToolCallEnded` (OK, refused or error,
  the reply, how long), each image in the reply as a JPEG thumbnail at most 960 px across. The last 500 calls are kept
  in memory (the images of the last 50), and a client that asks hears them first. The calls are told on a thread of
  their own, so a slow client never holds up a tool's answer. A plugin's tool names its plugin in its `_meta`
  (`botmaker/plugin`).
- What a call did to a device is told under it: `ToolCallStep` (the device, the ADB command, frame grab, install, push
  or window input, whether it worked, what came back, how long) and `ToolCallProgress` (an install's upload, in bytes,
  each second). `ToolCallEnded.elsewhere` counts the steps that ran meanwhile on a thread without any call's scope.
  The first 200 steps of a call are kept for a client that asks later.
- `ToolCallEnded.extras` says what a call did that its reply's text does not: the points a `device` tap or swipe
  touched (`botmaker/tap` in the reply's `_meta`) and the methods an `edit_code` changed, by file, class and method
  (`botmaker/changed`). An image part carries the image's own width and height, so a point drawn on its thumbnail
  lands where it was touched.
- The MCP tool `device`, served by the core with or without Studio and a project open (with Studio attached too
  since 2026-11-11, when the Assistant window's session was found to have none): list the emulators on this computer,
  start and stop one, read its checks and run their fixes, list its apps, search Google Play for a game's package,
  install one (a file, or its Play page), launch, stop and restart it, read what is in front, take a screenshot, tap,
  swipe, press a key, and run a read-only adb shell command. Each action names its instance as `list` does.
- `device` covers raw adb too: `logcat` (the last lines, of one running app, from a level up, holding a text), `processes` (pid,
  memory, name, filtered by name), `crash` (an app's main process, by its pid, to test what follows), `push` (a file
  from this computer, only under `/sdcard`, `/storage` or `/data/local/tmp`, never a hidden file or BotMaker's
  settings) and `pull` (into BotMaker's `pulls` cache folder only, numbered past a file already there). A push's and
  a pull's bytes go out as the call's `ToolCallProgress`.
- A bot's plugins' MCP tools with no Studio: a project opened through the MCP serves its plugins' tools from the core,
  by the names Studio gives them (`botmaker_setup`, …), until Studio attaches and serves its own. A tool that needs
  Studio's screen answers that it does, with `start_studio`.
- Plugin MCP tools with no bot open: the core binds every plugin the catalog lists from an admin or trusted publisher,
  at its newest release this contract serves, checks each jar and pom against the catalog's sha256 (a jar that differs
  is left out), and serves their tools until a project opens; they come back when it closes. A tool that needs a bot
  says to `open_project`. A core run from a checkout takes a plugin's local `-SNAPSHOT` build first. `core_status`
  lists what was bound and left out.
- `core_status` (the core's version and process, whether Studio is attached, the open project, a running bot, and the
  jars rebuilt since it started) and `quit_core` (ends the core so the next call starts a fresh one; refused while a
  bot runs, and while Studio is attached unless `force`), served whether Studio is attached or not.

### Changed

- The MCP server's instructions speak of a BotMaker bot, Studio open or not, so a client the core serves alone
  (`botmaker ai`, `mcp-bridge`) is not told it works in Studio.
- `McpConfig` writes Studio's endpoint as the cli's `AiTool.Connection.Http`.
- Built against botmaker-sdk 1.10.1 (was 1.10.0).
- Built against botmaker-shared 0.8.1 (was 0.8.0).
- Built against botmaker-session 0.7.1 (was 0.7.0).
- Built against botmaker-studio-api 0.17.1 (was 0.17.0).
- Built against botmaker-plugin-host 0.12.1 (was 0.12.0).
- Built against botmaker-cli 0.12.1 (was 0.12.0).
- Built against botmaker-java 0.2.1 (was 0.2.0).

### Removed

- `assist.AiTool` and `assist.BotGuard`: they are the cli's now (`com.botmaker.cli.ai`), with a stdio connection beside
  the endpoint, a guard in a bot's folder for every client, and `botmaker ai` to start one without Studio.

### Fixed

- Opening a project in a core whose jars were rebuilt under it (`NoClassDefFoundError`) answered nothing, so Studio
  loaded forever; the open is now refused with why, the project's lock released, and its plugins unbound.
- A plugin's parameter group committed in `plugins/` while `params/` has its own (an older Studio's move) was never
  offered back, since `params/` held the file already: `HolderMove` now plans removing the copy, `params/` kept as
  it is and every use of the copy following it, and the banner says it is a committed copy.

### Changed

- Built against botmaker-cli 0.12.1, whose catalog check fills a bot's `params/` from `starting-params/` before it
  compiles the tag.

## [0.1.0] — 2026-11-10

### Added

- A plugin's window starts one of its declared runs (`Runs.start(RunEntry)`, 2026-11-09): `HostRuns` asks the host's
  new `Requests.startEntry`, which the core runs as `Request.RunEntry`, and refuses with a status line while a run goes
  or when no loaded plugin declares the entry. `RunEntries.Declared` carries `onBar`.

### Changed

- The run's trace rewrites the classes a reload compiles beside the bot's class folder too
  (`target/botmaker-explore/gen-<n>`, `TracePlan.isBotClass`, 2026-11-09), so a bot reloaded by a run exploring on
  its own keeps its call trace.
- `LockResolver` locks a whole class that carries an annotation marked `@Param.WrittenByRun` (the SDK's `@Facts`), with
  the reason "Facts are written by the run." (`RunWritten`, 2026-11-09), and the file declaring one is
  `Managed.FACTS`, badge `Facts - Read Only`. The annotation is read by its binding, or resolved through the unit's
  imports and package (a single-type import shadowing the rest, a nested name tried with `$`) and loaded from the
  plugins' loader; a file's verdict is kept until it changes.
- A tool's refusal that shows an image (save_digits' cut boxes) is sent as a result whose text starts `REFUSED:`,
  not as an MCP error: Claude Code shows only an error's text, so the image never reached the assistant (2026-11-09).
- Built against botmaker-sdk 1.10.0.
- Built against botmaker-shared 0.8.0.
- Built against botmaker-session 0.7.0.
- Built against botmaker-studio-api 0.17.0.
- Built against botmaker-plugin-host 0.12.0.
- Built against botmaker-cli 0.12.0.
- Built against botmaker-runlog 0.1.0.
- Built against botmaker-java 0.2.0.

### Removed

- `SessionEnvironment.x11InstallCommand`: nothing installs an X11 session now (Studio's `WaylandNotice`, 2026-11-09).

### Added

- `Request.Restore` is Review's Undo, asked of the core (2026-11-09). `parser.refactor.FunctionRestore` finds the
  newest version without the refactor's mark and writes the function back from it, with the imports it names. It
  refuses with a sentence when it cannot. The write is one step of the core's history. The open file's new text comes
  as `MethodsChanged`, and another file comes as `SourcesChanged`. `CoreClient.restore` sends it.
- `ManagedMigrations.anyMethod(BotIndex)` says whether any method is annotated `@Migrate`, read from the trees.
- `PluginUpgradeService.rebuiltRepair()` plans the repair a rebuilt dev plugin needs under the same `-SNAPSHOT`
  (2026-11-09): gone ids removed, values that no longer compile reset and marked `@Refactor`. It returns a `Rebuilt`
  with the plan and what could not be checked. `applyRepair` writes it, and `pinnedJar` resolves the pinned jar.
- `ManagedRepairs` retypes a marked method whose return type no longer resolves to the type the plugin declares now:
  a type that moved package (the SDK's `Run`, `api.flow` → `api.bot`). It writes the simple name and re-points the
  import, or the whole name when the file imports another type of that name. A generic type is not retyped. An
  unresolved import that only a removed value used goes with it, and the repair says so. An unused import the author
  left stays.

### Changed

- `BotSources`' read-only walks (`firstMatch`, `scan`, `index`) reuse their last read of the source tree while no file
  or directory under it has changed, checked by one stat each (2026-11-09). A read made within 100 ms of a file's
  modification time is not kept, since the file system's clock is coarse. Before, every value a plugin opened walked
  and read the whole tree again.
- `ProjectConfig` finds the entry's package, and whether a file holds `main`, through botmaker-java's `BotEntry`
  (2026-11-09). It no longer uses a regex prefilter of its own.
- `StarterSources.blank` builds the blank bot's class as a tree and prints it through `SourceFormatter` (2026-11-09).
  The formatter leaves no blank line between `public class MyBot {` and `main`.

### Fixed

- A statement dropped on the line after a comment (insert, paste, a host's statement, a move, a lifted value) goes
  through the rewrite like any other (2026-11-09). It was the node's debug print, spliced in as text at the comment's
  end, which ignored the formatter and could fail to parse. `CodeEditor`'s `PendingInsert` is gone.
- Taking a plugin's mark off a value the bot still names removes the annotation with `ASTRewrite.remove`
  (2026-11-09), not by cutting its characters out of the file (`ManagedRepairs.unmarked`).

- A plugin's old parameter fields are repaired on every bind (2026-11-05, params-cleanup phase 1), not only on an
  upgrade. A field whose id the group in `params/` also marks is removed, or kept unmarked while the bot still names it.
  A field of what is now a method value (`launchTargets`) becomes that method. A dev-mode reload of the same
  `-SNAPSHOT` runs no upgrade, so the SDK's `@Param` fields used to stay beside their group
  (`ManagedRepairs.leftoverFields`).
- A plugin's parameter found in another group than its holder's moves there on bind (2026-11-05, params-cleanup
  phase 2). The method moves whole, comments and value included, in `params/` and in its starting copy. The target
  group is written when missing, and a group pair the move empties is deleted. A move is skipped, with a warning,
  when the starting copy lacks the method, the target has a method of that name, or the bot would stop compiling
  (`MisplacedParams`).

### Added

- `JavaParameters.newGroup` writes the bot's own empty group, `params/bot/<Name>.java`, and its starting copy, and
  refuses a name Java does not accept or one the bot already has (2026-11-05, params-cleanup phase 5).
  `JavaParameters.ownGroups` lists the bot's groups by their files, an empty one too. `JavaParameters.declaration`
  answers where a parameter is declared, as a use, for the window's *Open in code*.

### Changed

- A parameter's category is the class that holds it (2026-11-05, params-cleanup phase 4): the reader sets it to the
  group's simple name, and an edit that changes it is refused. The upgrade and every bind strip `category = …` from
  `@Param` and `@Param.Shown`. A method row's description falls back to its group's. `JavaParameters.add` takes the
  new parameter's `Param.Changes`; `categories(…)` is gone.
- Types compared as types (2026-11-05, clean-java phase 10): a signature edit asks `TypeNodes.writes` whether the file
  already names the type. A type written `Map<String,  Point>` stays as written when the same type is picked, and a
  class that only shares a simple name, or the raw form of a generic, is written. `LockResolver` locks `main` however
  its `String` array is spelled.
- Reading through the tree (2026-11-05, clean-java phase 9): `ProjectConfig` reads `package` and `main` from a parse, so
  a comment or a string saying them no longer makes a folder a bot or moves its package; a `main` counts only with
  `String[]` or no parameters, where the text match took any. `PluginHolders` finds the lines naming a removed plugin's
  files on the tree, so a trailing comment or a string is no reference. A file that does not parse is read by its tokens
  for both questions, and every such file is reported on deletion.
- Comments stay comments (2026-11-05, clean-java phase 8): a comment block, a holder's doc comment and the ▶ Try
  class's header all write through `CommentText`, so what is typed cannot end the comment. `*/` in a block comment, a lone
  carriage return and a unicode escape used to be refused as an edit that broke the code, or broke the compile. A
  comment with code after it on its line stays a block comment: editing `/* note */ int b = 2;` used to write
  `// renamed int b = 2;`, and the statement was gone.
- The `@Migrate` engine substitutes trees (2026-11-05, clean-java phase 7): a rule's body is parsed once per plan and
  filled through an `ASTRewrite`, each part keeping the bot's spelling and comments; parentheses come from
  `Precedence` on the tree, so `twice(inc(x))` becomes `(x + 1) * 2`, not `x + 1 * 2`. A managed value's rule substitutes
  copies of its parts. A seeded rule is built with `ast.new*`, and `migrate write` parses the author's body and refuses
  one that is not one expression or statement; a comment inside that body is not kept.
- New files and moved imports are trees (2026-11-05, clean-java phase 6): `ClassKind.source`, `BotMethods`' new
  class and `Seed.skeleton` build their unit through `ManagedHolders.unit`, which writes no package for the default
  one; `HolderMove` renames and adds imports through an `ASTRewrite`, not text offsets. An edit whose rewrite cannot
  be applied (`AstRewriteHelper.RewriteFailed`) is told as a status line and publishes nothing, where it used to
  publish the unchanged source.
- A parameter's value crosses as a node (2026-11-05, clean-java phase 5): `ParameterRow.value()` is the
  `JavaValue` the file was read into, `valueText()` what a cell shows, and two rows are equal when their values
  match as trees. Nothing parses a row's value again to write it. A migration step's parameter name is a name node.

### Removed

- `RunnerValues` and the `<data>/runner-values/` copy of a runner's values (2026-11-05): `params/` is the only store.
  An update keeps it (`UnpackedBots.moveValues`, and git for a merged tag), and nothing reads the old files.
  Removing a run copy now forgets its values.

### Added

- `read_trace` follows a run by cursor (2026-11-05, plan phase 12): given `from` (the `next` of an earlier answer, or
  -1 for now), it answers with the whole lines since then. Its first line says `next=… starts=… ends=… busy=…
  skipped=…` (`RunLog.since`). `botmaker bot run` streams a run with it.
- The MCP without Studio (2026-11-05, plan phase 11). With no client attached the core serves `list_projects`,
  `open_project` and the run tools (`run_bot`, `stop`, `run_state`, `read_trace`, `reports`) itself (`CoreHome`), beside
  its edit tools. A project the MCP opened stays open until a client takes it. A run its client kept going on leaving
  (`Request.Close(keepRun)`) keeps the project open, and the core up, until it ends; a client that opens the project
  meanwhile hears `RunState(RUNNING)` and the pid. `CoreLauncher` saves the command it started a core with as
  `core-command.json`, which `botmaker mcp-bridge` runs when no core answers.
- Phase 10d (2026-11-05), one way in.
  - The core serves the MCP for every client. Its own edit tools run on the open project's thread (`OpenProject.bot()`).
    A client registers its tools over its channel (`Request.Tools`), and the core forwards each call (`Reply.Call`).
    The client answers with `Request.Called`. Before each of its own tools runs, the core asks the client with a screen
    (`ADMIT`). `ServedTools` keeps the list, and a client's tools go when its channel ends. The core's own
    tools are served only while a client with a screen admits them, so a Studio that stops serving stops them too; a
    change removes and adds only the tools that changed.
  - `CoreLink` keeps a client tied to the core. When the core stops, the link starts a new one and `Rejoin` reopens the
    project and the open file. A client hears `stopped` and `restarted`, or `lost` after three failed tries.
  - The open-time passes (`ProjectOpenMigrations`) run in the core before it reads the sources.
    `CoreEvent.Opened` tells a client what they did.
  - The core binds the MCP port saved in `mcp.json`, and a free port when that one is taken.
  - `TypeCatalog` moved here from Studio.
- Phase 10c (2026-11-05), plugins through the core.
  - A client's plugin writes the bot through the core. Each write is a `PluginWrite` in `Request.PluginWriting`.
    `Request.Batch` opens and ends a batch, and what a batch writes is one step of the core's history.
    `HostPluginValues.installForwarding` sends a copy's writes on, and `perform` makes a forwarded write.
  - The core resolves the pom alone: `OpenProject.Libraries.resolve` returns a `MavenService.Resolution` and does the
    contract's `reconcile`. The core writes missing holders on first attach and after `Reload`. It tells
    `CoreEvent.LibrariesResolved` as a client attaches and before a reload's answer.
  - `Request.Try` carries a `run.trial.TrialAsk`: a statement by `BlockId` with its given values, or a method run on its
    own. The core plans it and writes the caller. `ProbeCalls` moved here from Studio.
  - The core's plugins have their own `HostRuns` and `HostHistory`.

### Removed

- Phase 10d (2026-11-05): `Request.Commit` and `Request.Rewritten`, `CoreEditor.commit(file, original, source, label)`,
  `HomeEndpoint`, and `McpEndpoint.start`. Java text no longer crosses from a client to the core, and the core's server
  is the only MCP.
- `Request.Recorded` and `CoreClient.recorded`, since a plugin's writes are the core's. `CoreEvent.UiRequest`, never
  sent: the core forwards no window, and its `hasUi()` is false.

- Phase 10b (2026-11-05), runs in the core. `OpenProject` owns `CodeExecutionService` and `DebuggingService`. New
  requests: `Compile`, `Run`, `RunEntry`, `Try`, `Debug`, and the `Request.Control`s `Stop`, `Answer`, `Debugging`, which
  run on a thread of their own so a stop never waits behind a slow ask. New events: `RunTraced`, `RunFrame`, `RunProcess`,
  `DebugSession`, `DebugPaused`, `DebugFollowed`, and `SourcesChanged`, which names files beside the open one that
  changed on disk without their text, so a parameter's value stays off the channel. `params/` is fitted when the project
  opens. Closing a project ends its bot, and so does the last client leaving. `HostRuns` takes the pid as a supplier.
  `CodeExecutionService` no longer holds a UI thread or merges a run's parameter values into a client's copies: disk
  holds them and its `sourcesWritten` has the owner read them back.
- Phase 10a1 (2026-11-05), the core's side of Studio's cut-over. `OpenProject.open` makes the open-time writes (the
  remotes' names, the contract's dependency, a plugin's editor libraries). Two requests, `Rewritten` and `Recorded`,
  carry a client's migration and a plugin's writes; a recorded text becomes the core's. `Reload` resolves changed
  libraries again. The sources and settings are read from disk before each request, so a write made outside the core is
  never overwritten, and a new text of the open file is told as `MethodsChanged`. A refused show leaves no file open. A
  pom that does not resolve still opens. Sources are read without following links. `ProjectState.setSavedByCore` stops a
  client's snapshot writing sources, and a run's kept values go to disk at once. `CoreLauncher.process` passes the module
  path and the sandbox, and a core that dies as it starts fails the connect at once.
- `server` (2026-11-05): the core as its own process, not yet used by Studio. `CoreMain` serves on a free port of
  `127.0.0.1` behind the MCP's token and hello, says where in `core.json` in the cache directory, and ends after ten
  idle minutes or on a quit while nothing uses it. `CoreServer` serves the MCP, `/core` (what it is), `/core/quit` and
  the clients' channels at `/studio`, a stream of JSON lines one way and a post per message the other (`Channel`,
  `ChannelClient`), opened only for a client of the core's version. `CoreLauncher` finds the running core or starts
  one, one start at a time under a lock beside `core.json`, asks an older unused core to quit and refuses a client
  while an older core is in use, naming both versions. `ProjectLock` holds an open project for one process; a dead
  owner's lock is taken. `McpEndpoint.guard` puts a server behind the token.
- A project open in the core's process (2026-11-05), not yet used by Studio. A channel carries `Request`s (open, show a
  file, apply, a user's edit, an undo or redo, an assistant's commit, close), each answered, and `Reply.Told` gives every
  attached client each change. `OpenProject` holds the project, its lock and its plugins, runs every ask on one thread
  in arrival order and saves each accepted change of the open file as it lands; `Projects` keeps one project per core
  and closes it when its last client leaves. `CoreClient` is the client's side. `CoreEditor.commit` takes a session's
  texts too.

### Changed

- The hello proof signs `<port>:<nonce>`, the port the client asked on, so a proof cannot be relayed from another
  port. `ProjectLock` refuses a linked `.botmaker` and never writes through a link. A channel the core ended is sent no
  `DELETE`.
- `assist` (2026-11-05): the MCP endpoint and its tools moved from Studio — `McpEndpoint`, `McpTools`, `ToolGroup`, the
  file, project, run and Studio tools, `RunLog`, `PastRuns`, `HomeEndpoint` with `HomeTools`, `AssistTurn`,
  `AssistTools`, `BlockView`, `StudioDriver`, `LiveBot`, `McpConfig`, `AiTool` and `BotGuard`. The MCP SDK and Jetty
  are this module's dependencies now. `ToolGroup.driven` and `homeTools` say whether Claude drives a client's screen
  and what the home serves of it, so `HomeEndpoint` names no client.
- `parser.StatementKind` and `parser.StatementBodies` (2026-11-05): what a statement is as the editor draws it, and which
  bodies it holds; Studio's canvas and the assistant's `read_tree` both read the code through them. `parser.CallOwner`
  moved from Studio with them. `edit.DeclarableTypes`: the types a variable may be declared as, which a client offers.
- `plugin.UiPort` (2026-11-05): the look and choosers a plugin's dialogs reach, which a client with a screen fills;
  `UiPort.NONE` answers `Theme.PLAIN` and `Dialogs.NONE`, a host with no UI.
- The plugin host classes, moved from Studio (2026-11-05): `HostServices`, `HostRuns`, `HostHistory` (told the history's
  changes by `told`), `HostPluginValues`, `HostValueContext`, `HostTypes`, `HostParameters`, `HostParamScope`,
  `HostActionContext`, `HostOverlayContext`, `ConstantValues`, `EntryPoints`, `ToolCalls` and `WriteSteps` in `plugin`;
  plugin upgrade in `services.upgrade`; `services.JitPackSearch`.
- Sharing, moved from Studio (2026-11-05): the rest of `sharing` (publishing, the `.bmk` export and download, bot links
  and installs, the gallery, the plugin catalog, new projects' choices) and `services.LocalBuilds`. Also
  `project.ClassKind` (was Studio's `ClassFiles.Kind`) and `run.RunEntries`, a plugin's declared runs.

- Compile, run, try and debug, moved from Studio (2026-11-05): `com.botmaker.core.run` (`CodeExecutionService`,
  `DebuggingService`, `BotJvm`, `TreeCompile`, `WarmTries`, `ConsoleBatcher`, `RunTelemetry`, `RunCheck`, the run agent
  in `agent`, the try host in `tryhost`), `run.trial`, `run.debug`, and `run.capture` (`Capture`, `DesktopGrab`,
  `SessionEnvironment`). A run's check answers a `RunCheck.Verdict`, and the run tells its problems as
  `CoreEvent.Diagnostics`, which gains the severity `INFO`. `ProjectState.activeFileName` names the open file as the
  protocol does.
- Run events (2026-11-05): `CoreEvent.RunLogged` (a run that wrote a log, and its folder), `InputAsked` (the bot's
  question) and `Status` (the status line), and `runtime.RunFolders`, a project's run folders newest first.
- The project's undo history (2026-11-05): `CoreEditor.step(HistoryStep)` undoes and redoes whoever made the step,
  `recordRewrite` records files a plugin already wrote, and a new `CoreEvent.HistoryChanged` says what the Undo menu
  shows. `MethodsChanged` now carries the file's whole new text and whether its new names are the editor's guesses,
  which is what a client redraws from; an undo announces what it put back the same way.
- `CanvasEdit` (2026-11-05): every gesture the canvas can make, as a typed record naming its nodes by `BlockId`, each
  with a JSON round trip, run by `CoreEditor.userEdit`. A gesture may carry Java the user typed, so an assistant's
  request carrying one is refused.
- The module (2026-11-05), with the protocol a client and the core speak: `com.botmaker.core.edit.Edit`, the edits a
  client asks for (insert, set a slot, move, delete, rename) in an `EditRequest`, and `HistoryStep` (undo, redo, the
  project's), answered by an
  `EditResult` (accepted with the methods it changed, or refused with the reason); `com.botmaker.core.event.CoreEvent`,
  what the core tells its clients (methods changed, diagnostics, run state and output, a request for a window, a
  refusal). `CoreJson` reads and writes every one as JSON. `CoreLayersTest` keeps the module free of UI and Studio.
- The open project and the plugin host, moved from Studio (2026-11-05), each in the package it had there under
  `com.botmaker.core`: `project` (`ProjectState`, `ProjectConfig`, `ProjectCreator`, `ProjectRepair`,
  `ProjectOpenMigrations`, `LockResolver`, `PomInfo`, `UserLibrary`, `PluginFiles`, `ProjectManager`, the project's
  settings and preferences, `migration`), `plugin` (`PluginHost`, `PluginGate`, `PluginOwners`, the released and
  duplicate plugins, `PluginLogs`), `services.MavenService` and `ContractDependency`, `config`, `events.EventBus`,
  and what those need: parts of `project.managed`, `project.params` and `project.vcs`, `sharing`'s catalog client and
  unpacked bots, `runtime.JavacRelease`, `parser.refactor.ReviewMarker`. Studio calls them in-process. JavaFX is a
  `provided` dependency only for compiling against the contract's slot editors. A `tests` jar carries `TestPlugins`,
  `TestValues`, `TestValue`, `TestOutcome`, `MigrationTypes` and `TestScreen` for Studio's tests.
- The edit engine, moved from Studio (2026-11-05), each in the package it had there: `parser` (`CodeEditor`, which
  reports through the new `EditorOutput`; `NodeCreator`, `SlotVacancy`, `factories`, `handlers`, `guard`, `refactor`),
  `state` (undo), `project.managed`, `project.params`, `project.vcs.BlockDiff`, `migrate`, `index`,
  `nav.LibrarySource`, `validation`'s `DiagnosticLevel` and `ErrorTranslator`, `plugin`'s `PaletteCuration` and
  `ValueWire`, `services.EditorCompanions`. ClassGraph and LSP4J come with them.
- `edit.CoreEditor` (2026-11-05): an `EditRequest` applied by `BlockId` in the tree, with no drawn block, as one undo step
  or not at all, answered with the methods it changed and told to clients as `MethodsChanged`. `EditRequest.Guard` says
  whether a new compile error refuses an edit. `EditSession`, `EditStage` and `EditWorkspace` came from Studio's
  assistant, as did `Outcome` and `PaletteEntry`; `validation.SourceChecks` (unfilled slots, deprecated calls) and
  `nav.SourceNavigation` came from Studio too, neither knowing a block.

### Security

- A remote's fetch, tag listing, clone, attach and join give the user's GitHub token to GitHub only, as push already
  did (2026-11-05); a remote on any other host used to receive it.
