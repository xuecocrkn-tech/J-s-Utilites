package com.xuecocrkn.jsutilities;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

@Mod(JsUtilities.MOD_ID)
public final class JsUtilities {
    public static final String MOD_ID = "jsutilities";

    public JsUtilities(ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, ArchiveConfig.SPEC);
    }
}
