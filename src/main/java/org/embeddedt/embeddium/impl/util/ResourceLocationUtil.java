package org.embeddedt.embeddium.impl.util;

import net.minecraft.resources.Identifier;

public class ResourceLocationUtil {
    public static Identifier make(String namespace, String path) {
        return Identifier.fromNamespaceAndPath(namespace, path);
    }

    public static Identifier make(String str) {
        if(str.contains(":")) {
            return Identifier.parse(str);
        } else {
            return Identifier.withDefaultNamespace(str);
        }
    }
}
