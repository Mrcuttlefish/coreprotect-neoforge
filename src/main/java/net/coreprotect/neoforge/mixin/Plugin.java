package net.coreprotect.neoforge.mixin;

import java.util.List;
import java.util.Set;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import net.neoforged.fml.loading.LoadingModList;

/** Applies an integration's mixins only when that mod is present. */
public class Plugin implements IMixinConfigPlugin {

    private static boolean loaded(String mod) {
        return LoadingModList.get().getModFileById(mod) != null;
    }

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        if (mixin.contains(".create.")) {
            return loaded("create");
        }
        if (mixin.contains(".sable.")) {
            return loaded("sable");
        }
        return true;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> mine, Set<String> others) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String t, ClassNode c, String m, IMixinInfo i) {
    }

    @Override
    public void postApply(String t, ClassNode c, String m, IMixinInfo i) {
    }
}
