package com.xuecocrkn.jsutilities.archive;

import com.mojang.logging.LogUtils;
import com.xuecocrkn.jsutilities.ArchiveConfig;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Locale;

/** Runs archive operations away from the server tick thread. */
public final class ArchiveJobs {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicLong NEXT_ID = new AtomicLong(1);
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16),
            daemonFactory("J-Utilities-Archive"), new ThreadPoolExecutor.AbortPolicy());
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(
            daemonFactory("J-Utilities-Archive-Watchdog"));
    private static final Map<Long, FutureTask<?>> ACTIVE = new ConcurrentHashMap<>();

    private ArchiveJobs() {
    }

    @FunctionalInterface
    public interface Operation {
        String run(ArchiveService.Progress progress) throws Exception;
    }

    public static long submit(CommandSourceStack source, String label, Operation operation) {
        long id = NEXT_ID.getAndIncrement();
        AtomicInteger nextProgress = new AtomicInteger(10);
        ArchiveService.Progress progress = (completed, total, current) -> {
            if (total <= 0) {
                return;
            }
            int percent = (int) Math.min(100, Math.max(0, completed * 100L / total));
            if (percent >= nextProgress.get() || percent == 100) {
                if (percent >= nextProgress.get()) {
                    nextProgress.set(Math.min(100, percent + 10));
                    send(source, Component.literal("Archive job #" + id + " (" + label + "): " + percent + "%"));
                }
            }
        };

        FutureTask<Void> future = new FutureTask<>(() -> {
            try {
                String result = operation.run(progress);
                send(source, Component.literal("Archive job #" + id + " finished: " + result));
            } catch (Exception e) {
                String message = userFacingMessage(e);
                if (!(e instanceof java.io.IOException && "Operation cancelled.".equals(e.getMessage()))) {
                    LOGGER.warn("Archive job {} failed ({}).", id, e.getClass().getSimpleName());
                }
                send(source, Component.literal("Archive job #" + id + " failed: " + message));
            } finally {
                ACTIVE.remove(id);
            }
            return null;
        });
        ACTIVE.put(id, future);
        try {
            WORKERS.execute(future);
            send(source, Component.literal("Started archive job #" + id + " (" + label + "). Use /archive cancel " + id + " to cancel."));
            int timeoutMinutes = ArchiveConfig.OPERATION_TIMEOUT_MINUTES.get();
            WATCHDOG.schedule(() -> {
                if (!future.isDone() && future.cancel(true)) {
                    ACTIVE.remove(id);
                    send(source, Component.literal("Archive job #" + id + " timed out and was cancelled."));
                }
            }, timeoutMinutes, TimeUnit.MINUTES);
        } catch (RejectedExecutionException e) {
            ACTIVE.remove(id);
            send(source, Component.literal("Archive job queue is full. Wait for existing jobs to finish."));
        }
        return id;
    }

    public static boolean cancel(long id) {
        FutureTask<?> future = ACTIVE.remove(id);
        return future != null && future.cancel(true);
    }

    private static void send(CommandSourceStack source, Component message) {
        try {
            source.getServer().execute(() -> source.sendSuccess(() -> message, false));
        } catch (RuntimeException e) {
            LOGGER.debug("Could not deliver archive-job feedback after server shutdown.");
        }
    }

    private static String userFacingMessage(Exception e) {
        String raw = e.getMessage() == null ? "" : e.getMessage();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("password") || lower.contains("encrypted") || lower.contains("wrong password")) {
            return "Wrong or missing password, or the archive is corrupt.";
        }
        if (lower.contains("cancel")) {
            return "Cancelled.";
        }
        if (raw.isBlank()) {
            return "The archive operation could not be completed. Check the archive and available disk space.";
        }
        return raw;
    }

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger count = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
