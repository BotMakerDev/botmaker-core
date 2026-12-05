// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.core.run.locks.ScopeKey;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * The folder name of a scope's facts (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact
 * scopes): an HMAC-SHA256 of the scope's parts under a secret of this PC, so a folder name says nothing of whose facts
 * it holds and cannot be guessed from a world, an account or a server. The secret is {@value #FILE} in the host's
 * configuration folder, outside every git project, made once, readable by its owner only.
 */
public final class ScopeHash {

    /** The secret's file, in the configuration folder. */
    static final String FILE = "scope-hash.key";

    private static final int SECRET_BYTES = 32;
    private static final int NAME_BYTES = 12;

    private final byte[] secret;

    private ScopeHash(byte[] secret) {
        this.secret = secret.clone();
    }

    /**
     * The hash of this PC under {@code configRoot}: its secret read, or made and written when there is none.
     *
     * @throws UncheckedIOException when the secret can be neither read nor written
     */
    public static ScopeHash of(Path configRoot) {
        Path file = configRoot.resolve(FILE);
        try {
            if (!Files.isRegularFile(file)) make(file);
            byte[] read = Files.readAllBytes(file);
            if (read.length < SECRET_BYTES) throw new IOException(file + " is too short to be a secret");
            return new ScopeHash(read);
        } catch (IOException e) {
            throw new UncheckedIOException("The facts' folder names need a secret of this PC: " + e.getMessage(), e);
        }
    }

    /** Writes a new secret, unless another process wrote one first. */
    private static void make(Path file) throws IOException {
        byte[] made = new byte[SECRET_BYTES];
        new SecureRandom().nextBytes(made);
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), FILE, ".tmp");
        try {
            try {
                Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException notPosix) {
                // Windows: the user's own profile folder is the guard.
            }
            Files.write(temp, made);
            try {
                Files.createLink(file, temp);
            } catch (FileAlreadyExistsException raced) {
                // Another process made it first: its secret is the one.
            } catch (UnsupportedOperationException | IOException noLink) {
                if (!Files.exists(file)) Files.move(temp, file);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** {@code scope}'s folder name: 24 hex digits. */
    public String of(ScopeKey scope) {
        StringBuilder text = new StringBuilder();
        for (ScopeKey.Part part : scope.parts()) {
            text.append(part.axisType()).append('\u0000').append(part.axis()).append('\u0000').append(part.value())
                    .append('\n');
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] hash = mac.doFinal(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, NAME_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No HmacSHA256 in this JVM", e);
        }
    }
}
