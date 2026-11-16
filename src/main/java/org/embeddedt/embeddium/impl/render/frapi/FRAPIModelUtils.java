package org.embeddedt.embeddium.impl.render.frapi;

import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.block.model.SimpleModelWrapper;
import net.minecraft.client.renderer.block.model.SingleVariant;
import net.minecraft.client.renderer.block.model.multipart.MultiPartModel;
import net.minecraft.client.resources.model.WeightedVariants;

import java.util.List;

/**
 * Kora: which models Celeritas's own block renderer may draw. On 1.21.11 every model answers the Fabric Rendering API
 * (Fabric API adds emitQuads to vanilla's model classes), so the test is no longer FabricBakedModel.isVanillaAdapter
 * as upstream's older code asked: a model is vanilla's when it's one of vanilla's model classes and every part it chose
 * is vanilla's quad list. Anything else (connected textures, models a mod builds itself) goes through the Fabric
 * Rendering API.
 */
public final class FRAPIModelUtils {
    private FRAPIModelUtils() {
    }

    public static boolean isVanillaModel(BlockStateModel model, List<BlockModelPart> parts) {
        Class<?> type = model.getClass();
        if (type != SingleVariant.class && type != WeightedVariants.class && type != MultiPartModel.class) {
            return false;
        }

        // noinspection ForLoopReplaceableByForEach
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i).getClass() != SimpleModelWrapper.class) {
                return false;
            }
        }

        return true;
    }
}
