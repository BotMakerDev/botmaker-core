// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.Dialogs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.host.PluginCoordinate;

import java.util.List;

/**
 * The plugins' own open windows, which a rebind closes before the outgoing loader does and reopens on the new copies
 * (2026-11-28): a window left open ran its plugin's classes on a closed loader, and its next lazy load failed
 * ({@code NoClassDefFoundError: GoalsView}, 2026-11-24). A client with a screen, Studio, fills it by
 * {@link PluginHost#windows}; the core has none, and {@link #NONE} keeps nothing.
 */
public interface PluginWindows {

    /** No screen, so no window to close. */
    PluginWindows NONE = new PluginWindows() {
        @Override
        public List<Kept> closeAll(PluginSet set) {
            return List.of();
        }

        @Override
        public void later(Runnable task) {
        }
    };

    /**
     * A closed window: the plugin that kept it and what its key answered as it closed ({@link Dialogs#keep}), blank
     * for one that is not reopened.
     */
    record Kept(PluginCoordinate plugin, String key) {}

    /**
     * Closes every window a plugin of {@code set} {@link Dialogs#keep kept}, on the UI thread, asking each one's key
     * first, and answers them; called while the plugins' classes still load. Another bot's set keeps its windows
     * (2026-11-29, phase 0c): its loader stays open.
     */
    List<Kept> closeAll(PluginSet set);

    /** Runs {@code task} on the UI thread, after the caller returns: where {@link StudioPlugin#reopen} is asked. */
    void later(Runnable task);
}
