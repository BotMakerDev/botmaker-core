// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The folder a group's facts are kept in (spec {@code 2026-12-04-params-variants-design.md} § Facts): a hash of the
 * starting values of the parameters the group is keyed by ({@code @Param.KeyedBy}), so a fact read with one account is
 * kept apart from another's and no value, a secret's reference included, is ever in a path. Built only by {@link #of}
 * or {@link #DEFAULT}.
 *
 * @param folderName the folder's name: {@code default}, or 16 hex digits
 */
public record FactKey(String folderName) {

    /** The key of a run with no value its group is keyed by. */
    public static final FactKey DEFAULT = new FactKey("default");

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{16}");

    /** Keys first by owner, then by id: the order the hash reads them in. */
    private static final Comparator<ParamKey> ORDER = Comparator.comparing(ParamKey::owner).thenComparing(ParamKey::id);

    public FactKey {
        if (!"default".equals(folderName) && (folderName == null || !HASH.matcher(folderName).matches())) {
            throw new IllegalArgumentException("not a facts key: " + folderName);
        }
    }

    /**
     * The key of {@code values}, each keyed-by parameter's starting Java by its id: {@link #DEFAULT} when there is none,
     * else the first 16 hex digits of the SHA-256 of each id and value, in id order.
     */
    public static FactKey of(Map<ParamKey, String> values) {
        if (values.isEmpty()) return DEFAULT;
        Map<ParamKey, String> ordered = new TreeMap<>(ORDER);
        ordered.putAll(values);
        StringBuilder hashed = new StringBuilder();
        ordered.forEach((key, java) -> hashed.append(key.owner().groupId()).append(':').append(key.owner().artifactId())
                .append('#').append(key.id()).append('=').append(java).append('\n'));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(hashed.toString().getBytes(StandardCharsets.UTF_8));
            return new FactKey(HexFormat.of().formatHex(hash, 0, 8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
