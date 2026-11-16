package org.embeddedt.embeddium.impl.model;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Method;

public class BlockEntityImplInfo {
    public static boolean providesModelData(BlockEntity be) {
        return false;
    }
}
