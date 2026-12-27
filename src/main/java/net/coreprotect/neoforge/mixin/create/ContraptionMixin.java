package net.coreprotect.neoforge.mixin.create;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.contraptions.StructureTransform;

import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** Blocks joining or leaving a contraption are moved, not broken. Logging them would let a rollback duplicate the contraption. */
@Mixin(value = Contraption.class, remap = false)
public abstract class ContraptionMixin {

    @WrapMethod(method = "removeBlocksFromWorld")
    private void coreprotect$assemble(Level level, BlockPos offset, Operation<Void> original) {
        Contraption self = (Contraption) (Object) this;
        Tracker.contraption(level, self.anchor == null ? offset : self.anchor.offset(offset), self.getBlocks().size(), true);
        Tracker.push(Tracker.SUPPRESS);
        try {
            original.call(level, offset);
        }
        finally {
            Tracker.pop();
        }
    }

    @WrapMethod(method = "addBlocksToWorld")
    private void coreprotect$disassemble(Level level, StructureTransform transform, Operation<Void> original) {
        Contraption self = (Contraption) (Object) this;
        if (!self.disassembled) {
            Tracker.contraption(level, transform.apply(BlockPos.ZERO), self.getBlocks().size(), false);
        }
        Tracker.push(Tracker.SUPPRESS);
        try {
            original.call(level, transform);
        }
        finally {
            Tracker.pop();
        }
    }
}
