// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.values;

import com.botmaker.bot.params.ParamKey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The folder a group's facts are kept in (spec {@code 2026-12-04-params-variants-design.md} § Facts): a hash of the
 * starting values of the parameters the group is keyed by ({@code @Param.KeyedBy}), so a fact read with one account is
 * kept apart from another's and no value, a secret's reference included, is ever in a path.
 */
public final class FactKey {

    /** The key of a run with no value its group is keyed by. */
    public static final String DEFAULT = "default";

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{16}");

    private FactKey() {}

    /**
     * The key of {@code values}, each keyed-by parameter's starting Java by its id: {@link #DEFAULT} when there is none,
     * else the first 16 hex digits of the SHA-256 of each id and value, in id order.
     */
    public static String of(Map<ParamKey, String> values) {
        if (values.isEmpty()) return DEFAULT;
        Map<String, String> byId = new TreeMap<>();
        values.forEach((key, java) -> byId.put(key.text(), java));
        StringBuilder text = new StringBuilder();
        byId.forEach((key, java) -> text.append(key).append('=').append(java).append('\n'));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether {@code key} is one {@link #of} gives: a folder name holding no value. */
    public static boolean valid(String key) {
        return DEFAULT.equals(key) || (key != null && HASH.matcher(key).matches());
    }
}
