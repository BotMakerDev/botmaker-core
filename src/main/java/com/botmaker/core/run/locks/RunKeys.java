// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A run's keys (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact scopes): for each key type
 * of the bot's (a type implementing bot-api's {@code Key}) that one of its parameters returns, the run's value of it,
 * hashed. What fills a lock's key parts ({@link ScopeKey#filled}) and joins the run's scope.
 *
 * @param values each key type's binary name to its value's hash, in the bot's order
 */
public record RunKeys(Map<String, String> values) {

    /** A run of no key. */
    public static final RunKeys NONE = new RunKeys(Map.of());

    public RunKeys {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /**
     * The keys of a run whose parameters of each key type are written {@code written}: type to the value as the
     * grammar writes it one way. A value's hash is the host's only record of it, so an email in a key reaches no file
     * and no refusal.
     */
    public static RunKeys of(Map<String, String> written) {
        Map<String, String> hashed = new LinkedHashMap<>();
        written.forEach((type, value) -> hashed.put(type, hash(type, value)));
        return new RunKeys(hashed);
    }

    /** The run's value of {@code typeName}, hashed; empty when no parameter of the bot is of that type. */
    public Optional<String> of(String typeName) {
        return Optional.ofNullable(values.get(typeName));
    }

    /** Each key as a scope's part. */
    public List<ScopeKey.Part> parts() {
        return values.entrySet().stream().map(each -> ScopeKey.Part.key(each.getKey(), each.getValue())).toList();
    }

    private static String hash(String type, String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((type + "\n" + value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("No SHA-256 in this JVM", e);
        }
    }
}
