package com.xuecocrkn.jsutilities;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Configurable limits applied before and while archive contents are inspected. */
public final class ArchiveConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.IntValue MAX_ARCHIVE_ENTRIES = BUILDER
            .comment("Maximum entries accepted from a ZIP/RAR during listing, testing, or extraction.")
            .defineInRange("maxArchiveEntries", 10_000, 1, 1_000_000);

    public static final ModConfigSpec.LongValue MAX_UNCOMPRESSED_BYTES = BUILDER
            .comment("Maximum cumulative uncompressed bytes considered during listing, testing, or extraction.")
            .defineInRange("maxUncompressedBytes", 2_147_483_648L, 1_048_576L, 68_719_476_736L);

    public static final ModConfigSpec.DoubleValue MAX_COMPRESSION_RATIO = BUILDER
            .comment("Maximum per-entry uncompressed/compressed ratio. Set to 0 to disable this check.")
            .defineInRange("maxCompressionRatio", 200.0D, 0.0D, 10_000.0D);

    public static final ModConfigSpec.IntValue OPERATION_TIMEOUT_MINUTES = BUILDER
            .comment("Maximum time for one archive job before it is interrupted.")
            .defineInRange("operationTimeoutMinutes", 30, 1, 720);

    public static final ModConfigSpec SPEC = BUILDER.build();

    private ArchiveConfig() {
    }
}
