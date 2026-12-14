package com.spearkill.physics;

import net.minecraft.core.PositionAndRotation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Watches one target from the client and turns what the server sends us
 * (positions, rotation, velocity, flags) into a starting state plus inferred
 * inputs for {@link PlayerPhysicsSimulator}.
 *
 * Walking input is recovered by inverting the vanilla step: for a tick with
 * drag f the horizontal displacement is d_t = d_(t-1) * f + a_t, so the input
 * acceleration is a_t = d_t - d_(t-1) * f. Dividing by the maximum acceleration
 * for the current state gives the world-space wish vector the player is holding.
 *
 * For fall-flying players the server sends the exact end-of-tick velocity
 * alongside every position update, which is used directly as the start state.
 */
public final class TargetMotionTracker {
    /** Mean of nextInt(6) + nextInt(7) in FireworkRocketEntity's lifetime roll. */
    private static final double FIREWORK_LIFETIME_RANDOM_MEAN = 5.5;

    private int trackedId = -1;
    private int lastTick = -1;
    private int lastChangeTick = -1;
    private Vec3 lastPos;
    private Vec3 lastDisp = Vec3.ZERO;
    private Vec3 wish = Vec3.ZERO;
    private boolean lastOnGround;
    private boolean lastFallFlying;
    private int lastJumpTick = -1000;

    private float lastYaw;
    private float lastPitch;
    private int lastRotChangeTick = -1;
    private float yawRate;
    private float pitchRate;

    // Written from the network thread, read on the client thread.
    private volatile int serverVelocityId = -1;
    private volatile Vec3 serverVelocity;
    private volatile boolean serverVelocityFresh;
    private Vec3 elytraVelocity;
    private int elytraVelocityTick = -1000;

    private int cacheTick = -1;
    private int cacheId = -1;
    private int cacheTicks = -1;
    private int cacheLead = -1;
    private List<Vec3> cachedPath;

    public void reset() {
        trackedId = -1;
        lastTick = -1;
        lastChangeTick = -1;
        lastPos = null;
        lastDisp = Vec3.ZERO;
        wish = Vec3.ZERO;
        lastJumpTick = -1000;
        lastRotChangeTick = -1;
        yawRate = 0.0F;
        pitchRate = 0.0F;
        serverVelocityFresh = false;
        serverVelocity = null;
        elytraVelocity = null;
        elytraVelocityTick = -1000;
        cachedPath = null;
        cacheTick = -1;
    }

    /** Called from the packet listener with the raw (un-smoothed) velocity from ClientboundSetEntityMotionPacket. */
    public void onServerVelocity(int entityId, Vec3 movement) {
        serverVelocity = movement;
        serverVelocityId = entityId;
        serverVelocityFresh = true;
    }

    /** Latest server-authoritative position (interpolation target), not the smoothed render position. */
    public static Vec3 serverPos(Entity e) {
        PositionAndRotation target = e.getInterpolation().target();
        return target != null ? target.position() : e.position();
    }

    private static float serverYaw(Entity e) {
        PositionAndRotation target = e.getInterpolation().target();
        return target != null ? target.yRot() : e.getYRot();
    }

    private static float serverPitch(Entity e) {
        PositionAndRotation target = e.getInterpolation().target();
        return target != null ? target.xRot() : e.getXRot();
    }

    /** Feed one observation. Safe to call several times per tick; only the first call each tick counts. */
    public void observe(LivingEntity target, int tick) {
        if (target.getId() != trackedId) {
            reset();
            trackedId = target.getId();
        }
        if (tick == lastTick) return;

        if (serverVelocityFresh && serverVelocityId == trackedId) {
            serverVelocityFresh = false;
            elytraVelocity = serverVelocity;
            elytraVelocityTick = tick;
        }

        Vec3 pos = serverPos(target);
        float yaw = serverYaw(target);
        float pitch = serverPitch(target);
        boolean onGround = target.onGround();
        boolean fallFlying = target.isFallFlying();

        if (lastPos == null) {
            lastPos = pos;
            lastTick = tick;
            lastChangeTick = tick;
            lastYaw = yaw;
            lastPitch = pitch;
            lastRotChangeTick = tick;
            lastOnGround = onGround;
            lastFallFlying = fallFlying;
            return;
        }
        lastTick = tick;

        updateRotationRates(yaw, pitch, tick);

        // Players are tracked every other tick, so a repeated position usually just
        // means no packet arrived yet. Treat it as a real stop after 3 ticks.
        int elapsed = tick - lastChangeTick;
        if (pos.equals(lastPos) && elapsed < 3) return;
        if (elapsed <= 0) return;

        Vec3 disp = pos.subtract(lastPos).scale(1.0 / elapsed);
        if (disp.lengthSqr() > 100.0) {
            // Teleport / respawn: start over from here.
            lastPos = pos;
            lastChangeTick = tick;
            lastDisp = Vec3.ZERO;
            wish = Vec3.ZERO;
            return;
        }

        if (lastOnGround && disp.y > 0.2 && !fallFlying) lastJumpTick = tick;

        if (!fallFlying && !lastFallFlying) {
            float drag = PlayerPhysicsSimulator.horizontalDrag(target, lastPos, lastOnGround);
            Vec3 dH = new Vec3(disp.x, 0.0, disp.z);
            Vec3 pH = new Vec3(lastDisp.x, 0.0, lastDisp.z);
            Vec3 accel = dH.subtract(pH.scale(drag));
            float maxAccel = PlayerPhysicsSimulator.maxInputAccel(target, lastOnGround, target.isSprinting());
            Vec3 sample = maxAccel > 1.0E-6 ? accel.scale(1.0 / maxAccel) : Vec3.ZERO;
            if (sample.lengthSqr() > 1.0) sample = sample.normalize();
            // A horizontal collision eats displacement and looks like braking; don't learn from it.
            if (!target.horizontalCollision) wish = wish.lerp(sample, 0.5);
        } else {
            wish = Vec3.ZERO;
        }

        lastDisp = disp;
        lastPos = pos;
        lastChangeTick = tick;
        lastOnGround = onGround;
        lastFallFlying = fallFlying;
    }

    /**
     * Rotation arrives with position updates (every 2 ticks for players), so a
     * rate is measured over the ticks since the rotation last changed rather
     * than per client tick, which would average in a zero every other tick.
     */
    private void updateRotationRates(float yaw, float pitch, int tick) {
        int since = tick - lastRotChangeTick;
        if (since <= 0) return;
        boolean changed = yaw != lastYaw || pitch != lastPitch;
        if (changed) {
            float yawSample = Mth.wrapDegrees(yaw - lastYaw) / since;
            float pitchSample = (pitch - lastPitch) / since;
            yawRate = Mth.lerp(0.6F, yawRate, yawSample);
            pitchRate = Mth.lerp(0.6F, pitchRate, pitchSample);
            lastYaw = yaw;
            lastPitch = pitch;
            lastRotChangeTick = tick;
        } else if (since >= 3) {
            // No rotation update for longer than the send interval: they stopped turning.
            yawRate = 0.0F;
            pitchRate = 0.0F;
            lastRotChangeTick = tick;
        }
    }

    /**
     * Bounding-box centers of the predicted path; index i is i+1 ticks after
     * "now + leadTicks". {@code leadTicks} skips ahead first, e.g. to cover ping.
     * Cached per tick.
     */
    public List<Vec3> predict(LivingEntity target, int tick, int ticks, int leadTicks) {
        if (cachedPath != null && cacheTick == tick && cacheId == target.getId()
                && cacheTicks == ticks && cacheLead == leadTicks) {
            return cachedPath;
        }

        PlayerPhysicsSimulator.Input input = new PlayerPhysicsSimulator.Input();
        input.wish = wish;
        input.yawRate = yawRate;
        input.pitchRate = pitchRate;
        boolean moving = wish.lengthSqr() > 0.04 || lastDisp.horizontalDistanceSqr() > 0.01;
        input.jump = moving && tick - lastJumpTick <= 14;
        input.fireworks = fireworkBoosts(target);

        PlayerPhysicsSimulator sim = new PlayerPhysicsSimulator(
                target, serverPos(target), startVelocity(target, tick), serverYaw(target), serverPitch(target), input);

        // Catch the state up to "now" (ticks since the last server update), then
        // skip ahead by the requested lead (ping compensation).
        int stale = lastChangeTick >= 0 ? Math.min(Math.max(tick - lastChangeTick, 0), 3) : 0;
        for (int i = 0; i < stale + Math.max(leadTicks, 0); i++) sim.tick();

        List<Vec3> path = new ArrayList<>(ticks);
        for (int i = 0; i < ticks; i++) {
            sim.tick();
            path.add(sim.center());
        }

        cachedPath = path;
        cacheTick = tick;
        cacheId = target.getId();
        cacheTicks = ticks;
        cacheLead = leadTicks;
        return path;
    }

    /**
     * End-of-tick velocity the server holds. Fall-flying: the exact value from the
     * last motion packet if it came with the current position. Otherwise rebuilt
     * from the last observed displacement by re-applying the post-move drag.
     */
    private Vec3 startVelocity(LivingEntity target, int tick) {
        if (target.isFallFlying()) {
            boolean fresh = elytraVelocity != null && elytraVelocityTick >= lastChangeTick - 1 && tick - elytraVelocityTick <= 4;
            return fresh ? elytraVelocity : lastDisp;
        }
        float drag = PlayerPhysicsSimulator.horizontalDrag(target, lastPos != null ? lastPos : target.position(), target.onGround());
        double g = target.getAttributeValue(Attributes.GRAVITY);
        double vy;
        if (target.isInWater() || target.isInLava()) vy = lastDisp.y * 0.8;
        else if (target.onGround()) vy = -g * 0.98;
        else vy = (lastDisp.y - g) * 0.98;
        return new Vec3(lastDisp.x * drag, vy, lastDisp.z * drag);
    }

    /**
     * Remaining boost ticks for each rocket currently attached to the target.
     * A rocket counts if it is attached to an entity and was fired by the target
     * (or, with no owner known, is sitting right on them). Lifetime follows
     * FireworkRocketEntity: 10 * (flight_duration + 1) + nextInt(6) + nextInt(7).
     */
    private static int[] fireworkBoosts(LivingEntity target) {
        if (!target.isFallFlying()) return new int[0];
        List<Integer> remaining = new ArrayList<>();
        for (Entity e : target.level().getEntities(target, target.getBoundingBox().inflate(3.0),
                e -> e instanceof FireworkRocketEntity)) {
            FireworkRocketEntity rocket = (FireworkRocketEntity) e;
            // isAttachedToEntity() is private; this public check is
            // "distance < 4096 && !isAttachedToEntity()", so at 0 it is exactly !attached.
            if (rocket.shouldRenderAtSqrDistance(0.0)) continue;
            Entity owner = rocket.getOwner();
            if (owner != null ? owner != target : rocket.distanceTo(target) > 1.5) continue;

            Fireworks fireworks = rocket.getItem().get(DataComponents.FIREWORKS);
            int flight = fireworks != null ? fireworks.flightDuration() : 1;
            double expectedLifetime = 10.0 * (flight + 1) + FIREWORK_LIFETIME_RANDOM_MEAN;
            remaining.add(Math.max(1, (int) Math.round(expectedLifetime - rocket.tickCount)));
        }
        int[] out = new int[remaining.size()];
        for (int i = 0; i < out.length; i++) out[i] = remaining.get(i);
        return out;
    }
}
