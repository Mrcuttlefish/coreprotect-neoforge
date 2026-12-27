package net.coreprotect.itest;

import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

@Mod("coreprotect_itest")
public class ItestMod {
    public ItestMod() {
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> new Scenarios(e.getServer()).start());
    }
}
