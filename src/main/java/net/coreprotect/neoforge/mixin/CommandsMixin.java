package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

@Mixin(Commands.class)
public abstract class CommandsMixin {

    @WrapMethod(method = "performCommand")
    private void coreprotect$command(ParseResults<CommandSourceStack> parsed, String command, Operation<Void> original) {
        Tracker.push(parsed.getContext().getSource());
        try {
            original.call(parsed, command);
        }
        finally {
            Tracker.pop();
        }
    }
}
