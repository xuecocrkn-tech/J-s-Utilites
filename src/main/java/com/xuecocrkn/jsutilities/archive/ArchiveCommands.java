package com.xuecocrkn.jsutilities.archive;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.xuecocrkn.jsutilities.JsUtilities;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@EventBusSubscriber(modid = JsUtilities.MOD_ID)
public final class ArchiveCommands {
    private ArchiveCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("archive")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("help").executes(context -> help(context.getSource())))
                .then(Commands.literal("pack")
                        .then(Commands.literal("zip")
                                .then(Commands.argument("source", StringArgumentType.string())
                                        .suggests(ArchiveCommands::suggestPaths)
                                        .then(Commands.argument("target", StringArgumentType.string())
                                                .suggests(ArchiveCommands::suggestPaths)
                                                .executes(context -> pack(context.getSource(),
                                                        StringArgumentType.getString(context, "source"),
                                                        StringArgumentType.getString(context, "target"), ""))
                                                .then(Commands.argument("options", StringArgumentType.greedyString())
                                                        .executes(context -> pack(context.getSource(),
                                                                StringArgumentType.getString(context, "source"),
                                                                StringArgumentType.getString(context, "target"),
                                                                StringArgumentType.getString(context, "options"))))))))
                .then(Commands.literal("unpack")
                        .then(Commands.argument("archive", StringArgumentType.string())
                                .suggests(ArchiveCommands::suggestPaths)
                                .executes(context -> unpack(context.getSource(),
                                        StringArgumentType.getString(context, "archive"), ""))
                                .then(Commands.argument("options", StringArgumentType.greedyString())
                                        .executes(context -> unpack(context.getSource(),
                                                StringArgumentType.getString(context, "archive"),
                                                StringArgumentType.getString(context, "options"))))))
                .then(Commands.literal("list")
                        .then(Commands.argument("archive", StringArgumentType.string())
                                .suggests(ArchiveCommands::suggestPaths)
                                .executes(context -> list(context.getSource(),
                                        StringArgumentType.getString(context, "archive"), ""))
                                .then(Commands.argument("options", StringArgumentType.greedyString())
                                        .executes(context -> list(context.getSource(),
                                                StringArgumentType.getString(context, "archive"),
                                                StringArgumentType.getString(context, "options"))))))
                .then(Commands.literal("test")
                        .then(Commands.argument("archive", StringArgumentType.string())
                                .suggests(ArchiveCommands::suggestPaths)
                                .executes(context -> test(context.getSource(),
                                        StringArgumentType.getString(context, "archive"), ""))
                                .then(Commands.argument("options", StringArgumentType.greedyString())
                                        .executes(context -> test(context.getSource(),
                                                StringArgumentType.getString(context, "archive"),
                                                StringArgumentType.getString(context, "options"))))))
                .then(Commands.literal("cancel")
                        .then(Commands.argument("job", LongArgumentType.longArg(1))
                                .executes(context -> {
                                    long id = LongArgumentType.getLong(context, "job");
                                    if (ArchiveJobs.cancel(id)) {
                                        context.getSource().sendSuccess(() -> Component.literal("Cancellation requested for archive job #" + id + "."), false);
                                        return 1;
                                    }
                                    context.getSource().sendFailure(Component.literal("No active archive job with ID " + id + "."));
                                    return 0;
                                })))
                .executes(context -> help(context.getSource())));
    }

    private static int help(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("J's Utilities archive commands (paths are relative to <world>/data/jsutilities/archives):\n"
                + "/archive pack zip <source> <target.zip> [--password <pw>] [--level 0-9]\n"
                + "/archive unpack <archive.zip|archive.rar> [target] [--password <pw>]\n"
                + "/archive list <archive.zip|archive.rar> [--password <pw>]\n"
                + "/archive test <archive.zip|archive.rar> [--password <pw>]\n"
                + "/archive cancel <job-id>\n"
                + "RAR is extraction/list/test only; RAR creation is not provided."), false);
        return 1;
    }

    private static int pack(CommandSourceStack source, String sourceName, String targetName, String rawOptions) {
        try {
            Options options = parseOptions(rawOptions, false);
            if (options.target() != null) {
                throw new IllegalArgumentException("Unexpected target option.");
            }
            int level = options.level() == null ? 6 : options.level();
            if (level < 0 || level > 9) {
                throw new IllegalArgumentException("Compression level must be between 0 and 9.");
            }
            char[] password = options.password() == null ? null : options.password().toCharArray();
            ArchiveJobs.submit(source, "ZIP pack", progress -> {
                Path root = root(source);
                Path result = ArchiveService.packZip(root, sourceName, targetName, password, level, progress);
                return "created " + root.relativize(result) + ".";
            });
            return 1;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    private static int unpack(CommandSourceStack source, String archiveName, String rawOptions) {
        try {
            Options options = parseOptions(rawOptions, true);
            char[] password = options.password() == null ? null : options.password().toCharArray();
            ArchiveJobs.submit(source, "archive extract", progress -> {
                Path root = root(source);
                Path destination = ArchiveService.unpack(root, archiveName, options.target(), password,
                        ArchiveService.Limits.configured(), progress);
                return "extracted to " + root.relativize(destination) + ".";
            });
            return 1;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    private static int list(CommandSourceStack source, String archiveName, String rawOptions) {
        try {
            Options options = parseOptions(rawOptions, false);
            if (options.level() != null || options.target() != null) {
                throw new IllegalArgumentException("Only --password is valid for list.");
            }
            char[] password = options.password() == null ? null : options.password().toCharArray();
            ArchiveJobs.submit(source, "archive list", progress -> {
                List<ArchiveService.ListedEntry> entries = ArchiveService.list(root(source), archiveName, password,
                        ArchiveService.Limits.configured());
                String details = entries.stream().limit(100)
                        .map(entry -> (entry.directory() ? "[dir] " : "") + entry.name() + " (" + entry.uncompressedBytes() + " bytes)")
                        .collect(Collectors.joining("\n"));
                if (entries.size() > 100) {
                    details += "\n... and " + (entries.size() - 100) + " more entries.";
                }
                return "" + entries.size() + " entries" + (details.isEmpty() ? "." : ":\n" + details);
            });
            return 1;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    private static int test(CommandSourceStack source, String archiveName, String rawOptions) {
        try {
            Options options = parseOptions(rawOptions, false);
            if (options.level() != null || options.target() != null) {
                throw new IllegalArgumentException("Only --password is valid for test.");
            }
            char[] password = options.password() == null ? null : options.password().toCharArray();
            ArchiveJobs.submit(source, "archive test", progress -> {
                ArchiveService.test(root(source), archiveName, password, ArchiveService.Limits.configured(), progress);
                return "archive verification completed successfully.";
            });
            return 1;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    private static Path root(CommandSourceStack source) throws IOException {
        ServerLevel level = source.getLevel();
        return ArchiveService.archiveRoot(level.getServer().getWorldPath(LevelResource.ROOT));
    }

    private static CompletableFuture<Suggestions> suggestPaths(CommandContext<CommandSourceStack> context,
                                                                 SuggestionsBuilder builder) {
        try {
            Path root = root(context.getSource());
            String remaining = builder.getRemaining().replace('\\', '/');
            int separator = remaining.lastIndexOf('/');
            String parent = separator < 0 ? "" : remaining.substring(0, separator);
            String prefix = parent.isEmpty() ? "" : parent + "/";
            Path directory = parent.isEmpty() ? root : ArchiveService.resolveUserPath(root, parent);
            if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return SharedSuggestionProvider.suggest(List.of(), builder);
            }
            List<String> names;
            try (var stream = Files.list(directory)) {
                names = stream.filter(path -> !Files.isSymbolicLink(path))
                        .sorted()
                        .limit(256)
                        .map(path -> prefix + path.getFileName()
                                + (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? "/" : ""))
                        .toList();
            }
            return SharedSuggestionProvider.suggest(names, builder);
        } catch (IOException | RuntimeException e) {
            return SharedSuggestionProvider.suggest(List.of(), builder);
        }
    }

    private record Options(String password, Integer level, String target) {
    }

    private static Options parseOptions(String raw, boolean allowTarget) {
        List<String> tokens = tokenize(raw == null ? "" : raw);
        String target = null;
        int index = 0;
        if (allowTarget && !tokens.isEmpty() && !tokens.get(0).startsWith("--")) {
            target = tokens.get(0);
            index = 1;
        }
        String password = null;
        Integer level = null;
        while (index < tokens.size()) {
            String option = tokens.get(index++);
            if (index >= tokens.size()) {
                throw new IllegalArgumentException("Missing value for " + option + ".");
            }
            String value = tokens.get(index++);
            switch (option) {
                case "--password" -> {
                    if (value.isEmpty()) {
                        throw new IllegalArgumentException("Password cannot be empty.");
                    }
                    password = value;
                }
                case "--level" -> {
                    try {
                        level = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("Compression level must be a number from 0 to 9.");
                    }
                }
                default -> throw new IllegalArgumentException("Unknown archive option: " + option + ".");
            }
        }
        return new Options(password, level, target);
    }

    private static List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean escaped = false;
        boolean started = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (escaped) {
                token.append(c);
                escaped = false;
                continue;
            }
            if (quote != 0 && c == '\\') {
                escaped = true;
                continue;
            }
            if (quote != 0 && c == quote) {
                quote = 0;
                continue;
            }
            if (quote == 0 && (c == '"' || c == '\'')) {
                quote = c;
                started = true;
                continue;
            }
            if (quote == 0 && Character.isWhitespace(c)) {
                if (started) {
                    tokens.add(token.toString());
                    token.setLength(0);
                    started = false;
                }
                continue;
            }
            token.append(c);
            started = true;
        }
        if (escaped || quote != 0) {
            throw new IllegalArgumentException("Unclosed quote or escape in archive options.");
        }
        if (started) {
            tokens.add(token.toString());
        }
        return tokens;
    }
}
