// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.plugin.api.StudioServices;
import com.botmaker.plugin.api.run.LiveRuns;

/**
 * Live runs that ask a project's plugins with that project's services (2026-12-04): a pool's claiming reads its
 * settings to say what a holder of its value locks. {@code run.claims.RegistryHolds} is one; here so the plugin package
 * names nothing of {@code run}.
 */
public interface ProjectLiveRuns extends LiveRuns {

    /** These live runs, a project's plugins asked with {@code services}. */
    LiveRuns servedBy(StudioServices services);
}
