package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonBaseBlock;

/** Pushed blocks are moved, not broken and placed. */
@Mixin(PistonBaseBlock.class)
public abstract class PistonMixin {

    @WrapMethod(method = "moveBlocks")
    private boolean coreprotect$move(Level level, BlockPos pos, Direction facing, boolean extending, Operation<Boolean> original) {
        Tracker.push(Tracker.SUPPRESS);
        try {
            return original.call(level, pos, facing, extending);
        }
        finally {
            Tracker.pop();
        }
    }
}
