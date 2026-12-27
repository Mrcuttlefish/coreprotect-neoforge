package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {

    @WrapMethod(method = "tickNonPassenger")
    private void coreprotect$entity(Entity entity, Operation<Void> original) {
        Tracker.push(entity);
        try {
            original.call(entity);
        }
        finally {
            Tracker.pop();
        }
    }

    @WrapMethod(method = "tickPassenger")
    private void coreprotect$passenger(Entity vehicle, Entity passenger, Operation<Void> original) {
        Tracker.push(passenger);
        try {
            original.call(vehicle, passenger);
        }
        finally {
            Tracker.pop();
        }
    }

    @WrapMethod(method = "tickFluid")
    private void coreprotect$fluid(BlockPos pos, Fluid fluid, Operation<Void> original) {
        Tracker.push(new Tracker.Tick((ServerLevel) (Object) this, pos, fluid));
        try {
            original.call(pos, fluid);
        }
        finally {
            Tracker.pop();
        }
    }

    @WrapMethod(method = "tickBlock")
    private void coreprotect$block(BlockPos pos, Block block, Operation<Void> original) {
        Tracker.push(new Tracker.Tick((ServerLevel) (Object) this, pos, block));
        try {
            original.call(pos, block);
        }
        finally {
            Tracker.pop();
        }
    }

    /** Random ticks and weather: growth, decay, snow and ice. */
    @WrapMethod(method = "tickChunk")
    private void coreprotect$natural(LevelChunk chunk, int speed, Operation<Void> original) {
        Tracker.push(Tracker.NATURAL);
        try {
            original.call(chunk, speed);
        }
        finally {
            Tracker.pop();
        }
    }
}
