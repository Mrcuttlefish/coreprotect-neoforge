package net.coreprotect.neoforge.track;

import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * A logged position. Ordinary blocks use the dimension's name. Blocks on a Sable ship use "ship:id@dimension" with coordinates
 * relative to the ship, so the log stays right wherever the ship flies.
 */
public record Loc(String world, int x, int y, int z) {

    public static Loc of(ServerLevel level, BlockPos pos) {
        if (Mods.SABLE) {
            Loc ship = SableCompat.locate(level, pos);
            if (ship != null) {
                return ship;
            }
        }
        return new Loc(level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
    }

    public BlockPos pos() {
        return new BlockPos(x, y, z);
    }

    public boolean onShip() {
        return isShip(world);
    }

    public static boolean isShip(String world) {
        return world.startsWith("ship:");
    }

    public static String dimension(String world) {
        return isShip(world) ? world.substring(world.indexOf('@') + 1) : world;
    }

    public static ServerLevel level(MinecraftServer server, String world) {
        ResourceLocation id = ResourceLocation.tryParse(dimension(world));
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }
}
