/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Copyright (C) 2026 jvpts11
 * Adapted by xuecocrkn-tech for J's Utilities.
 */
package com.xuecocrkn.jsutilities.lua;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.jstech.computers.api.language.ILanguageProcess;
import dev.jstech.computers.api.language.IMachineView;
import dev.jstech.computers.api.language.IProgrammingLanguage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class LuaLanguageTest {

    @Test
    void compilesLuaAndReportsInvalidSyntax() {
        final String source = "local answer = 42\nprint(answer)";
        final IProgrammingLanguage.CompileResult valid = LuaLanguage.LUA.compile(List.of(
                new IProgrammingLanguage.SourceText("main.lua", source)));
        final IProgrammingLanguage.CompileResult invalid = LuaLanguage.LUA.compile(List.of(
                new IProgrammingLanguage.SourceText("broken.lua", "function (")));

        assertTrue(valid.ok());
        assertEquals(source, valid.binary());
        assertFalse(invalid.ok());
        assertEquals("broken.lua", invalid.complaints().getFirst().file());
        assertEquals("LUA001", invalid.complaints().getFirst().code());
    }

    @Test
    void tokenizesKeywordsNumbersStringsAndComments() {
        final List<IProgrammingLanguage.Token> tokens = LuaLanguage.LUA.tokenize(
                "local answer = 42 -- note\nprint('ready')");

        assertTrue(tokens.stream().anyMatch(token -> token.kind() == IProgrammingLanguage.Kind.KEYWORD));
        assertTrue(tokens.stream().anyMatch(token -> token.kind() == IProgrammingLanguage.Kind.NUMBER));
        assertTrue(tokens.stream().anyMatch(token -> token.kind() == IProgrammingLanguage.Kind.COMMENT));
        assertTrue(tokens.stream().anyMatch(token -> token.kind() == IProgrammingLanguage.Kind.TEXT
                && token.line() == 2));
    }

    @Test
    void executesInMachineViewAndYieldsAtItsBudget() {
        final MachineView machine = new MachineView();
        final ILanguageProcess process = LuaLanguage.LUA.start(
                "print(io == nil, os == nil, package == nil, debug == nil, load == nil, computer.tick() == 42)",
                machine, List.of());
        assertNotNull(process);
        process.step(1_000);
        assertEquals(ILanguageProcess.State.FINISHED, process.state());
        assertEquals(List.of("true\ttrue\ttrue\ttrue\ttrue\ttrue"), machine.output);

        final ILanguageProcess loop = LuaLanguage.LUA.start("while true do end", machine, List.of());
        assertNotNull(loop);
        assertEquals(73, loop.step(73));
        assertEquals(ILanguageProcess.State.RUNNING, loop.state());
        assertEquals(73, loop.spent());
    }

    private static final class MachineView implements IMachineView {
        private final List<String> output = new ArrayList<>();

        @Override
        public long tick() {
            return 42;
        }

        @Override
        public long dayTime() {
            return 1_200;
        }

        @Override
        public long day() {
            return 2;
        }

        @Override
        public void print(final String line) {
            this.output.add(line);
        }

        @Override
        public long memoryQuota() {
            return 1_048_576;
        }
    }
}
