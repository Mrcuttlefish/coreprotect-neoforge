package net.coreprotect.neoforge.track;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

import com.mojang.brigadier.exceptions.CommandSyntaxException;

/** Block states as text, in the same form commands use: minecraft:oak_stairs[facing=east,half=top]. */
public final class States {

    private States() {
    }

    public static String write(BlockState state) {
        return BlockStateParser.serialize(state);
    }

    /** @return null when the block no longer exists, for example because its mod was removed */
    public static BlockState read(String text) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), text, true).blockState();
        }
        catch (CommandSyntaxException e) {
            int bracket = text.indexOf('[');
            return bracket < 0 ? null : read(text.substring(0, bracket)); // a property was renamed or dropped
        }
    }
}
