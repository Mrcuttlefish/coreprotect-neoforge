package net.coreprotect.neoforge.compat;

import net.neoforged.fml.ModList;

/** Which optional mods are installed. The compat classes may only be touched when their mod is. */
public final class Mods {

    public static final boolean SABLE = ModList.get().isLoaded("sable");
    public static final boolean SOPHISTICATED = ModList.get().isLoaded("sophisticatedcore");
    public static final boolean BACKPACKS = ModList.get().isLoaded("sophisticatedbackpacks");
    public static final boolean CURIOS = ModList.get().isLoaded("curios");
    public static final boolean CREATE = ModList.get().isLoaded("create");

    private Mods() {
    }
}
