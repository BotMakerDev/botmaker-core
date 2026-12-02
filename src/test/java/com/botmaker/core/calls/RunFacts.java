// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.params.Param;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A plugin's group annotation marking values a run writes, as the SDK's {@code @Facts} is, for {@link ParamLinksTest}. */
@Param.WrittenByRun
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RunFacts {}
