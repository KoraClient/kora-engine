package org.embeddedt.embeddium.impl.util;

import net.minecraft.util.profiling.ProfilerFiller;

public class ProfilerUtil {
    public static ProfilerFiller get() {
        return net.minecraft.util.profiling.Profiler.get();
    }
}
