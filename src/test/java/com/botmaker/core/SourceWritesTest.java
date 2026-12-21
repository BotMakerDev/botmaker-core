// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * <b>A bot's {@code .java} reaches the disk through {@code project.SourceWriter} or the edit pipeline</b> (core
 * {@code CLAUDE.md}, made a test by plan {@code 2026-12-04-params-variants.md} phase 9): every main class that writes
 * or moves a file is named here with its reason. A new writer is a decision: route it through {@code SourceWriter},
 * or add it with why it may write.
 */
class SourceWritesTest {

    private static final Path MAIN = Path.of("src/main/java/com/botmaker/core");
    private static final Pattern WRITE = Pattern.compile(
            "Files(\\.|::)(write|writeString|move|newBufferedWriter|newOutputStream|copy|createFile)\\b"
                    + "|new (FileWriter|FileOutputStream)\\(");
    /** Comments, text blocks, strings and chars, read left to right, so a {@code "/*"} string starts no comment. */
    private static final Pattern COMMENT = Pattern.compile(
            "/\\*.*?\\*/|//[^\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'", Pattern.DOTALL);

    /** Each class that may write a file itself, by its path under the core's package, and why. */
    private static final Map<String, String> ALLOWED = Map.ofEntries(
            // The writers of a bot's Java.
            entry("project/SourceWriter.java", "the one writer: parse, compile, journal, temp file, put back"),
            entry("project/FileJournal.java", "the journal SourceWriter hears each write through"),
            entry("server/OpenProject.java", "the edit pipeline: an accepted edit, a restore, an assistant's turn"),
            entry("edit/ProjectHistory.java", "the edit pipeline: undo and redo put a file back as it was"),
            entry("services/BotSources.java", "a rename's rewrite across the bot, each file journaled"),
            entry("services/upgrade/PluginUpgradeService.java", "an upgrade's repair, after its snapshot; the bot "
                    + "is compiled on the new versions after it lands (ProjectUpgrade.Compiles)"),
            entry("project/ProjectCreator.java", "a new bot's first files"),
            entry("project/ProjectRepair.java", "a file the bot lacks put back, as the user asked"),
            entry("project/migration/SchemaMigrations.java", "a parked class moved back where it was"),
            entry("project/vcs/GitMerges.java", "a merge's result, as git gives it"),
            entry("project/vcs/GitFolder.java", "the bot's .gitignore and git exclude lines"),
            entry("project/vcs/RepairPoints.java", "a repair point restored, as git gives it"),
            entry("project/ProjectManager.java", "a whole bot folder archived, restored or moved"),
            entry("sharing/BmkEdit.java", "a .bmk's sources copied into a new bot to edit"),
            entry("sharing/BmkOpen.java", "a .bmk unpacked into its run copy"),
            entry("sharing/UnpackedBots.java", "a run copy's folder moved to its tag"),
            entry("sharing/BmkDownload.java", "a .bmk downloaded"),
            // Private Java of this PC, never the bot's.
            entry("run/values/BotValues.java", "the user's values: the core's private project of this PC"),
            entry("run/values/FactStore.java", "facts: the core's private projects of this PC"),
            entry("plugin/HostValues.java", "a plugin's values of this PC, compiled before they land"),
            entry("plugin/HostProject.java", "a plugin's project of this PC: its pom and classes"),
            entry("plugin/HostFolderRename.java", "a renamed plugin's project of this PC, copied from its former one"),
            entry("plugin/BotFolderRename.java", "a renamed plugin's files in a bot, moved to its new folders"),
            entry("plugin/ValueProject.java","a private project's .gitignore and .gitattributes"),
            entry("server/Showcases.java", "a plugin's showcase bot of this PC: its first class and pom"),
            entry("server/ShowcaseFill.java", "a showcase's copies of the plugin's files"),
            entry("run/variant/Variants.java", "a run's variant sources and classes, below target/"),
            entry("calls/CatalogReleases.java", "a called release's downloaded .bmk, moved into ~/.m2"),
            entry("calls/LinkedLibraries.java", "a library-bot's compiled classes and pom, below target/"),
            entry("run/CodeExecutionService.java", "▶ Try's generated caller, below target/botmaker-trial"),
            // No Java.
            entry("project/PomInfo.java", "the pom"),
            entry("services/PomModel.java", "the pom"),
            entry("services/MavenService.java", "the pom"),
            entry("services/upgrade/StagedPlugin.java", "a copy of the pom in a temp folder"),
            entry("sharing/StudioPublishHost.java", "the pom with the systems a publish ticked"),
            entry("project/BotIcon.java", "the bot's icon"),
            entry("project/ProjectMode.java", "the Editor mode marker"),
            entry("project/StudioProjectSettings.java", "the bot's settings of this PC"),
            entry("plugin/HomePlugins.java", "Home's plugin pom and jars, in the cache"),
            entry("index/TypeSummaryManager.java", "the type index cache"),
            entry("migrate/ApiCache.java", "a plugin's API cache"),
            entry("parser/guard/RefusalJournal.java", "the refusals log"),
            entry("assist/ToolTimes.java", "the tool times log"),
            entry("pilot/PilotPreferences.java", "the pilot's preferences"),
            entry("run/agent/RunEnd.java", "a run's end words"),
            entry("run/agent/TracePlan.java", "a run's trace plan"),
            entry("run/claims/DealHistory.java", "the deal history"),
            entry("run/claims/RunRegistry.java", "the live runs' registry"),
            entry("run/RunAgentJar.java", "the run agent jar, in the cache"),
            entry("run/RunWriterJar.java", "the run writer jar, in the cache"),
            entry("run/TryHostJar.java", "the try host jar, in the cache"),
            entry("run/values/ScopeHash.java", "this PC's scope-hash key"),
            entry("server/CoreFile.java", "the core's address file"),
            entry("server/CoreLauncher.java", "the core's launch log"),
            entry("sharing/Advisories.java", "the advisories cache"),
            entry("sharing/BmkExport.java", "an exported .bmk"),
            entry("sharing/CatalogClient.java", "the catalog cache"),
            entry("sharing/ProgramEntries.java", "a desktop entry of the program"));

    @Test
    void onlyTheNamedClassesWriteFiles() throws IOException {
        TreeSet<String> writers = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(each -> each.toString().endsWith(".java")).toList()) {
                String code = COMMENT.matcher(Files.readString(file)).replaceAll("");
                if (WRITE.matcher(code).find()) writers.add(MAIN.relativize(file).toString().replace('\\', '/'));
            }
        }
        assertFalse(writers.isEmpty(), "run from the module's root");
        assertEquals(List.of(), writers.stream().filter(each -> !ALLOWED.containsKey(each)).toList(),
                "writes a file outside SourceWriter: route it through SourceWriter, or name it here with why");
        assertEquals(List.of(), ALLOWED.keySet().stream().filter(each -> !writers.contains(each)).sorted().toList(),
                "named here but writes nothing any more: take it off the list");
    }
}
