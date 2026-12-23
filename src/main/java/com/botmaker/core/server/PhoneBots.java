// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.core.pilot.PhoneParameter;
import com.botmaker.core.pilot.PilotBots;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.Pickers;
import com.botmaker.core.project.ProjectInfo;
import com.botmaker.core.project.ProjectKind;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.SharedGroups;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.java.grammar.JavaValue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The bots of this PC as the Remote Pilot offers them: those of the projects folder, then those open from elsewhere. A
 * value is written where Studio's Parameters window writes it, the user's values of this PC, and a start is
 * {@link Projects#startFromPhone}'s.
 */
final class PhoneBots implements PilotBots {

    private static final String NO_SUCH = "The bot has no such parameter any more.";

    private final ProjectManager projects;
    private final Supplier<? extends Collection<Path>> open;
    private final Function<Path, String> starts;
    private final Variants.Libraries libraries;
    private final Pickers pickers;

    /**
     * @param open    the folders of the bots open now
     * @param starts  starts one run of the bot in a folder and answers its id, or throws {@link IllegalArgumentException} with why not
     * @param pickers what draws a parameter's own editor for a phone; its owner closes it
     */
    PhoneBots(ProjectManager projects, Supplier<? extends Collection<Path>> open,
              Function<Path, String> starts, Variants.Libraries libraries, Pickers pickers) {
        this.projects = projects;
        this.open = open;
        this.starts = starts;
        this.libraries = libraries;
        this.pickers = pickers;
    }

    @Override
    public List<Bot> bots() {
        return folders().stream().map(dir -> new Bot(dir.toString(), dir.getFileName().toString())).toList();
    }

    private Set<Path> folders() {
        Set<Path> out = new LinkedHashSet<>();
        for (ProjectInfo each : projects.listProjects()) {
            Path dir = each.projectPath().toAbsolutePath().normalize();
            if (ProjectKind.of(dir) == ProjectKind.BOT) out.add(dir);
        }
        out.addAll(open.get());
        return out;
    }

    /** The folder of the listed bot {@code id}: a phone names one of the list, never a folder of its own. */
    private Path folder(String id) {
        return folders().stream().filter(dir -> dir.toString().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(GONE));
    }

    @Override
    public List<PhoneParameter> params(String bot) {
        return shown(read(folder(bot)));
    }

    private List<PhoneParameter> shown(SharedGroups.Bot read) {
        return PhoneParameter.of(read, pickers.offered());
    }

    @Override
    public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
        SharedGroups.Bot read = read(folder(bot));
        ParamDeclaration declared = read.declared().parameters().stream()
                .filter(each -> each.key().toString().equals(param)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(NO_SUCH));
        Optional<String> refused;
        if (typed.isEmpty()) {
            refused = read.values().forget(declared.key(), "Put " + declared.name() + " back from the phone");
        } else {
            JavaValue value = PhoneParameter.value(read.shapes().get(declared.key()), typed.get())
                    .orElseThrow(() -> new IllegalArgumentException("“" + typed.get() + "” is not a value of "
                            + declared.name() + "."));
            refused = read.values().write(declared, value, "Set " + declared.name() + " from the phone");
        }
        refused.ifPresent(why -> {
            throw new IllegalArgumentException(why);
        });
        return shown(read);
    }

    @Override
    public Pickers.Session openPicker(Object phone, String bot, String param, Page page, Consumer<ToPhone> told) {
        Path folder = folder(bot);
        PhoneParameter asked = shown(read(folder)).stream().filter(each -> each.key().toString().equals(param))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(NO_SUCH));
        if (asked.control() != PhoneParameter.Control.PICKER) {
            throw new IllegalArgumentException(asked.name() + " has no editor this computer can show a phone.");
        }
        return pickers.open(phone, folder, asked.key(), page, told);
    }

    @Override
    public void pickerDone(Object phone) {
        pickers.done(phone);
    }

    private SharedGroups.Bot read(Path dir) {
        try {
            return SharedGroups.top(dir, libraries);
        } catch (IOException | RuntimeException | LinkageError e) {
            throw new IllegalArgumentException(dir.getFileName() + " could not be read: " + e.getMessage(), e);
        }
    }

    @Override
    public String start(String bot) {
        return starts.apply(folder(bot));
    }
}
