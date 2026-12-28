package net.coreprotect.neoforge;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import net.coreprotect.neoforge.compat.LuckPermsCompat;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;

/** Permission nodes keep their Bukkit names: coreprotect.inspect, coreprotect.rollback and so on. Operators (level 3+) have all of them. */
public final class Perms {

    private static final Map<String, PermissionNode<Boolean>> NODES = new LinkedHashMap<>();

    static {
        for (String n : new String[] { "inspect", "lookup", "rollback", "restore", "teleport", "purge", "reload", "status", "help" }) {
            NODES.put(n, new PermissionNode<>("coreprotect", n, PermissionTypes.BOOLEAN, (player, uuid, ctx) -> player != null && player.hasPermissions(3)));
        }
    }

    /** Finer nodes such as coreprotect.lookup.chat. They follow coreprotect.lookup unless set themselves, so they are mostly useful to deny one kind. */
    private static final String[] LOOKUPS = { "block", "chat", "click", "command", "container", "inventory", "item", "kill", "near", "session", "sign", "spawn" };

    static {
        for (String n : LOOKUPS) {
            NODES.put("lookup." + n, new PermissionNode<>("coreprotect", "lookup." + n, PermissionTypes.BOOLEAN, (player, uuid, ctx) -> player != null && has(player, "lookup")));
        }
    }

    private Perms() {
    }

    static void register(PermissionGatherEvent.Nodes event) {
        NODES.values().forEach(event::addNodes);
    }

    public static boolean has(CommandSourceStack source, String node) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return source.hasPermission(3);
        }
        return has(player, node);
    }

    /** @return every node the player holds */
    public static Set<String> all(ServerPlayer player) {
        return NODES.keySet().stream().filter(n -> has(player, n)).collect(Collectors.toCollection(TreeSet::new));
    }

    public static boolean has(ServerPlayer player, String node) {
        // LuckPerms is asked directly, so nodes work even with its NeoForge permission handler turned off.
        if (ModList.get().isLoaded("luckperms")) {
            Boolean set = LuckPermsCompat.check(player, "coreprotect." + node);
            if (set != null) {
                return set;
            }
        }
        try {
            return PermissionAPI.getPermission(player, NODES.get(node));
        }
        catch (RuntimeException e) {
            return node.startsWith("lookup.") ? has(player, "lookup") : player.hasPermissions(3);
        }
    }
}
