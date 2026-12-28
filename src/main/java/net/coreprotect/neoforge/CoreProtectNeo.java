package net.coreprotect.neoforge;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.coreprotect.language.Language;
import net.coreprotect.language.Phrase;
import net.coreprotect.neoforge.command.CoCommand;
import net.coreprotect.neoforge.command.Inspector;
import net.coreprotect.neoforge.command.Rollback;
import net.coreprotect.neoforge.compat.CuriosCompat;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.gui.Gui;
import net.coreprotect.neoforge.track.Automation;
import net.coreprotect.neoforge.track.Events;
import net.coreprotect.neoforge.track.Moves;
import net.coreprotect.neoforge.track.Tracker;
import net.coreprotect.protocol.Protocol;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;

@Mod(CoreProtectNeo.ID)
public final class CoreProtectNeo {

    public static final String ID = "coreprotect_neoforge";
    public static final Logger LOG = LogUtils.getLogger();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    public CoreProtectNeo(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, Settings.SPEC);
        modBus.addListener((ModConfigEvent.Loading e) -> Settings.refresh());
        modBus.addListener((ModConfigEvent.Reloading e) -> Settings.refresh());

        modBus.addListener(Protocol::register);
        Protocol.server = Gui::handle;

        IEventBus bus = NeoForge.EVENT_BUS;
        Events.register(bus);
        Inspector.register(bus);
        if (Mods.CURIOS) {
            CuriosCompat.register();
        }
        bus.addListener((PermissionGatherEvent.Nodes e) -> Perms.register(e));
        bus.addListener((RegisterCommandsEvent e) -> CoCommand.register(e.getDispatcher()));
        bus.addListener(EventPriority.LOWEST, CoreProtectNeo::starting);
        bus.addListener(CoreProtectNeo::tick);
        bus.addListener(EventPriority.LOWEST, CoreProtectNeo::stopped);
    }

    public static String version() {
        return ModList.get().getModContainerById(ID).map(c -> c.getModInfo().getVersion().toString()).orElse("?");
    }

    private static void starting(ServerAboutToStartEvent event) {
        loadLanguage();
        try {
            Db.INSTANCE.start(event.getServer().getWorldPath(LevelResource.ROOT).resolve("coreprotect").normalize());
            Db.INSTANCE.submit(c -> {
                Moves.load(c);
                return null;
            }).join();
            int days = Settings.AUTO_PURGE.get();
            if (days > 0) {
                CoCommand.purge(System.currentTimeMillis() / 1000 - days * 86400L, false).whenComplete((n, e) -> LOG.info("Automatic purge removed {} rows{}", n, e == null ? "" : ", then failed: " + e));
            }
            Tracker.start(event.getServer());
            LOG.info("CoreProtect for NeoForge is logging to {}", Db.INSTANCE.label());
        }
        catch (Exception e) {
            // A server without logging beats a server that does not start, but nobody should miss it.
            LOG.error("COREPROTECT COULD NOT OPEN ITS DATABASE. NOTHING IS BEING LOGGED.", e);
        }
    }

    private static void tick(ServerTickEvent.Post event) {
        if (!Tracker.active()) {
            return;
        }
        if (Mods.SABLE && event.getServer().getTickCount() % 20 == 1) {
            SableCompat.tick(event.getServer());
        }
        if (event.getServer().getTickCount() % 200 == 0) {
            Tracker.tick();
        }
        Rollback.tick(event.getServer());
        Automation.tick();
    }

    private static void stopped(ServerStoppedEvent event) {
        Automation.stop();
        Tracker.stop();
        Rollback.reset();
        Gui.reset();
        Inspector.reset();
        if (Mods.SABLE) {
            SableCompat.reset();
        }
        if (Db.INSTANCE.queued() > 0) {
            LOG.info("Saving {} queued rows", Db.INSTANCE.queued());
        }
        Db.INSTANCE.stop();
    }

    public static void loadLanguage() {
        Language.loadPhrases();
        String lang = Settings.LANGUAGE.get().replaceAll("[^A-Za-z-]", "");
        if (lang.equals("en")) {
            return;
        }
        try (InputStream in = CoreProtectNeo.class.getResourceAsStream("/coreprotect_lang/" + lang + ".yml")) {
            if (in == null) {
                LOG.warn("No language file for \"{}\"", lang);
                return;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                int colon = line.indexOf(": ");
                if (colon < 1 || line.startsWith("#")) {
                    continue;
                }
                String value = line.substring(colon + 2).trim();
                if (value.length() > 1 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
                }
                try {
                    Language.setTranslatedPhrase(Phrase.valueOf(line.substring(0, colon)), value);
                }
                catch (IllegalArgumentException ignored) {
                    // a phrase this version does not have
                }
            }
        }
        catch (IOException e) {
            LOG.warn("Could not read language file {}", lang, e);
        }
    }

    /** Some mod's block misbehaving must neither stop logging nor flood the console. */
    public static void warnOnce(String doing, RuntimeException e) {
        String key = doing + e.getClass() + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : "");
        if (WARNED.add(key)) {
            LOG.warn("Problem while {} (shown once)", doing, e);
        }
    }
}
