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
import dev.jstech.core.text.Text;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.debug.DebugHook;
import org.squiddev.cobalt.debug.DebugState;
import org.squiddev.cobalt.function.RegisteredFunction;

/** One Lua chunk, resumed only within the instruction share the machine gave it. */
final class LuaProcess implements ILanguageProcess {

    private static final String SAVED_STATE = "luaState";
    private static final String SAVED_SPENT = "luaSpent";
    private static final String SAVED_MESSAGE = "luaMessage";
    private static final long BASE_MEMORY_ESTIMATE = 96L * 1024;
    private static final int MAX_PRINT_CHARACTERS = 2_048;
    private static final String RESTORE_MESSAGE = "Lua stopped when the world was saved: its suspended VM state "
            + "cannot be restored safely. Start the script again to continue.";

    private final String source;
    private final IMachineView machine;
    private final long memoryEstimate;
    private LuaState lua;
    private LuaThread thread;
    private State state = State.RUNNING;
    private Text message = Text.EMPTY;
    private long spent;
    private int sliceBudget;
    private int sliceUsed;

    LuaProcess(final String source, final IMachineView machine, final List<String> arguments) {
        this(source, machine, arguments, true);
    }

    private LuaProcess(final String source, final IMachineView machine, final List<String> arguments,
                       final boolean initialize) {
        this.source = source == null ? "" : source;
        this.machine = machine;
        this.memoryEstimate = estimateMemory(this.source, arguments);
        if (!initialize) {
            return;
        }
        if (this.source.length() > LuaLanguage.MAX_SOURCE_CHARACTERS) {
            halt("Lua source exceeds the 65,536-character limit.");
            return;
        }
        if (this.memoryEstimate > Math.max(0L, machine.memoryQuota())) {
            halt("The machine has too little memory for the Lua runtime and this source file.");
            return;
        }

        try {
            this.lua = new LuaState();
            installEnvironment(this.lua, arguments);
            final var chunk = LoadState.load(this.lua,
                    new ByteArrayInputStream(this.source.getBytes(StandardCharsets.UTF_8)), "=program.lua",
                    this.lua.globals());
            this.thread = new LuaThread(this.lua, chunk);
            this.thread.getDebugState().setHook(new BudgetHook(), false, false, false, 1);
        } catch (final CompileException | LuaError exception) {
            halt("Lua could not start: " + safeMessage(exception));
        } catch (final RuntimeException exception) {
            halt("Lua runtime could not start: " + safeMessage(exception));
        }
    }

    private static long estimateMemory(final String source, final List<String> arguments) {
        long bytes = BASE_MEMORY_ESTIMATE + (long) source.length() * 4;
        for (final String argument : arguments) {
            if (argument != null) {
                bytes = saturatingAdd(bytes, (long) argument.length() * 2);
            }
        }
        return bytes;
    }

    private void installEnvironment(final LuaState state, final List<String> arguments) {
        // Base language functions only. Dynamic loading and file access have no place in a machine script sandbox.
        org.squiddev.cobalt.lib.BaseLib.add(state);
        final LuaTable globals = state.globals();
        for (final String unavailable : List.of("load", "loadstring", "loadfile", "dofile", "require", "io", "os",
                "package", "debug", "collectgarbage", "unpack")) {
            globals.rawset(unavailable, Constants.NIL);
        }
        globals.rawset("print", RegisteredFunction.ofV("print", this::print).create());

        final LuaTable computer = new LuaTable();
        computer.rawset("tick", RegisteredFunction.of("tick", ignored ->
                ValueFactory.valueOf((double) this.machine.tick())).create());
        computer.rawset("day", RegisteredFunction.of("day", ignored ->
                ValueFactory.valueOf((double) this.machine.day())).create());
        computer.rawset("day_time", RegisteredFunction.of("day_time", ignored ->
                ValueFactory.valueOf((double) this.machine.dayTime())).create());
        computer.rawset("memory_limit", RegisteredFunction.of("memory_limit", ignored ->
                ValueFactory.valueOf((double) this.machine.memoryQuota())).create());
        globals.rawset("computer", computer);

        final LuaTable arg = new LuaTable(0, arguments.size() + 1);
        arg.rawset(0, ValueFactory.valueOf("program.lua"));
        for (int i = 0; i < arguments.size(); i++) {
            arg.rawset(i + 1, ValueFactory.valueOf(arguments.get(i)));
        }
        globals.rawset("arg", arg);
    }

    private Varargs print(final LuaState state, final Varargs arguments) {
        final StringBuilder line = new StringBuilder();
        boolean clipped = false;
        for (int i = 1; i <= arguments.count(); i++) {
            if (i > 1) {
                clipped = !appendCapped(line, "\t");
                if (clipped) {
                    break;
                }
            }
            final String value = arguments.arg(i).toString();
            if (!appendCapped(line, value)) {
                clipped = true;
                break;
            }
        }
        if (clipped) {
            trimTo(line, MAX_PRINT_CHARACTERS - 3);
            line.append("...");
        }
        this.machine.print(line.toString());
        return Constants.NONE;
    }

    private static boolean appendCapped(final StringBuilder target, final String value) {
        final int available = MAX_PRINT_CHARACTERS - target.length();
        if (value.length() <= available) {
            target.append(value);
            return true;
        }
        if (available > 0) {
            target.append(value, 0, available);
        }
        return false;
    }

    private static void trimTo(final StringBuilder text, final int maximum) {
        if (text.length() > maximum) {
            text.setLength(Math.max(0, maximum));
        }
    }

    @Override
    public int step(final int budget) {
        if (this.state != State.RUNNING || this.thread == null || budget <= 0) {
            return 0;
        }
        this.sliceBudget = budget;
        this.sliceUsed = 0;
        try {
            LuaThread.run(this.thread, Constants.NONE);
            if (this.thread.getStatus() == LuaThread.Status.DEAD) {
                this.state = State.FINISHED;
                this.thread = null;
                this.lua = null;
            }
        } catch (final LuaError exception) {
            halt("Lua error: " + safeMessage(exception));
        } catch (final RuntimeException exception) {
            halt("Lua runtime error: " + safeMessage(exception));
        }
        this.spent = saturatingAdd(this.spent, this.sliceUsed);
        return this.sliceUsed;
    }

    private final class BudgetHook implements DebugHook {
        @Override
        public void onCount(final LuaState state, final DebugState debug, final DebugFrame frame)
                throws LuaError, org.squiddev.cobalt.UnwindThrowable {
            if (sliceUsed >= sliceBudget) {
                // The count hook runs before the next bytecode instruction. When resumed, charge that instruction
                // to the new slice after the yield returns from this same hook frame.
                LuaThread.yield(state, Constants.NONE);
            }
            sliceUsed++;
        }
    }

    private void halt(final String reason) {
        this.state = State.HALTED;
        this.message = Text.literal(reason);
        this.thread = null;
        this.lua = null;
    }

    private static String safeMessage(final Throwable exception) {
        final String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private static long saturatingAdd(final long first, final long second) {
        if (second > 0 && first > Long.MAX_VALUE - second) {
            return Long.MAX_VALUE;
        }
        return first + second;
    }

    static LuaProcess restore(final String binary, final CompoundTag saved, final IMachineView machine) {
        final LuaProcess process = new LuaProcess(binary, machine, List.of(), false);
        process.spent = saved.contains(SAVED_SPENT, Tag.TAG_LONG) ? saved.getLong(SAVED_SPENT) : 0L;
        final String savedState = saved.getString(SAVED_STATE);
        if ("HALTED".equals(savedState)) {
            process.state = State.HALTED;
            process.message = Text.literal(saved.getString(SAVED_MESSAGE));
        } else if ("FINISHED".equals(savedState)) {
            process.state = State.FINISHED;
            process.message = Text.EMPTY;
        } else {
            // Never replay a partially executed script: a repeated print or future host operation would be observable.
            process.state = State.HALTED;
            process.message = Text.literal(RESTORE_MESSAGE);
        }
        return process;
    }

    @Override
    public State state() {
        return this.state;
    }

    @Override
    public Text message() {
        return this.message;
    }

    @Override
    public long spent() {
        return this.spent;
    }

    @Override
    public long heldBytes() {
        return this.thread == null ? 0L : this.memoryEstimate;
    }

    @Override
    public boolean isService() {
        return false;
    }

    @Override
    public void onTick() {
    }

    @Override
    public void onStop(final int budget) {
        if (this.state == State.RUNNING) {
            halt("Stopped by the machine.");
        }
    }

    @Override
    public void save(final CompoundTag tag) {
        tag.putString(SAVED_STATE, this.state.name());
        tag.putLong(SAVED_SPENT, this.spent);
        tag.putString(SAVED_MESSAGE, this.message.english());
    }
}
