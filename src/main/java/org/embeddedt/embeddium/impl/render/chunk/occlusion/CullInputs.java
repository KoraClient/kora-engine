package org.embeddedt.embeddium.impl.render.chunk.occlusion;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToIntFunction;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.level.Level;
import org.embeddedt.embeddium.impl.util.ClientUtil;
import org.embeddedt.embeddium.impl.util.KoraFlags;

/**
 * KORA: an entity's own inputs to the culling test kept on it until what they read changes (the Close prompt's 1.2,
 * item 3: docs/close/PHASE1.md 3; CeleritasWorldRenderer#isEntityVisible). Every frame the test asked each entity whether
 * it glows or shows its name (drawn whatever the culling says), whether it burns (its fire past its box) and its scale
 * (its shadow's reach): reads through its synched data, the local player and its attributes' map, 9 of the test's 41
 * microseconds in `hidden` (window 1's profile). On the client those answers change only with what they read:
 * <ul>
 * <li>glowing: Entity's and LivingEntity's isCurrentlyGlowing read shared flag 6 on the client, and
 * Minecraft.shouldEntityAppearGlowing adds a spectator's outline key for entities of the player's type alone, which keep
 * nothing here;</li>
 * <li>its name: Entity's and LivingEntity's shouldShowName read the synched custom-name-visible flag;</li>
 * <li>its fire: Entity's displayFireAnimation, its isOnFire, reads shared flag 0 on the client, its fire ticks, and
 * whether it's fire immune and a spectator, which are asked here as vanilla asks them, only where it may burn;</li>
 * <li>its scale: LivingEntity.getScale reads its attributes' map (its own, final) through sanitizeScale, which only
 * HappyGhast, Shulker and EnderDragon change, each by a constant clamp.</li>
 * </ul>
 * So the three flags are kept until its synched data changes (the engine's EntityInputsDataMixin clears them as
 * SynchedEntityData's set or assignValue changes any value), and the scale until any attribute map anywhere changes (the
 * engine's AttributeVersionMixin counts every AttributeMap.onAttributeModified, which every value's change goes through).
 * Only where the entity's class reads them as vanilla's own do: Kora asks each class once (its classifier, reuse/
 * KeptCullInputs: no class between it and Entity declares one of those methods but the vanilla ones named here, and no
 * other mod's mixin changes one of them, decision 47), and an entity of another class, or of the player's type, is asked
 * every frame as before. {@code -Dkora.engine.keptInputs=false}: asked every frame, as before.
 *
 * <p>For decision 50, Kora's reuse compare ({@code -Dkora.reuse.compare=true}) asks vanilla's methods beside every kept
 * answer used and counts each difference ("Kora reuse compare, cull inputs: N checked (ways), M differed"), with a
 * self-test that plants one. Render thread only, but for the counter, which the integrated server's thread bumps too.
 */
public final class CullInputs {
    private CullInputs() {
    }

    /** Its class's verdict: asked every frame. */
    public static final byte FRESH = 1;
    /** Its class's verdict: the flags kept. */
    public static final byte KEPT = 2;
    /** Its class's verdict: the flags and the scale kept. */
    public static final byte KEPT_LIVING = 3;

    /** The kept flags: kept (never 0), glowing, its name shown, shared flag 0 (burning, as the client knows it). */
    public static final int VALID = 1, GLOWING = 1 << 1, NAME = 1 << 2, FIRE = 1 << 3;
    /** In what {@link #flags} answers only: its scale is kept too; the flags were read this frame. */
    public static final int LIVING = 1 << 4, READ = 1 << 5;

    /** A mark the engine's mixins put on SynchedEntityData and AttributeMap: what keeps the answers current is there. */
    public interface Watched {
    }

    // every attribute map's changes, counted from 1 (an entity's kept scale starts at 0: never read)
    private static final AtomicLong ATTRIBUTES = new AtomicLong(1);

    private static boolean keep;
    private static ToIntFunction<Class<?>> classifier;

    /**
     * Set by Kora at startup: whether the inputs are kept, and its classifier (each entity class's verdict, asked once an
     * entity). Off whatever it says without the switch or the engine's mixins that keep the answers current (their package
     * turned off in its config file). Returns whether they're kept.
     */
    public static boolean configure(boolean keep, ToIntFunction<Class<?>> classifier) {
        CullInputs.classifier = classifier;
        CullInputs.keep = keep && classifier != null && KoraFlags.KEEP_CULL_INPUTS && isWatched();
        return CullInputs.keep;
    }

    private static boolean isWatched() {
        return EntityCullData.class.isAssignableFrom(Entity.class) && Watched.class.isAssignableFrom(SynchedEntityData.class)
                && Watched.class.isAssignableFrom(AttributeMap.class);
    }

    public static boolean keep() {
        return keep;
    }

    /** An attribute map changed (AttributeVersionMixin), on whichever thread changed it: every kept scale is read anew. */
    public static void attributesChanged() {
        ATTRIBUTES.incrementAndGet();
    }

    /**
     * The kept flags for [entity] (with LIVING where its scale is kept too, and READ where they were read anew this frame),
     * read anew where its synched data changed since; 0 where its class or its type keeps none.
     */
    public static int flags(EntityCullData data, Entity entity) {
        byte verdict = data.kora$cullClass();

        if (verdict == 0) {
            verdict = (byte) classifier.applyAsInt(entity.getClass());
            data.kora$setCullClass(verdict);
        }

        // a player's outline for a spectator holding the key (Minecraft.shouldEntityAppearGlowing) reads the local player
        // and the key every frame
        if (verdict == FRESH || entity.getType() == EntityType.PLAYER) {
            return 0;
        }

        int flags = data.kora$cullFlags();
        int read = 0;

        if (flags == 0) {
            flags = VALID | (entity.isCurrentlyGlowing() ? GLOWING : 0) | (entity.shouldShowName() ? NAME : 0)
                    | (data.kora$sharedFlag(0) ? FIRE : 0);
            data.kora$setCullFlags(flags);
            read = READ;
        }

        return verdict == KEPT_LIVING ? flags | LIVING | read : flags | read;
    }

    /** Whether it glows or shows its name: drawn whatever the culling says. */
    public static boolean drawnAlways(int flags) {
        return (flags & (GLOWING | NAME)) != 0;
    }

    /**
     * Entity.displayFireAnimation from the kept flag: isOnFire's `!fireImmune() && (remainingFireTicks > 0 || client &&
     * getSharedFlag(0))`, then `&& !isSpectator()`, the immunity and the spectator asked only where it may burn.
     */
    public static boolean onFire(EntityCullData data, Entity entity, int flags) {
        if (data.kora$remainingFireTicks() <= 0) {
            if ((flags & FIRE) == 0) {
                return false;
            }

            Level level = entity.level();
            if (level == null || !level.isClientSide()) {
                return false;
            }
        }

        return !entity.fireImmune() && !entity.isSpectator();
    }

    /** LivingEntity.getScale, kept until an attribute map changes. */
    public static float scale(EntityCullData data, LivingEntity living) {
        long at = ATTRIBUTES.get();

        if (data.kora$scaleAt() != at) {
            data.kora$keepScale(at, living.getScale());
        }

        return data.kora$scale();
    }

    // KORA: the reuse compare's side (decision 50): every frame an entity's kept answers are used, vanilla's methods asked
    // beside them; a difference logged (the first 50 in full), a line a second, and once a planted difference that must be
    // found. Render thread only.
    private static long checked, differing, keptWay, readWay, logged, lastLine, lastChecked;
    private static int selfTest;

    /** Compares [entity]'s kept answers ([flags], from {@link #flags}) with vanilla's own, for the reuse compare. */
    public static void compare(EntityCullData data, Entity entity, int flags) {
        String difference = difference(data, entity, flags);
        checked++;

        if ((flags & READ) != 0) {
            readWay++;
        } else {
            keptWay++;
        }

        if (difference != null) {
            differing++;

            if (logged < 50) {
                logged++;
                EntityOcclusion.DEBUG_LOG.info("Kora reuse compare: cull inputs ({}) differs from one made anew: {} #{}: {}",
                        (flags & READ) != 0 ? "read" : "kept", entity.getType(), entity.getId(), difference);
            }
        }

        // once, after a few thousand: the same compare with the glowing flag turned over must find a difference
        if (selfTest == 0 && checked >= 4096) {
            selfTest = 1;
            String planted = difference(data, entity, flags ^ GLOWING);

            if (planted != null && planted.startsWith("glowing")) {
                EntityOcclusion.DEBUG_LOG.info("Kora reuse compare: cull inputs' self-test passed, a difference planted in {} found ({})",
                        entity.getType(), planted);
            } else {
                EntityOcclusion.DEBUG_LOG.warn("Kora reuse compare: cull inputs' self-test FAILED, a difference planted in {} gave {}",
                        entity.getType(), planted == null ? "none" : planted);
            }
        }

        long now = System.nanoTime();

        if (now - lastLine >= 1_000_000_000L && checked != lastChecked) {
            lastLine = now;
            lastChecked = checked;
            EntityOcclusion.DEBUG_LOG.info("Kora reuse compare, cull inputs: {} checked ({} kept, {} read), {} differed",
                    checked, keptWay, readWay, differing);
        }
    }

    // what differs between the kept answers and vanilla's, or null
    private static String difference(EntityCullData data, Entity entity, int flags) {
        boolean glowing = ClientUtil.shouldEntityAppearGlowing(entity);
        boolean name = entity.shouldShowName();
        boolean fire = entity.displayFireAnimation();
        String out = null;

        if (glowing != ((flags & GLOWING) != 0)) {
            out = "glowing: fresh " + glowing;
        }

        if (name != ((flags & NAME) != 0)) {
            out = (out == null ? "" : out + ", ") + "name shown: fresh " + name;
        }

        if (fire != onFire(data, entity, flags)) {
            out = (out == null ? "" : out + ", ") + "fire: fresh " + fire;
        }

        if ((flags & LIVING) != 0 && entity instanceof LivingEntity living) {
            float fresh = living.getScale();
            float kept = scale(data, living);

            if (Float.floatToRawIntBits(fresh) != Float.floatToRawIntBits(kept)) {
                out = (out == null ? "" : out + ", ") + "scale: kept " + kept + ", fresh " + fresh;
            }
        }

        return out;
    }
}
