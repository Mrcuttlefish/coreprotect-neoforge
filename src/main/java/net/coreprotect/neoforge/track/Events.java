package net.coreprotect.neoforge.track;

import java.util.Set;

import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Everything that is not a block or a container: entities, dropped items, chat, commands and sessions. */
public final class Events {

    /** Glue is recreated all the time while things are assembled. */
    private static final Set<String> GLUE = Set.of("create:super_glue", "simulated:honey_glue");

    private Events() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.LOWEST, Events::joinLevel);
        bus.addListener(EventPriority.LOWEST, Events::leaveLevel);
        bus.addListener(EventPriority.LOWEST, Events::death);
        bus.addListener(EventPriority.LOWEST, Events::drops);
        bus.addListener(EventPriority.LOWEST, Events::toss);
        bus.addListener(EventPriority.LOWEST, Events::pickup);
        bus.addListener(EventPriority.LOWEST, Events::chat);
        bus.addListener(EventPriority.HIGHEST, Events::command);
        bus.addListener(Events::login);
        bus.addListener(Events::logout);
    }

    private static boolean transientEntity(Entity e) {
        return e instanceof Player || e instanceof ItemEntity || e instanceof ExperienceOrb || e instanceof Projectile || e instanceof PrimedTnt || e instanceof FallingBlockEntity
                || e instanceof LightningBolt || e instanceof AreaEffectCloud || e.getType().getCategory() == null || !e.getType().canSerialize()
                || GLUE.contains(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()) || isContraption(e);
    }

    /** Create's contraptions, by name so that Create stays optional. */
    private static boolean isContraption(Entity e) {
        for (Class<?> c = e.getClass(); c != null && c != Entity.class; c = c.getSuperclass()) {
            if (c.getName().equals("com.simibubi.create.content.contraptions.AbstractContraptionEntity")) {
                return true;
            }
        }
        return false;
    }

    private static void joinLevel(EntityJoinLevelEvent event) {
        if (event.isCanceled() || event.loadedFromDisk() || !Tracker.active() || Tracker.ignored() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Entity e = event.getEntity();
        Cause cause = Tracker.cause();
        if (!cause.owned() || e instanceof Player || e instanceof ItemEntity || e instanceof ExperienceOrb) {
            return;
        }
        if (!(e instanceof LivingEntity)) {
            Tracker.tagOwner(e, cause);
        }
        if (Settings.SPAWNS.get() && cause.source() == null && !transientEntity(e)) {
            Tracker.entityRow(cause, level, e, Tracker.save(e), 4);
        }
    }

    private static void leaveLevel(EntityLeaveLevelEvent event) {
        Entity e = event.getEntity();
        Entity.RemovalReason reason = e.getRemovalReason();
        if (reason == null || !reason.shouldDestroy() || !Tracker.active() || Tracker.ignored() || !(event.getLevel() instanceof ServerLevel level) || !Settings.KILLS.get()) {
            return;
        }
        if (e instanceof LivingEntity && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand) || transientEntity(e) || Tracker.top() == e) {
            return; // living things have a death event
        }
        Cause cause = Tracker.cause();
        if (cause.kind() != Cause.Kind.UNKNOWN) {
            Tracker.entityRow(cause, level, e, Tracker.save(e), 3);
        }
    }

    private static void death(LivingDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (event.isCanceled() || !Tracker.active() || !(victim.level() instanceof ServerLevel level) || !Settings.KILLS.get() || victim instanceof FakePlayer || victim instanceof net.minecraft.world.entity.decoration.ArmorStand) {
            return;
        }
        Cause cause;
        Entity killer = event.getSource().getEntity();
        if (killer instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            cause = Tracker.playerCause(p, Cause.Kind.PLAYER);
        }
        else if (killer != null && !(killer instanceof FakePlayer) && killer != victim) {
            cause = new Cause(Cause.pseudo(BuiltInRegistries.ENTITY_TYPE.getKey(killer.getType()).toString()), null, null, Cause.Kind.ENTITY);
        }
        else {
            cause = Tracker.top() == victim || Tracker.top() instanceof ServerPlayer ? new Cause("#" + event.getSource().getMsgId(), null, null, Cause.Kind.ENTITY) : Tracker.cause();
        }
        // Mob farms and night-time fights between mobs would drown the log.
        boolean valued = victim instanceof Player || !(victim instanceof Enemy) || victim.hasCustomName();
        boolean byHand = cause.owned() && cause.source() == null;
        if (valued || byHand) {
            Tracker.entityRow(cause, level, victim, victim instanceof Player ? null : Tracker.save(victim), 3);
        }
    }

    private static Cause of(ServerPlayer p) {
        return Tracker.playerCause(p, Cause.Kind.PLAYER);
    }

    /** Includes Curios: that mod adds the items it drops to this event. */
    private static void drops(LivingDropsEvent event) {
        if (!event.isCanceled() && Tracker.active() && Settings.ITEM_DROPS.get() && event.getEntity() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            for (ItemEntity e : event.getDrops()) {
                Tracker.itemRow(of(p), p.serverLevel(), p.blockPosition(), e.getItem(), e.getItem().getCount(), 0);
            }
        }
    }

    private static void toss(ItemTossEvent event) {
        if (!event.isCanceled() && Tracker.active() && Settings.ITEM_DROPS.get() && event.getPlayer() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            ItemStack s = event.getEntity().getItem();
            Tracker.itemRow(of(p), p.serverLevel(), p.blockPosition(), s, s.getCount(), 0);
        }
    }

    private static void pickup(ItemEntityPickupEvent.Post event) {
        if (Tracker.active() && Settings.ITEM_PICKUPS.get() && event.getPlayer() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            ItemStack s = event.getOriginalStack();
            Tracker.itemRow(of(p), p.serverLevel(), p.blockPosition(), s, s.getCount() - event.getCurrentStack().getCount(), 1);
        }
    }

    private static void chat(ServerChatEvent event) {
        if (!event.isCanceled() && Settings.CHAT.get()) {
            ServerPlayer p = event.getPlayer();
            String text = event.getRawText();
            p.server.execute(() -> Tracker.textRow(Table.CHAT, p, p.blockPosition(), text));
        }
    }

    private static void command(CommandEvent event) {
        if (Tracker.active() && Settings.COMMANDS.get() && event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            Tracker.textRow(Table.COMMAND, p, p.blockPosition(), "/" + event.getParseResults().getReader().getString());
        }
    }

    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer p && Db.INSTANCE.isRunning()) {
            if (Settings.SESSIONS.get()) {
                Tracker.sessionRow(p, 1);
            }
            else {
                Db.INSTANCE.user(p.getGameProfile().getName(), p.getStringUUID());
            }
        }
    }

    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer p && Settings.SESSIONS.get()) {
            Tracker.sessionRow(p, 0);
        }
    }
}
