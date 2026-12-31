/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Copyright (C) 2026 jvpts11
 *
 * Adapted from the Lua runtime in J's Computers for J's Utilities.
 */
package com.xuecocrkn.jsutilities.lua;

import dev.jstech.computers.api.language.ILanguageProcess;
import dev.jstech.computers.api.language.IMachineView;
import dev.jstech.computers.api.language.IProgrammingLanguage;
import dev.jstech.core.text.Text;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;

/** Lua 5.2 source, interpreted by Cobalt on the machine's instruction budget. */
public final class LuaLanguage implements IProgrammingLanguage {

    public static final LuaLanguage LUA = new LuaLanguage();
    static final int MAX_SOURCE_CHARACTERS = 65_536;

    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("jsc", "lua");
    private static final Set<String> KEYWORDS = Set.of("and", "break", "do", "else", "elseif", "end", "false",
            "for", "function", "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then",
            "true", "until", "while");
    private static final Pattern NUMBER = Pattern.compile(
            "(?:0[xX][0-9a-fA-F]+(?:\\.[0-9a-fA-F]*)?(?:[pP][+-]?[0-9]+)?|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)");
    private static final Pattern ERROR_LINE = Pattern.compile(":(\\d+):");

    private LuaLanguage() {
    }

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Lua";
    }

    @Override
    public Set<String> sourceExtensions() {
        return Set.of("lua");
    }

    @Override
    public Set<String> binaryExtensions() {
        // Lua source is compiled for syntax checking and remains the runnable representation.
        return Set.of("lua");
    }

    @Override
    public CompileResult compile(final List<SourceText> sources) {
        if (sources == null || sources.isEmpty()) {
            return failed("<input>", "No Lua source was supplied.", 1);
        }
        if (sources.size() != 1) {
            final SourceText extra = sources.get(1);
            return failed(extra.name(), "A Lua program must be built from one source file.", 1);
        }

        final SourceText source = sources.getFirst();
        final String text = source.text() == null ? "" : source.text();
        if (text.length() > MAX_SOURCE_CHARACTERS) {
            return failed(source.name(), "Lua source exceeds the 65,536-character limit.", 1);
        }

        final String runnable = text.isBlank() ? "-- empty Lua chunk\n" : text;
        final LuaState state = new LuaState();
        try {
            LoadState.load(state, new ByteArrayInputStream(runnable.getBytes(StandardCharsets.UTF_8)), source.name(),
                    state.globals());
            return CompileResult.of(runnable);
        } catch (final CompileException exception) {
            return failed(source.name(), exception.getMessage(), lineOf(exception.getMessage()));
        } catch (final LuaError exception) {
            return failed(source.name(), exception.getMessage(), lineOf(exception.getMessage()));
        }
    }

    private static CompileResult failed(final String file, @Nullable final String message, final int line) {
        return CompileResult.failed(List.of(new Complaint(file, line, 1, "LUA001",
                Text.literal(message == null || message.isBlank() ? "Lua could not read this source." : message))));
    }

    private static int lineOf(@Nullable final String message) {
        if (message == null) {
            return 1;
        }
        final Matcher matcher = ERROR_LINE.matcher(message);
        int line = 1;
        while (matcher.find()) {
            try {
                line = Integer.parseInt(matcher.group(1));
            } catch (final NumberFormatException ignored) {
                return 1;
            }
        }
        return Math.max(1, line);
    }

    @Override
    public List<Token> tokenize(final String text) {
        final String source = text == null ? "" : text;
        final List<Token> tokens = new ArrayList<>();
        int index = 0;
        int line = 1;
        int column = 1;
        while (index < source.length()) {
            final char current = source.charAt(index);
            if (Character.isWhitespace(current)) {
                if (current == '\n') {
                    line++;
                    column = 1;
                } else {
                    column++;
                }
                index++;
                continue;
            }

            final int start = index;
            final int startLine = line;
            final int startColumn = column;
            final Kind kind;
            if (current == '-' && index + 1 < source.length() && source.charAt(index + 1) == '-') {
                final int longEnd = longBracketEnd(source, index + 2);
                if (longEnd >= 0) {
                    index = longEnd;
                } else {
                    while (index < source.length() && source.charAt(index) != '\n') {
                        index++;
                    }
                }
                kind = Kind.COMMENT;
            } else if (current == '\'' || current == '"') {
                final char quote = current;
                index++;
                while (index < source.length()) {
                    final char next = source.charAt(index++);
                    if (next == '\\' && index < source.length()) {
                        index++;
                    } else if (next == quote || next == '\n') {
                        break;
                    }
                }
                kind = Kind.TEXT;
            } else if (current == '[' && longBracketEnd(source, index) >= 0) {
                index = longBracketEnd(source, index);
                kind = Kind.TEXT;
            } else if (isIdentifierStart(current)) {
                index++;
                while (index < source.length() && isIdentifierPart(source.charAt(index))) {
                    index++;
                }
                kind = KEYWORDS.contains(source.substring(start, index)) ? Kind.KEYWORD : Kind.NAME;
            } else if (Character.isDigit(current) || current == '.' && index + 1 < source.length()
                    && Character.isDigit(source.charAt(index + 1))) {
                final Matcher matcher = NUMBER.matcher(source);
                matcher.region(index, source.length());
                if (matcher.lookingAt()) {
                    index = matcher.end();
                } else {
                    index++;
                }
                kind = Kind.NUMBER;
            } else {
                index += symbolLength(source, index);
                kind = Kind.SYMBOL;
            }

            tokens.add(new Token(startLine, startColumn, index - start, kind));
            for (int cursor = start; cursor < index; cursor++) {
                // Advance source coordinates for the token, including a long string or comment spanning lines.
                final char consumed = source.charAt(cursor);
                if (consumed == '\n') {
                    line++;
                    column = 1;
                } else {
                    column++;
                }
            }
        }
        return List.copyOf(tokens);
    }

    private static boolean isIdentifierStart(final char value) {
        return value == '_' || Character.isLetter(value);
    }

    private static boolean isIdentifierPart(final char value) {
        return value == '_' || Character.isLetterOrDigit(value);
    }

    /** The index just after a Lua long-bracket string, or -1 when {@code start} is not an opener. */
    private static int longBracketEnd(final String source, final int start) {
        if (start >= source.length() || source.charAt(start) != '[') {
            return -1;
        }
        int cursor = start + 1;
        while (cursor < source.length() && source.charAt(cursor) == '=') {
            cursor++;
        }
        if (cursor >= source.length() || source.charAt(cursor) != '[') {
            return -1;
        }
        final String close = "]" + "=".repeat(cursor - start - 1) + "]";
        final int end = source.indexOf(close, cursor + 1);
        return end < 0 ? source.length() : end + close.length();
    }

    private static int symbolLength(final String source, final int index) {
        if (source.startsWith("...", index)) {
            return 3;
        }
        for (final String symbol : List.of("==", "~=", "<=", ">=", "..", "//", "<<", ">>", "::")) {
            if (source.startsWith(symbol, index)) {
                return 2;
            }
        }
        return 1;
    }

    @Override
    public ILanguageProcess start(final String binary, final IMachineView machine, final List<String> arguments) {
        if (binary == null || machine == null || binary.length() > MAX_SOURCE_CHARACTERS) {
            return null;
        }
        return new LuaProcess(binary, machine, arguments == null ? List.of() : arguments);
    }

    @Override
    public int stateVersion() {
        return 1;
    }

    @Override
    public ILanguageProcess restore(final String binary, final CompoundTag saved, final int version,
                                    final IMachineView machine) {
        if (version != stateVersion() || binary == null || machine == null) {
            return null;
        }
        return LuaProcess.restore(binary, saved, machine);
    }
}
