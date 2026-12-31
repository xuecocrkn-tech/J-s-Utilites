package com.xuecocrkn.jsutilities;

import com.xuecocrkn.jsutilities.lua.LuaLanguage;
import dev.jstech.computers.api.ComputersRegisterEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(JsUtilities.MOD_ID)
public final class JsUtilities {
    public static final String MOD_ID = "jsutilities";

    public JsUtilities(IEventBus modEventBus) {
        modEventBus.addListener(ComputersRegisterEvent.class,
                event -> event.languages().register(LuaLanguage.LUA));
    }
}
