package com.spearkill.physics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;
import java.util.TreeSet;

/**
 * Tick-accurate re-implementation of the vanilla 26.3 player movement step
 * (LivingEntity.aiStep -> Player.travel -> LivingEntity.travel* -> Entity.move)
 * that runs on a detached copy of an entity's state, so it can be stepped
 * forward without touching the real entity.
 *
 * Covered: ground/air friction with block slipperiness and the FRICTION_MODIFIER /
 * AIR_DRAG_MODIFIER / MOVEMENT_EFFICIENCY attributes, sprint speed and sprint-jump
 * boost, jump delay, gravity (GRAVITY attribute, slow falling, levitation), block
 * speed and jump factors, elytra flight including firework boosts, water and lava
 * movement (swimming, dolphin's grace, depth strider), cobweb / berry bush / powder
 * snow slowdowns, slime and bed bounces, step-up (STEP_HEIGHT), sneak edge
 * back-off, and full voxel-shape block and entity collisions.
 */
public final class PlayerPhysicsSimulator {
    private static final Identifier SPRINTING_MODIFIER_ID = Identifier.withDefaultNamespace("sprinting");

    /** Player input expressed in world space, as inferred from observed motion. */
    public static final class Input {
        /** Horizontal world-space wish vector, length 0..1 (vanilla input after normalisation). */
        public Vec3 wish = Vec3.ZERO;
        /** Whether jump is held (bunny-hopping or swimming up). */
        public boolean jump;
        /** Yaw change per tick, used to keep elytra turns going. Decays each tick. */
        public float yawRate;
        /** Pitch change per tick (dive / pull-up). Decays faster than yaw. */
        public float pitchRate;
        /** Remaining boost ticks of each firework rocket attached to the entity. */
        public int[] fireworks = new int[0];
    }

    private final LivingEntity entity;
    private final Level level;
    private final double halfWidth;
    private final double height;
    private final double gravity;
    private final float jumpStrength;
    private final float stepHeight;
    private final float frictionModifier;
    private final float airDragModifier;
    private final float movementEfficiency;
    private final float waterMovementEfficiency;
    private final float walkSpeed;
    private final boolean slowFalling;
    private final MobEffectInstance levitation;
    private final boolean dolphinsGrace;
    private final float jumpBoost;
    private final Input input;

    public Vec3 pos;
    public Vec3 vel;
    public boolean onGround;
    public boolean horizontalCollision;
    public boolean fallFlying;
    public boolean sprinting;
    public boolean sneaking;
    public boolean swimming;
    public float yRot;
    public float xRot;
    private int noJumpDelay;
    private Vec3 stuckSpeedMultiplier = Vec3.ZERO;

    public PlayerPhysicsSimulator(LivingEntity entity, Vec3 pos, Vec3 vel, float yRot, float xRot, Input input) {
        this.entity = entity;
        this.level = entity.level();
        this.halfWidth = entity.getBbWidth() / 2.0;
        this.height = entity.getBbHeight();
        this.gravity = entity.getAttributeValue(Attributes.GRAVITY);
        this.jumpStrength = (float) entity.getAttributeValue(Attributes.JUMP_STRENGTH);
        this.stepHeight = entity.maxUpStep();
        this.frictionModifier = (float) entity.getAttributeValue(Attributes.FRICTION_MODIFIER);
        this.airDragModifier = (float) entity.getAttributeValue(Attributes.AIR_DRAG_MODIFIER);
        this.movementEfficiency = (float) entity.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY);
        this.waterMovementEfficiency = (float) entity.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY);
        this.slowFalling = entity.hasEffect(MobEffects.SLOW_FALLING);
        this.levitation = entity.getEffect(MobEffects.LEVITATION);
        this.dolphinsGrace = entity.hasEffect(MobEffects.DOLPHINS_GRACE);
        this.jumpBoost = entity.getJumpBoostPower();
        this.input = input;

        this.pos = pos;
        this.vel = vel;
        this.yRot = yRot;
        this.xRot = xRot;
        this.onGround = entity.onGround();
        this.fallFlying = entity.isFallFlying();
        this.sprinting = entity.isSprinting();
        this.sneaking = entity.isShiftKeyDown();
        this.swimming = entity.isSwimming();

        float speed = (float) entity.getAttributeValue(Attributes.MOVEMENT_SPEED);
        AttributeInstance speedAttr = entity.getAttribute(Attributes.MOVEMENT_SPEED);
        // Remote players carry the sprint flag but not always the transient sprint modifier.
        if (sprinting && speedAttr != null && !speedAttr.hasModifier(SPRINTING_MODIFIER_ID)) speed *= 1.3F;
        this.walkSpeed = speed;
    }

    public AABB box() {
        return new AABB(pos.x - halfWidth, pos.y, pos.z - halfWidth, pos.x + halfWidth, pos.y + height, pos.z + halfWidth);
    }

    public Vec3 center() {
        return new Vec3(pos.x, pos.y + height / 2.0, pos.z);
    }

    /** Max horizontal acceleration per tick for full input in the current state. */
    public static float maxInputAccel(LivingEntity entity, boolean onGround, boolean sprinting) {
        if (!onGround) return sprinting ? 0.025999999F : 0.02F;
        float speed = (float) entity.getAttributeValue(Attributes.MOVEMENT_SPEED);
        AttributeInstance attr = entity.getAttribute(Attributes.MOVEMENT_SPEED);
        if (sprinting && attr != null && !attr.hasModifier(SPRINTING_MODIFIER_ID)) speed *= 1.3F;
        float friction = blockFrictionBelow(entity.level(), entity.position(),
                (float) entity.getAttributeValue(Attributes.FRICTION_MODIFIER));
        return friction > 0.6 ? speed * (0.21600002F / (friction * friction * friction)) : speed;
    }

    /** Horizontal velocity multiplier applied at the end of a normal tick in this state. */
    public static float horizontalDrag(LivingEntity entity, Vec3 position, boolean onGround) {
        float airDrag = computeModifiedFriction(0.91F, (float) entity.getAttributeValue(Attributes.AIR_DRAG_MODIFIER));
        if (!onGround) return airDrag;
        return blockFrictionBelow(entity.level(), position, (float) entity.getAttributeValue(Attributes.FRICTION_MODIFIER)) * airDrag;
    }

    // ---------------------------------------------------------------- tick

    public void tick() {
        if (noJumpDelay > 0) noJumpDelay--;

        // LivingEntity.aiStep: tiny-velocity cutoff (player branch).
        double dx = vel.x, dy = vel.y, dz = vel.z;
        if (vel.horizontalDistanceSqr() < 9.0E-6) {
            dx = 0.0;
            dz = 0.0;
        }
        if (Math.abs(dy) < 0.003) dy = 0.0;
        vel = new Vec3(dx, dy, dz);

        boolean inWater = isInFluid(true);
        boolean inLava = !inWater && isInFluid(false);

        if (input.jump) {
            if (inWater || inLava) {
                if (onGround && !inLava && fluidHeight(true) <= 0.4) {
                    tryJump();
                } else {
                    vel = vel.add(0.0, 0.04F, 0.0);
                }
            } else {
                tryJump();
            }
        } else {
            noJumpDelay = 0;
        }

        if (fallFlying && (onGround || inWater || inLava)) fallFlying = false;

        // Players hold turns for a while but level out of dives/climbs quickly.
        yRot += input.yawRate;
        input.yawRate *= 0.95F;
        xRot = Math.clamp(xRot + input.pitchRate, -90.0F, 90.0F);
        input.pitchRate *= 0.85F;

        // FireworkRocketEntity.tick: each attached rocket pushes once per tick.
        for (int i = 0; i < input.fireworks.length; i++) {
            if (input.fireworks[i] <= 0) continue;
            input.fireworks[i]--;
            if (!fallFlying) continue;
            Vec3 look = Vec3.directionFromRotation(xRot, yRot);
            vel = vel.add(
                    look.x * 0.1 + (look.x * 1.5 - vel.x) * 0.5,
                    look.y * 0.1 + (look.y * 1.5 - vel.y) * 0.5,
                    look.z * 0.1 + (look.z * 1.5 - vel.z) * 0.5);
        }

        // Player.travel: swimming pitch steering.
        if (swimming && inWater) {
            double lookY = Vec3.directionFromRotation(xRot, yRot).y;
            double mult = lookY < -0.2 ? 0.085 : 0.06;
            if (lookY <= 0.0 || input.jump
                    || !level.getFluidState(BlockPos.containing(pos.x, pos.y + 1.0 - 0.1, pos.z)).isEmpty()) {
                vel = vel.add(0.0, (lookY - vel.y) * mult, 0.0);
            }
        }

        if (inWater) travelInWater();
        else if (inLava) travelInLava();
        else if (fallFlying) travelFallFlying();
        else travelInAir();
    }

    private void tryJump() {
        if (!onGround || noJumpDelay != 0) return;
        float jumpPower = jumpStrength * blockJumpFactor() + jumpBoost;
        if (jumpPower <= 1.0E-5F) return;
        vel = new Vec3(vel.x, Math.max(jumpPower, vel.y), vel.z);
        if (sprinting) {
            float angle = yRot * (float) (Math.PI / 180.0);
            vel = vel.add(-Mth.sin(angle) * 0.2, 0.0, Mth.cos(angle) * 0.2);
        }
        noJumpDelay = 10;
    }

    // ---------------------------------------------------------------- travel modes

    private void travelInAir() {
        float blockFriction = onGround ? blockFrictionBelow(level, pos, frictionModifier) : 1.0F;
        float speed = onGround
                ? (blockFriction > 0.6 ? walkSpeed * (0.21600002F / (blockFriction * blockFriction * blockFriction)) : walkSpeed)
                : (sprinting ? 0.025999999F : 0.02F);
        moveRelative(speed);
        move(vel);

        double movementY = vel.y;
        if (levitation != null) {
            movementY += (0.05 * (levitation.getAmplifier() + 1) - vel.y) * 0.2;
        } else {
            movementY -= effectiveGravity();
        }

        float airDrag = computeModifiedFriction(0.91F, airDragModifier);
        float friction = blockFriction * airDrag;
        float verticalFriction = computeModifiedFriction(0.98F, airDragModifier);
        vel = new Vec3(vel.x * friction, movementY * verticalFriction, vel.z * friction);
    }

    private void travelFallFlying() {
        vel = updateFallFlyingMovement(vel);
        move(vel);
    }

    private Vec3 updateFallFlyingMovement(Vec3 movement) {
        Vec3 lookAngle = Vec3.directionFromRotation(xRot, yRot);
        float leanAngle = xRot * (float) (Math.PI / 180.0);
        double lookHorLength = Math.sqrt(lookAngle.x * lookAngle.x + lookAngle.z * lookAngle.z);
        double moveHorLength = movement.horizontalDistance();
        double g = effectiveGravity();
        double liftForce = Mth.square(Math.cos(leanAngle));
        movement = movement.add(0.0, g * (-1.0 + liftForce * 0.75), 0.0);
        if (movement.y < 0.0 && lookHorLength > 0.0) {
            double convert = movement.y * -0.1 * liftForce;
            movement = movement.add(lookAngle.x * convert / lookHorLength, convert, lookAngle.z * convert / lookHorLength);
        }
        if (leanAngle < 0.0F && lookHorLength > 0.0) {
            double convert = moveHorLength * -Mth.sin(leanAngle) * 0.04;
            movement = movement.add(-lookAngle.x * convert / lookHorLength, convert * 3.2, -lookAngle.z * convert / lookHorLength);
        }
        if (lookHorLength > 0.0) {
            movement = movement.add(
                    (lookAngle.x / lookHorLength * moveHorLength - movement.x) * 0.1, 0.0,
                    (lookAngle.z / lookHorLength * moveHorLength - movement.z) * 0.1);
        }
        return movement.multiply(0.99F, 0.98F, 0.99F);
    }

    private void travelInWater() {
        boolean isFalling = vel.y <= 0.0;
        double g = effectiveGravity();
        float slowDown = sprinting ? 0.9F : 0.8F;
        float speed = 0.02F;
        float waterWalker = waterMovementEfficiency;
        if (!onGround) waterWalker *= 0.5F;
        if (waterWalker > 0.0F) {
            slowDown += (0.54600006F - slowDown) * waterWalker;
            speed += (walkSpeed - speed) * waterWalker;
        }
        if (dolphinsGrace) slowDown = 0.96F;

        moveRelative(speed);
        move(vel);
        vel = fluidFallingAdjusted(g, isFalling, vel.multiply(slowDown, 0.8F, slowDown));
    }

    private void travelInLava() {
        boolean isFalling = vel.y <= 0.0;
        double g = effectiveGravity();
        moveRelative(0.02F);
        move(vel);
        if (fluidHeight(false) <= 0.4) {
            vel = fluidFallingAdjusted(g, isFalling, vel.multiply(0.5, 0.8F, 0.5));
        } else {
            vel = vel.scale(0.5);
        }
        if (g != 0.0) vel = vel.add(0.0, -g / 4.0, 0.0);
    }

    private Vec3 fluidFallingAdjusted(double g, boolean isFalling, Vec3 movement) {
        if (g == 0.0 || sprinting) return movement;
        double yd;
        if (isFalling && Math.abs(movement.y - 0.005) >= 0.003 && Math.abs(movement.y - g / 16.0) < 0.003) {
            yd = -0.003;
        } else {
            yd = movement.y - g / 16.0;
        }
        return new Vec3(movement.x, yd, movement.z);
    }

    private double effectiveGravity() {
        return vel.y <= 0.0 && slowFalling ? Math.min(gravity, 0.01) : gravity;
    }

    private void moveRelative(float speed) {
        Vec3 wish = input.wish;
        double lenSqr = wish.lengthSqr();
        if (lenSqr < 1.0E-7) return;
        Vec3 accel = (lenSqr > 1.0 ? wish.normalize() : wish).scale(speed);
        vel = vel.add(accel.x, 0.0, accel.z);
    }

    // ---------------------------------------------------------------- Entity.move

    private void move(Vec3 delta) {
        updateStuckMultiplier();
        if (stuckSpeedMultiplier.lengthSqr() > 1.0E-7) {
            delta = delta.multiply(stuckSpeedMultiplier);
            stuckSpeedMultiplier = Vec3.ZERO;
            vel = Vec3.ZERO;
        }

        delta = maybeBackOffFromEdge(delta);
        Vec3 movement = collide(delta);
        pos = pos.add(movement);

        boolean xCollision = !Mth.equal(delta.x, movement.x);
        boolean zCollision = !Mth.equal(delta.z, movement.z);
        horizontalCollision = xCollision || zCollision;
        boolean verticalCollision = delta.y != movement.y;
        boolean verticalCollisionBelow = verticalCollision && delta.y < 0.0;
        if (Math.abs(delta.y) > 0.0) onGround = verticalCollisionBelow;

        // Players have zero bounciness: collided horizontal axes are zeroed.
        if (xCollision) vel = new Vec3(0.0, vel.y, vel.z);
        if (zCollision) vel = new Vec3(vel.x, vel.y, 0.0);

        if (verticalCollision) {
            BlockState landedOn = level.getBlockState(BlockPos.containing(pos.x, pos.y - 0.2, pos.z));
            if (verticalCollisionBelow && !sneaking && landedOn.getBlock() instanceof SlimeBlock) {
                if (vel.y < 0.0) vel = new Vec3(vel.x, -vel.y, vel.z);
            } else if (verticalCollisionBelow && !sneaking && landedOn.getBlock() instanceof BedBlock) {
                if (vel.y < 0.0) vel = new Vec3(vel.x, -vel.y * 0.66F, vel.z);
            } else {
                vel = new Vec3(vel.x, 0.0, vel.z);
            }
        }

        if (onGround && !sneaking) {
            BlockState on = level.getBlockState(BlockPos.containing(pos.x, pos.y - 0.2, pos.z));
            if (on.getBlock() instanceof SlimeBlock) {
                double absDeltaY = Math.abs(vel.y);
                if (absDeltaY < 0.1) {
                    double scale = 0.4 + absDeltaY * 0.2;
                    vel = vel.multiply(scale, 1.0, scale);
                }
            }
        }

        float speedFactor = blockSpeedFactor();
        vel = vel.multiply(speedFactor, 1.0, speedFactor);
    }

    private void updateStuckMultiplier() {
        AABB box = box().deflate(1.0E-7);
        BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
        BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            BlockState state = level.getBlockState(p);
            if (state.is(Blocks.COBWEB)) {
                stuckSpeedMultiplier = entity.hasEffect(MobEffects.WEAVING) ? new Vec3(0.5, 0.25, 0.5) : new Vec3(0.25, 0.05F, 0.25);
                return;
            }
            if (state.is(Blocks.SWEET_BERRY_BUSH)) {
                stuckSpeedMultiplier = new Vec3(0.8F, 0.75, 0.8F);
                return;
            }
            if (state.is(Blocks.POWDER_SNOW)) {
                stuckSpeedMultiplier = new Vec3(0.9F, 1.5, 0.9F);
                return;
            }
        }
    }

    private Vec3 maybeBackOffFromEdge(Vec3 delta) {
        if (delta.y > 0.0 || !sneaking || !onGround) return delta;
        double maxDownStep = stepHeight;
        double deltaX = delta.x;
        double deltaZ = delta.z;
        double stepX = Math.signum(deltaX) * 0.05;
        double stepZ = Math.signum(deltaZ) * 0.05;

        while (deltaX != 0.0 && canFallAtLeast(deltaX, 0.0, maxDownStep)) {
            if (Math.abs(deltaX) <= 0.05) {
                deltaX = 0.0;
                break;
            }
            deltaX -= stepX;
        }
        while (deltaZ != 0.0 && canFallAtLeast(0.0, deltaZ, maxDownStep)) {
            if (Math.abs(deltaZ) <= 0.05) {
                deltaZ = 0.0;
                break;
            }
            deltaZ -= stepZ;
        }
        while (deltaX != 0.0 && deltaZ != 0.0 && canFallAtLeast(deltaX, deltaZ, maxDownStep)) {
            if (Math.abs(deltaX) <= 0.05) deltaX = 0.0;
            else deltaX -= stepX;
            if (Math.abs(deltaZ) <= 0.05) deltaZ = 0.0;
            else deltaZ -= stepZ;
        }
        return new Vec3(deltaX, delta.y, deltaZ);
    }

    private boolean canFallAtLeast(double deltaX, double deltaZ, double minHeight) {
        AABB b = box();
        return level.noCollision(entity, new AABB(
                b.minX + 1.0E-7 + deltaX, b.minY - minHeight - 1.0E-7, b.minZ + 1.0E-7 + deltaZ,
                b.maxX - 1.0E-7 + deltaX, b.minY, b.maxZ - 1.0E-7 + deltaZ));
    }

    /** Port of Entity.collide, including the multi-candidate step-up search. */
    private Vec3 collide(Vec3 movement) {
        AABB aabb = box();
        Vec3 movementStep = movement.lengthSqr() == 0.0
                ? movement
                : collideWithShapes(movement, aabb, colliders(aabb.expandTowards(movement)));
        boolean xCollision = movement.x != movementStep.x;
        boolean yCollision = movement.y != movementStep.y;
        boolean zCollision = movement.z != movementStep.z;
        boolean onGroundAfterCollision = yCollision && movement.y < 0.0;

        if (stepHeight > 0.0F && (onGroundAfterCollision || onGround) && (xCollision || zCollision)) {
            AABB groundedAABB = onGroundAfterCollision ? aabb.move(0.0, movementStep.y, 0.0) : aabb;
            AABB stepUpAABB = groundedAABB.expandTowards(movement.x, stepHeight, movement.z);
            if (!onGroundAfterCollision) stepUpAABB = stepUpAABB.expandTowards(0.0, -1.0E-5F, 0.0);

            List<VoxelShape> colliders = colliders(stepUpAABB);
            float stepHeightToSkip = (float) movementStep.y;
            for (float candidate : candidateStepUpHeights(groundedAABB, colliders, stepHeight, stepHeightToSkip)) {
                Vec3 stepFromGround = collideWithShapes(new Vec3(movement.x, candidate, movement.z), groundedAABB, colliders);
                if (stepFromGround.horizontalDistanceSqr() > movementStep.horizontalDistanceSqr()) {
                    double distanceToGround = aabb.minY - groundedAABB.minY;
                    return stepFromGround.subtract(0.0, distanceToGround, 0.0);
                }
            }
        }
        return movementStep;
    }

    private List<VoxelShape> colliders(AABB area) {
        return Entity.collectAllColliders(entity, level, area);
    }

    private static float[] candidateStepUpHeights(AABB box, List<VoxelShape> colliders, float maxStepHeight, float stepHeightToSkip) {
        TreeSet<Float> candidates = new TreeSet<>();
        for (VoxelShape collider : colliders) {
            for (double coord : collider.getCoords(Direction.Axis.Y)) {
                float relative = (float) (coord - box.minY);
                if (relative < 0.0F || relative == stepHeightToSkip) continue;
                if (relative > maxStepHeight) break;
                candidates.add(relative);
            }
        }
        float[] out = new float[candidates.size()];
        int i = 0;
        for (float f : candidates) out[i++] = f;
        return out;
    }

    private static Vec3 collideWithShapes(Vec3 movement, AABB box, List<VoxelShape> shapes) {
        if (shapes.isEmpty()) return movement;
        Vec3 resolved = Vec3.ZERO;
        for (Direction.Axis axis : Direction.axisStepOrder(movement)) {
            double axisMovement = movement.get(axis);
            if (axisMovement != 0.0) {
                double collision = Shapes.collide(axis, box.move(resolved), shapes, axisMovement);
                resolved = resolved.with(axis, collision);
            }
        }
        return resolved;
    }

    // ---------------------------------------------------------------- block / fluid queries

    private static float computeModifiedFriction(float friction, float modifier) {
        return Math.clamp(1.0F - (1.0F - friction) * modifier, 0.0F, 1.0F);
    }

    private static float blockFrictionBelow(Level level, Vec3 position, float frictionModifier) {
        BlockPos below = BlockPos.containing(position.x, position.y - 0.500001, position.z);
        return computeModifiedFriction(level.getBlockState(below).getBlock().getFriction(), frictionModifier);
    }

    private float blockSpeedFactor() {
        BlockState here = level.getBlockState(BlockPos.containing(pos));
        float factor = here.getBlock().getSpeedFactor();
        if (!here.is(Blocks.WATER) && !here.is(Blocks.BUBBLE_COLUMN) && factor == 1.0F) {
            factor = level.getBlockState(BlockPos.containing(pos.x, pos.y - 0.500001, pos.z)).getBlock().getSpeedFactor();
        }
        return Mth.lerp(movementEfficiency, factor, 1.0F);
    }

    private float blockJumpFactor() {
        float here = level.getBlockState(BlockPos.containing(pos)).getBlock().getJumpFactor();
        float below = level.getBlockState(BlockPos.containing(pos.x, pos.y - 0.500001, pos.z)).getBlock().getJumpFactor();
        return here == 1.0F ? below : here;
    }

    private boolean isInFluid(boolean water) {
        return fluidHeight(water) > 0.0;
    }

    /** Depth of the given fluid above the bottom of the simulated box (0 if not in it). */
    private double fluidHeight(boolean water) {
        AABB box = box().deflate(0.001);
        int minX = Mth.floor(box.minX), maxX = Mth.ceil(box.maxX);
        int minY = Mth.floor(box.minY), maxY = Mth.ceil(box.maxY);
        int minZ = Mth.floor(box.minZ), maxZ = Mth.ceil(box.maxZ);
        double best = 0.0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                for (int z = minZ; z < maxZ; z++) {
                    p.set(x, y, z);
                    FluidState fluid = level.getFluidState(p);
                    if (fluid.isEmpty() || !fluid.is(water ? FluidTags.WATER : FluidTags.LAVA)) continue;
                    double top = y + fluid.getHeight(level, p);
                    if (top >= box.minY) best = Math.max(best, top - box.minY);
                }
            }
        }
        return best;
    }
}
