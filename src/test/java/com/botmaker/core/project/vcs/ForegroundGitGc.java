// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.vcs;

import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.util.SystemReader;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Has JGit collect garbage in the calling thread for every test. By default a push or a merge starts it on a thread of
 * its own, which holds {@code .git/gc.log.lock} for a moment after the call returned, so JUnit could not delete a
 * test's temporary folder. Set in memory over the user's git config, which every repository inherits and nothing
 * saves. Found by JUnit through {@code META-INF/services}, which the pom's surefire turns on.
 */
public final class ForegroundGitGc implements BeforeAllCallback {

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        StoredConfig user = SystemReader.getInstance().getUserConfig();
        user.setBoolean(ConfigConstants.CONFIG_GC_SECTION, null, ConfigConstants.CONFIG_KEY_AUTODETACH, false);
    }
}
