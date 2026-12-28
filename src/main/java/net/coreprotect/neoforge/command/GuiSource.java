package net.coreprotect.neoforge.command;

import net.coreprotect.protocol.Packets.Message;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Sends a command's output to the player's GUI instead of the chat. */
public record GuiSource(ServerPlayer player) implements CommandSource {

    void line(String text) {
        send(new Message(Message.State.LINE, text));
    }

    void state(Message.State state) {
        send(new Message(state, ""));
    }

    private void send(Message m) {
        if (!player.hasDisconnected() && player.connection.hasChannel(Message.TYPE)) {
            PacketDistributor.sendToPlayer(player, m);
        }
    }

    @Override
    public void sendSystemMessage(Component component) {
        line(component.getString());
    }

    @Override
    public boolean acceptsSuccess() {
        return true;
    }

    @Override
    public boolean acceptsFailure() {
        return true;
    }

    @Override
    public boolean shouldInformAdmins() {
        return false;
    }
}
