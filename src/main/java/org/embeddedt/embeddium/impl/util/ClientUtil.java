package org.embeddedt.embeddium.impl.util;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

public class ClientUtil {
    public static boolean shouldEntityAppearGlowing(Entity entity) {
        return Minecraft.getInstance().shouldEntityAppearGlowing(entity);
    }
}
