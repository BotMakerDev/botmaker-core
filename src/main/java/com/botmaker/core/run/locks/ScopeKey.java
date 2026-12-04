// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.locks;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * A plugin's {@code Scope} as the host keeps it ({@link ContractLocks#scope}) (spec
 * {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact scopes): each part's axis by its enum's binary
 * name and its constant's name, and the value dealt. Written into the registry of live runs, so every process of this
 * user, and a run's agent, compare one scope by these alone, never by a class another loader made. The host names no
 * axis.
 *
 * @param parts sorted by axis, so two scopes of the same parts in another order are one
 */
public record ScopeKey(List<Part> parts) {

    private static final Comparator<Part> BY_AXIS = Comparator.comparing(Part::axisType).thenComparing(Part::axis);

    /** No part. */
    public static final ScopeKey NONE = new ScopeKey(List.of());

    /**
     * One part.
     *
     * @param axisType the binary name of the enum the axis is a constant of
     * @param axis     the constant's name
     * @param value    the plugin's id of what it dealt on the axis
     */
    public record Part(String axisType, String axis, String value) {

        public Part {
            Objects.requireNonNull(axisType, "axisType");
            Objects.requireNonNull(axis, "axis");
            Objects.requireNonNull(value, "value");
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

    /** In words for a refusal: {@code (ACCOUNT=a7, SERVER=eu-3)}; never a type name. */
    public String words() {
        return parts.stream().map(part -> part.axis() + "=" + part.value()).collect(Collectors.joining(", ", "(", ")"));
    }
}
