package org.embeddedt.embeddium.impl.model.color;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.embeddedt.embeddium.impl.mixin.core.model.colors.BlockColorsAccessor;

/**
 * The color provider registry holds the map of {@link ColorProvider}s that are currently in use by the renderer. Most
 * are adapters for a vanilla/modded BlockColor implementation. However, certain vanilla BlockColors are detected
 * and replaced to enable per-vertex biome blending.
 */
public class ColorProviderRegistry {
    private final Reference2ReferenceMap<Block, ColorProvider<BlockState>> blocks = new Reference2ReferenceOpenHashMap<>();
    private final Reference2ReferenceMap<Fluid, ColorProvider<FluidState>> fluids = new Reference2ReferenceOpenHashMap<>();

    private final ReferenceSet<Block> overridenBlocks;

    public ColorProviderRegistry(BlockColors blockColors) {
        var providers = ((BlockColorsAccessor)blockColors).celeritas$getProviders();

        var overridenBlocks = new ReferenceOpenHashSet<Block>();
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            var provider = providers.byId(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getId(block));
            if (provider == null) {
                continue;
            }
            if (!DefaultColorProviders.isVanillaProvider(provider)) {
                overridenBlocks.add(block);
            }
            this.blocks.put(block, DefaultColorProviders.adapt(provider));
        }

        this.overridenBlocks = overridenBlocks;

        this.installOverrides();
    }

    // TODO: Allow mods to install their own color resolvers here
    private void installOverrides() {
        // Kora: no overrides. Upstream replaced vanilla's providers for grass, leaves and water with plain biome color
        // getters so it could blend the colors per vertex; colors are per block now, as vanilla's are, and those getters
        // dropped vanilla's own rules: tall grass's and large ferns' upper halves take the color of the block below
        // (where the biome changes between the two, upstream tinted them apart), and pink petals' tint index 0 stays
        // white (vanilla's model has none; a resource pack's may). Every block now goes through its own BlockColor
        // (vanilla's or a mod's), and fluids through the default provider, which passes the fluid's real state.
    }

    private void registerBlocks(ColorProvider<BlockState> resolver, Block... blocks) {
        for (var block : blocks) {
            // Do not register our resolver if the block is overriden
            if (this.overridenBlocks.contains(block))
                continue;
            this.blocks.put(block, resolver);
        }
    }

    private void registerFluids(ColorProvider<FluidState> resolver, Fluid... fluids) {
        for (var fluid : fluids) {
            this.fluids.put(fluid, resolver);
        }
    }

    public ColorProvider<BlockState> getColorProvider(Block block) {
        return this.blocks.get(block);
    }

    public ColorProvider<FluidState> getColorProvider(Fluid fluid) {
        return this.fluids.get(fluid);
    }
}
