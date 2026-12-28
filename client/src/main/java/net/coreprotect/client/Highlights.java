package net.coreprotect.client;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import org.joml.Matrix4f;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.coreprotect.protocol.Packets.Entry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** Shows search results in the world as coloured boxes that are visible through walls, and names the one that is looked at. */
final class Highlights {

    /** Where a block is drawn: its own place, or turned and shifted with the ship it is on. */
    record Placed(Vec3 corner, Quaterniondc turn) {
        static Placed still(BlockPos p) {
            return new Placed(Vec3.atLowerCornerOf(p), null);
        }

        Vec3 center() {
            if (turn == null) {
                return corner.add(0.5, 0.5, 0.5);
            }
            org.joml.Vector3d half = turn.transform(new org.joml.Vector3d(0.5));
            return corner.add(half.x, half.y, half.z);
        }
    }

    private record Spot(Entry newest, int count) {
    }

    private static final class Lines extends RenderType {
        static final RenderType THROUGH_WALLS = create("coreprotect_highlight", DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1536, false, false,
                CompositeState.builder().setShaderState(RENDERTYPE_LINES_SHADER).setLineState(new RenderStateShard.LineStateShard(OptionalDouble.of(2.5))).setLayeringState(VIEW_OFFSET_Z_LAYERING)
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY).setDepthTestState(NO_DEPTH_TEST).setWriteMaskState(COLOR_WRITE).setCullState(NO_CULL).createCompositeState(false));

        private Lines() {
            super("", null, null, 0, false, false, null, null);
        }
    }

    private static final boolean SABLE = ModList.get().isLoaded("sable");
    private static Map<String, Map<BlockPos, Spot>> spots = Map.of(); // by dimension
    private static long found;
    private static int shown;

    private Highlights() {
    }

    static void register(IEventBus bus) {
        bus.addListener(Highlights::draw);
        bus.addListener(Highlights::label);
    }

    static boolean active() {
        return !spots.isEmpty();
    }

    static void clear() {
        spots = Map.of();
    }

    static void set(List<Entry> entries, long total) {
        Map<String, Map<BlockPos, Spot>> out = new HashMap<>();
        for (Entry e : entries) { // newest first
            if (e.real() != null) {
                out.computeIfAbsent(e.dimension(), d -> new LinkedHashMap<>()).merge(e.real(), new Spot(e, 1), (a, b) -> new Spot(a.newest, a.count + 1));
            }
        }
        spots = out;
        found = total;
        shown = entries.size();
    }

    private static Map<BlockPos, Spot> here() {
        Minecraft mc = Minecraft.getInstance();
        return spots.isEmpty() || mc.level == null ? Map.of() : spots.getOrDefault(mc.level.dimension().location().toString(), Map.of());
    }

    private static Placed place(BlockPos p, float partial) {
        return SABLE ? SableShips.place(Minecraft.getInstance().level, p, partial) : Placed.still(p);
    }

    private static void draw(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        Map<BlockPos, Spot> here = here();
        if (here.isEmpty()) {
            return;
        }
        Vec3 eye = event.getCamera().getPosition();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        double far = Math.max(64, event.getLevelRenderer().getLastViewDistance() * 16);
        MultiBufferSource.BufferSource buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer lines = buffers.getBuffer(Lines.THROUGH_WALLS);
        PoseStack pose = new PoseStack();
        pose.mulPose(new Matrix4f(event.getModelViewMatrix()));
        // The model view already applied by the renderer must not count twice.
        pose.last().pose().mulLocal(new Matrix4f(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrix()).invert());
        here.forEach((pos, spot) -> {
            Placed p = place(pos, partial);
            Vec3 at = p.corner.subtract(eye);
            if (at.lengthSqr() > far * far) {
                return;
            }
            pose.pushPose();
            pose.translate(at.x, at.y, at.z);
            if (p.turn != null) {
                pose.mulPose(new Quaternionf(p.turn));
            }
            int c = Describe.color(spot.newest);
            LevelRenderer.renderLineBox(pose, lines, 0.02, 0.02, 0.02, 0.98, 0.98, 0.98, (c >> 16 & 255) / 255f, (c >> 8 & 255) / 255f, (c & 255) / 255f, spot.newest.undone() ? 0.35f : 1f);
            pose.popPose();
        });
        buffers.endBatch(Lines.THROUGH_WALLS);
    }

    private static void label(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (spots.isEmpty() || mc.player == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        GuiGraphics g = event.getGuiGraphics();
        DeltaTracker time = event.getPartialTick();
        Component legend = found > shown ? CoreProtectClient.text("highlight.some", shown, found, CoreProtectClient.OPEN.getTranslatedKeyMessage()) : CoreProtectClient.text("highlight.all", shown, CoreProtectClient.OPEN.getTranslatedKeyMessage());
        g.drawString(mc.font, legend, 4, 4, 0xFFFFFF);
        float partial = time.getGameTimeDeltaPartialTick(true);
        Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
        Vec3 look = mc.player.getViewVector(partial);
        Spot best = null;
        double nearest = Double.MAX_VALUE;
        for (Map.Entry<BlockPos, Spot> e : here().entrySet()) {
            Vec3 to = place(e.getKey(), partial).center().subtract(eye);
            double along = to.dot(look);
            if (along > 0 && along < 96 && to.subtract(look.scale(along)).lengthSqr() < 0.36 && along < nearest) {
                nearest = along;
                best = e.getValue();
            }
        }
        if (best != null) {
            int x = g.guiWidth() / 2;
            int y = g.guiHeight() / 2 + 12;
            int now = (int) (System.currentTimeMillis() / 1000);
            g.drawCenteredString(mc.font, Describe.sentence(best.newest), x, y, 0xFFFFFF);
            Component more = best.count > 1 ? CoreProtectClient.text("highlight.more", Describe.ago(best.newest, now), best.count - 1) : Describe.ago(best.newest, now);
            g.drawCenteredString(mc.font, more, x, y + 11, 0xAAAAAA);
        }
    }
}
