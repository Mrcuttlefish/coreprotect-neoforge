package net.coreprotect.neoforge.compat;

import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import net.luckperms.api.util.Tristate;
import net.minecraft.server.level.ServerPlayer;

public final class LuckPermsCompat {

    private LuckPermsCompat() {
    }

    /** @return the explicit setting, or null when LuckPerms has none */
    public static Boolean check(ServerPlayer player, String node) {
        try {
            User user = LuckPermsProvider.get().getUserManager().getUser(player.getUUID());
            Tristate state = user == null ? Tristate.UNDEFINED : user.getCachedData().getPermissionData().checkPermission(node);
            return state == Tristate.UNDEFINED ? null : state.asBoolean();
        }
        catch (IllegalStateException | NoClassDefFoundError e) {
            return null;
        }
    }
}
