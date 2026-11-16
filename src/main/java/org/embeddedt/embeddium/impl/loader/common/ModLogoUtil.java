package org.embeddedt.embeddium.impl.loader.common;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.embeddedt.embeddium.impl.Celeritas;
import org.embeddedt.embeddium.impl.util.ResourceLocationUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

public class ModLogoUtil {
    private static final Set<String> erroredLogos = new HashSet<>();

    public static Identifier registerLogo(String modId) {
        Optional<Path> logoPath = FabricLoader.getInstance().getModContainer(modId).flatMap(m -> m.getMetadata().getIconPath(32).flatMap(m::findPath));
        Identifier texture = null;
        if (logoPath.isPresent()) {
            try {
                texture = handleIoSupplier(modId, Files.newInputStream(logoPath.get()));
            } catch(IOException e) {
                erroredLogos.add(modId);
                Celeritas.logger().error("Exception reading logo for " + modId, e);
            }
        }
        return texture;
    }

    private static Identifier handleIoSupplier(String modId, InputStream logoResource) throws IOException {
        if (logoResource != null) {
            NativeImage logo = NativeImage.read(logoResource);
            if(logo.getWidth() != logo.getHeight()) {
                logo.close();
                throw new IOException("Logo for " + modId + " is not square");
            }
            Identifier texture = ResourceLocationUtil.make(Celeritas.MODID, "logo/" + modId);
            Minecraft.getInstance().getTextureManager().register(texture, new DynamicTexture(
                    () -> modId + "_logo",
                    logo));
            return texture;
        } else {
            return null;
        }
    }
}
