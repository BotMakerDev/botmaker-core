// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * A plugin's {@code Scope} as the host keeps it ({@link ContractLocks#scope}) (spec
 * {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact scopes): each part's axis by its enum's binary
 * name and its constant's name, and the value dealt; or a key type of the bot's, by its binary name under
 * {@link #KEY}, and the run's value of it, hashed ({@link RunKeys}). Written into the registry of live runs, so every
 * process of this user, and a run's agent, compare one scope by these alone, never by a class another loader made.
 * The host names no axis.
 *
 * @param parts sorted by axis, so two scopes of the same parts in another order are one
 */
public record ScopeKey(List<Part> parts) {

    /** The {@link Part#axisType} of a key part: its {@link Part#axis} is the key type's binary name. */
    public static final String KEY = "key";

    private static final Comparator<Part> BY_AXIS = Comparator.comparing(Part::axisType).thenComparing(Part::axis);

    /** No part. */
    public static final ScopeKey NONE = new ScopeKey(List.of());

    /**
     * One part.
     *
     * @param axisType the binary name of the enum the axis is a constant of, or {@link #KEY}
     * @param axis     the constant's name, or the key type's binary name
     * @param value    the plugin's id of what it dealt on the axis, or the run's key value hashed; {@code ""} for a key
     *                 part still to be filled from the run
     */
    public record Part(String axisType, String axis, String value) {

        public Part {
            Objects.requireNonNull(axisType, "axisType");
            Objects.requireNonNull(axis, "axis");
            Objects.requireNonNull(value, "value");
        }

        /** The run's value of the key type {@code typeName}, {@code ""} while it is to be filled. */
        public static Part key(String typeName, String value) {
            return new Part(KEY, typeName, value);
        }

        /** Whether it is a key part whose value is still the run's to give. */
        boolean unfilled() {
            return KEY.equals(axisType) && value.isEmpty();
        }

        /** In words: {@code ACCOUNT=a7}, a key by its type's simple name and the start of its hash. */
        String words() {
            if (!KEY.equals(axisType)) return axis + "=" + value;
            String simple = axis.substring(axis.lastIndexOf('.') + 1).replace('$', '.');
            return simple + "=" + (value.length() > 6 ? value.substring(0, 6) : value);
        }
    }

    public ScopeKey {
        parts = parts == null ? List.of() : parts.stream().sorted(BY_AXIS).toList();
        for (int i = 1; i < parts.size(); i++) {
            if (BY_AXIS.compare(parts.get(i - 1), parts.get(i)) == 0) {
                throw new IllegalArgumentException("Two parts on " + parts.get(i).axis() + " in one scope.");
            }
        }
    }

    /** Whether it has no part. */
    public boolean isEmpty() {
        return parts.isEmpty();
    }

    /**
     * This scope with each key part still to be filled given the run's value from {@code keys}; empty when the run has
     * no value of one of them.
     */
    public Optional<ScopeKey> filled(RunKeys keys) {
        List<Part> out = new ArrayList<>();
        for (Part part : parts) {
            if (!part.unfilled()) {
                out.add(part);
                continue;
            }
            Optional<String> value = keys.of(part.axis());
            if (value.isEmpty()) return Optional.empty();
            out.add(Part.key(part.axis(), value.get()));
        }
        return Optional.of(new ScopeKey(out));
    }

    /** This scope with every one of {@code keys}' parts it has no part of the same type for. */
    public ScopeKey with(RunKeys keys) {
        List<Part> out = new ArrayList<>(parts.stream().filter(part -> !part.unfilled()).toList());
        keys.parts().forEach(part -> {
            if (out.stream().noneMatch(had -> KEY.equals(had.axisType()) && had.axis().equals(part.axis()))) {
                out.add(part);
            }
        });
        return new ScopeKey(out);
    }

    /** In words for a refusal: {@code (ACCOUNT=a7, Shapes.Server=3f09c1)}; never a whole type name or a key's value. */
    public String words() {
        return parts.stream().map(Part::words).collect(Collectors.joining(", ", "(", ")"));
    }
}
