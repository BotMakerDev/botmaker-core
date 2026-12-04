// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import com.botmaker.bot.params.Param;

import java.util.List;

/** A parameter group {@link ParamAdviceTest} instruments: each body is the declaration's default. */
@Param
public class ParamGroupFixture {

    public static int battles() {
        return 5;
    }

    public String account() {
        return "default";
    }

    public static long gold() {
        return 1L;
    }

    public static List<String> names() {
        return List.of("a");
    }

    public static void notAParameter(int argument) {}

    /** Not a group: no {@code @Param}. */
    public static class Plain {
        public static int battles() {
            return 5;
        }
    }
}
