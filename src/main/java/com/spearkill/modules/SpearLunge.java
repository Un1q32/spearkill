//Written by etianl (Lunge mode) and Kimtaeho (Blink mode)
//Kimtaeho: https://github.com/needitem
//etianl: https://github.com/etianl
package com.spearkill.modules;

import com.spearkill.physics.FlightPathfinder;
import com.spearkill.physics.TargetMotionTracker;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.*;

public class SpearLunge extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgBlink = settings.createGroup("Blink Options");
    private final SettingGroup sgLunge = settings.createGroup("Lunge Options");
    private final SettingGroup sgBlinkLunge = settings.createGroup("Blink Lunge Options");

    public enum Mode {
        Lunge,
        Blink
    }
    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
            .name("Mode")
            .description("Lunge=velocity boost, Blink=packet delay.")
            .defaultValue(Mode.Lunge)
            .build()
    );
    public final Setting<Double> maxrange = sgGeneral.add(new DoubleSetting.Builder()
            .name("Max Targeting Range")
            .description("How far in blocks that entities can still be targeted.")
            .defaultValue(256)
            .min(0)
            .sliderRange(0, 512)
            .build()
    );
    public enum TargetListMode {
        Whitelist,
        Blacklist
    }
    private final Setting<TargetListMode> targetListMode = sgGeneral.add(new EnumSetting.Builder<TargetListMode>()
            .name("Target List Mode")
            .description("Whitelist = only target these entities, Blacklist = don't target these entities")
            .defaultValue(TargetListMode.Blacklist)
            .build()
    );
    private final Setting<Set<EntityType<?>>> targetEntities = sgGeneral.add(new EntityTypeListSetting.Builder()
            .name("Target Entities")
            .description("Entities to whitelist/blacklist")
            .onlyAttackable()
            .build()
    );
    private final Setting<Boolean> ignorefriends = sgGeneral.add(new BoolSetting.Builder()
            .name("Ignore Friends")
            .description("Do not Spear Kill friends.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Boolean> blinkLunge = sgBlinkLunge.add(new BoolSetting.Builder()
            .name("Blink+Lunge")
            .description("Combine Blink mode with velocity based lunging.")
            .defaultValue(false)
            .visible(() -> mode.get() == Mode.Blink)
            .build()
    );
    private final Setting<Double> blinkLungeStrength = sgBlinkLunge.add(new DoubleSetting.Builder()
            .name("Lunge Strength")
            .description("Velocity applied towards target")
            .defaultValue(1.0)
            .min(0.1)
            .sliderRange(0.1, 2.0)
            .visible(() -> mode.get() == Mode.Blink && blinkLunge.get())
            .build()
    );
    private final Setting<Integer> blinkLungeTicks = sgBlinkLunge.add(new IntSetting.Builder()
            .name("Lunge Delay")
            .description("Ticks to charge before lunging")
            .defaultValue(15)
            .min(1)
            .sliderRange(1, 30)
            .visible(() -> mode.get() == Mode.Blink && blinkLunge.get())
            .build()
    );

    private final Setting<Double> flushRange = sgBlink.add(new DoubleSetting.Builder()
            .name("Flush Range")
            .description("Distance to target when flush occurs (blocks)")
            .defaultValue(3.0)
            .min(1.0)
            .sliderRange(1.0, 10.0)
            .visible(() -> mode.get() == Mode.Blink)
            .build());
    private final Setting<Double> maxflushRange = sgBlink.add(new DoubleSetting.Builder()
            .name("Force Flush Distance")
            .description("Distance to force a flush")
            .defaultValue(9.5)
            .min(1.0)
            .sliderRange(1.0, 20.0)
            .visible(() -> mode.get() == Mode.Blink && !blinkLunge.get())
            .build());
    private final Setting<Boolean> blinkAimbot = sgBlink.add(new BoolSetting.Builder()
            .name("Aimbot")
            .description("Lock on to target")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Blink)
            .build()
    );
    private final Setting<Double> blinkDistanceBoost = sgBlink.add(new DoubleSetting.Builder()
            .name("Distance Boost")
            .description("Extra blocks to add to start position (extends the travel distance)")
            .defaultValue(0.0)
            .min(0.0)
            .sliderRange(0.0, 10.0)
            .visible(() -> mode.get() == Mode.Blink)
            .build()
    );

    public enum lungeMode {
        DirectionBased,
        FromAbove,
        Auto_FromAboveFirst
    }
    private final Setting<lungeMode> LungeDirectionMode = sgLunge.add(new EnumSetting.Builder<lungeMode>()
            .name("Lunge Direction")
            .description("DirectionBased = toward look direction, FromAbove = Stab from above, Auto_FromAboveFirst = Stab from above, unless the above position or path to target from above position is invalid.")
            .defaultValue(lungeMode.FromAbove)
            .build()
    );
    private final Setting<Double> aboveHeight = sgLunge.add(new DoubleSetting.Builder()
            .name("Above Height")
            .description("Blocks above target center.")
            .defaultValue(10.0)
            .min(5)
            .sliderRange(5, 50)
            .visible(() -> mode.get() == Mode.Lunge && (LungeDirectionMode.get() == lungeMode.FromAbove || LungeDirectionMode.get() == lungeMode.Auto_FromAboveFirst))
            .build()
    );
    private final Setting<Double> aboveHeightdistance = sgLunge.add(new DoubleSetting.Builder()
            .name("Above Height Trigger Distance")
            .description("If within this distance of the above target position, start the lunge toward the target.")
            .defaultValue(3.0)
            .min(1)
            .sliderRange(1, 10)
            .visible(() -> mode.get() == Mode.Lunge && (LungeDirectionMode.get() == lungeMode.FromAbove || LungeDirectionMode.get() == lungeMode.Auto_FromAboveFirst))
            .build()
    );
    private final Setting<Boolean> checkdistanceinvalid = sgLunge.add(new BoolSetting.Builder()
            .name("Trigger Distance Validition")
            .description("Checks if the area around the above position is valid with using a radius of Above Height Trigger Distance.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge && LungeDirectionMode.get() == lungeMode.Auto_FromAboveFirst)
            .build()
    );
    public final Setting<Double> getLungeStrength = sgLunge.add(new DoubleSetting.Builder()
            .name("SpearVelocity")
            .description("The amount of velocity applied to the player, in the direction of the target.")
            .defaultValue(5)
            .min(0)
            .sliderRange(1, 10)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<Boolean> pathfinding = sgLunge.add(new BoolSetting.Builder()
            .name("Pathfinding")
            .description("If the straight flight to the target or to the above point is blocked, path around obstacles instead of flying into them. FromAbove also falls back to this when the above approach is blocked.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<Integer> pathfindingMaxNodes = sgLunge.add(new IntSetting.Builder()
            .name("Pathfinding Max Nodes")
            .description("Search budget per path. Higher finds longer detours but costs more per search.")
            .defaultValue(4000)
            .min(200)
            .sliderRange(500, 20000)
            .visible(() -> mode.get() == Mode.Lunge && pathfinding.get())
            .build()
    );
    private final Setting<Boolean> renderFlightPath = sgLunge.add(new BoolSetting.Builder()
            .name("Render Flight Path")
            .description("Draw the path the lunge is following around obstacles.")
            .defaultValue(false)
            .visible(() -> mode.get() == Mode.Lunge && pathfinding.get())
            .build()
    );
    private final Setting<SettingColor> flightPathColor = sgLunge.add(new ColorSetting.Builder()
            .name("Flight Path Color")
            .description("Color of the rendered flight path.")
            .defaultValue(new SettingColor(80, 200, 255, 220))
            .visible(() -> mode.get() == Mode.Lunge && pathfinding.get() && renderFlightPath.get())
            .build()
    );
    private final Setting<Boolean> stop = sgLunge.add(new BoolSetting.Builder()
            .name("Stop on target")
            .description("Stops the lunge when you reach the target.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    public final Setting<Double> stopDistance = sgLunge.add(new DoubleSetting.Builder()
            .name("Stop Distance")
            .description("Distance between your hitbox and the entities hitbox to attempt to stop at.")
            .defaultValue(2)
            .min(0)
            .sliderRange(0, 10)
            .visible(() -> stop.get() && mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<Boolean> reengage = sgLunge.add(new BoolSetting.Builder()
            .name("Re-engage")
            .description("If the target is still alive after a pass, or you start too close, back off and lunge again.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<Double> retreatDistance = sgLunge.add(new DoubleSetting.Builder()
            .name("Retreat Distance")
            .description("Distance to back away to before re-engaging.")
            .defaultValue(8.0)
            .min(3.0)
            .sliderRange(3.0, 20.0)
            .visible(() -> mode.get() == Mode.Lunge && reengage.get())
            .build()
    );
    private final Setting<Double> retreatSpeed = sgLunge.add(new DoubleSetting.Builder()
            .name("Retreat Speed")
            .description("Speed used while backing away for another pass.")
            .defaultValue(10.0)
            .min(1.0)
            .sliderRange(1.0, 10.0)
            .visible(() -> mode.get() == Mode.Lunge && reengage.get())
            .build()
    );
    private final Setting<Integer> reengageDelay = sgLunge.add(new IntSetting.Builder()
            .name("Re-engage Delay")
            .description("Ticks to wait after backing off before lunging again.")
            .defaultValue(0)
            .min(0)
            .sliderRange(0, 40)
            .visible(() -> mode.get() == Mode.Lunge && reengage.get())
            .build()
    );
    private final Setting<Double> targetPrediction = sgLunge.add(new DoubleSetting.Builder()
            .name("Target Prediction")
            .description("How far to lead moving targets, as a fraction of the estimated lunge travel time. 0 = no lead.")
            .defaultValue(1.0)
            .min(0.0)
            .sliderRange(0.0, 2.0)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    public enum PredictionEngine {
        Linear,
        Physics
    }
    private final Setting<Double> leadFalloff = sgLunge.add(new DoubleSetting.Builder()
            .name("Lead Falloff")
            .description("Within this distance of the target the lead fades linearly to zero, so the final approach is a direct chase. 0 = always full lead.")
            .defaultValue(4.0)
            .min(0.0)
            .sliderRange(0.0, 16.0)
            .visible(() -> mode.get() == Mode.Lunge && targetPrediction.get() > 0.0)
            .build()
    );
    private final Setting<Double> hitboxAimRange = sgLunge.add(new DoubleSetting.Builder()
            .name("Hitbox Aim Range")
            .description("Within this distance, look at the target's actual hitbox instead of the lead point, so the stab lands. You still fly toward the lead point. 0 = always look at the lead point.")
            .defaultValue(4.0)
            .min(0.0)
            .sliderRange(0.0, 16.0)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<PredictionEngine> predictionEngine = sgLunge.add(new EnumSetting.Builder<PredictionEngine>()
            .name("Prediction Engine")
            .description("Linear = extrapolate observed velocity. Physics = simulate the target tick by tick with the vanilla 26.3 movement engine (friction, gravity, jumps, elytra, fireworks, fluids, collisions).")
            .defaultValue(PredictionEngine.Physics)
            .visible(() -> mode.get() == Mode.Lunge && targetPrediction.get() > 0.0)
            .build()
    );
    private final Setting<Integer> predictionTicks = sgLunge.add(new IntSetting.Builder()
            .name("Prediction Ticks")
            .description("How many ticks ahead the physics engine simulates when searching for an intercept.")
            .defaultValue(30)
            .min(1)
            .sliderRange(5, 60)
            .visible(() -> mode.get() == Mode.Lunge && targetPrediction.get() > 0.0 && predictionEngine.get() == PredictionEngine.Physics)
            .build()
    );
    private final Setting<Integer> pingCompensation = sgLunge.add(new IntSetting.Builder()
            .name("Ping Compensation")
            .description("Simulate the target further ahead by this % of your ping. What you see is half a ping old and your lunge lands half a ping later, so 100% covers the full round trip.")
            .defaultValue(100)
            .min(0)
            .sliderRange(0, 200)
            .visible(() -> mode.get() == Mode.Lunge && targetPrediction.get() > 0.0 && predictionEngine.get() == PredictionEngine.Physics)
            .build()
    );
    private final Setting<Boolean> renderPrediction = sgLunge.add(new BoolSetting.Builder()
            .name("Render Prediction")
            .description("Draw the simulated target path and the chosen intercept point.")
            .defaultValue(false)
            .visible(() -> mode.get() == Mode.Lunge && targetPrediction.get() > 0.0 && predictionEngine.get() == PredictionEngine.Physics)
            .build()
    );
    private final Setting<SettingColor> predictionColor = sgLunge.add(new ColorSetting.Builder()
            .name("Prediction Color")
            .description("Color of the rendered prediction path.")
            .defaultValue(new SettingColor(255, 80, 80, 200))
            .visible(() -> mode.get() == Mode.Lunge && renderPrediction.get() && predictionEngine.get() == PredictionEngine.Physics)
            .build()
    );
    private final Setting<Boolean> elytraHandling = sgLunge.add(new BoolSetting.Builder()
            .name("Elytra Handling")
            .description("Chase fall-flying players directly. With the Linear engine the lateral lead is also capped at 1 block. Other targets keep your configured Lunge Direction.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge)
            .build()
    );
    private final Setting<Boolean> fromAboveFallProtection = sgLunge.add(new BoolSetting.Builder()
            .name("FromAbove Fall Protection")
            .description("Caps the FromAbove descent and resets fall distance so dives do not cause fall damage. Disable for full-speed dives with normal fall damage.")
            .defaultValue(true)
            .visible(() -> mode.get() == Mode.Lunge
                    && (LungeDirectionMode.get() == lungeMode.FromAbove || LungeDirectionMode.get() == lungeMode.Auto_FromAboveFirst))
            .build()
    );
    private final Setting<Integer> getreadyticksModifier = sgLunge.add(new IntSetting.Builder()
            .name("Lunge Delay Modifier")
            .description("Wait % amount of time until spear is ready before lunge.")
            .defaultValue(100)
            .min(0)
            .sliderRange(0, 100)
            .visible(() -> mode.get() == Mode.Lunge)
            .build());

    private final List<ServerboundMovePlayerPacket> packets = new ArrayList<>();
    private boolean isBlinking = false;
    private boolean isFlushing = false;
    private Vec3 startPos = null;
    private boolean wasCharging = false;
    private double lastTargetDistance = Double.MAX_VALUE;
    private boolean wasApproaching = false;
    private Entity killtarget;
    private int blinkChargeTicks = 0;
    private int flushCooldown = 0;
    private boolean firstPhase = false;
    private Vec3 aboveTargetPos = null;
    private Vec3 lastTargetPos = null;
    private Vec3 targetVelocity = Vec3.ZERO;
    private int lastTargetTick = -1;
    private int trackedTargetId = -1;
    private boolean retreating = false;
    private int retreatTicks = 0;
    private boolean fromAboveFallGuard = false;
    private final TargetMotionTracker motionTracker = new TargetMotionTracker();
    private List<Vec3> renderPath = null;
    private Vec3 renderIntercept = null;
    private List<Vec3> flightPath = null;
    private int flightPathIndex = 0;
    private int flightPathTick = -1000;
    private Vec3 flightPathGoal = null;
    private int steerTick = -1;
    private Vec3 steerVelocity = null;
    private static final double FROM_ABOVE_MAX_FALL_STEP = 2.5;

    public SpearLunge() {
        super(Categories.Combat, "spear-lunge", "Increases spear damage with a lunge. Ported from Trouser-Streak SpearKill.", "spearlunge");
    }

    @Override
    public void onActivate() {
        resetState();
    }

    @Override
    public void onDeactivate() {
        flushPackets();
        resetState();
    }

    private void resetState() {
        synchronized (packets) {
            packets.clear();
        }
        isBlinking = false;
        isFlushing = false;
        startPos = null;
        wasCharging = false;
        lastTargetDistance = Double.MAX_VALUE;
        wasApproaching = false;
        killtarget = null;
        blinkChargeTicks = 0;
        flushCooldown = 0;
        firstPhase = false;
        aboveTargetPos = null;
        lastTargetPos = null;
        targetVelocity = Vec3.ZERO;
        lastTargetTick = -1;
        trackedTargetId = -1;
        retreating = false;
        retreatTicks = 0;
        fromAboveFallGuard = false;
        motionTracker.reset();
        renderPath = null;
        renderIntercept = null;
        clearFlightPath();
    }

    private void clearFlightPath() {
        flightPath = null;
        flightPathIndex = 0;
        flightPathTick = -1000;
        flightPathGoal = null;
        steerTick = -1;
        steerVelocity = null;
    }

    private boolean isUsingSpear() {
        if (mc.player == null) return false;
        String itemName = mc.player.getUseItem().getItem().toString().toLowerCase();
        return itemName.contains("spear");
    }

    private boolean currentlyCharging = false;
    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;

        currentlyCharging = isUsingSpear();

        if (mode.get() == Mode.Lunge) {
            if (killtarget instanceof LivingEntity living && living.isAlive()) {
                motionTracker.observe(living, mc.player.tickCount);
            }
            handleFromAboveFall();
            if (currentlyCharging && retreating) {
                handleReengage();
            } else if (!currentlyCharging) {
                retreating = false;
                retreatTicks = 0;
            }
            return;
        }

        fromAboveFallGuard = false;

        if (currentlyCharging) {
            blinkChargeTicks++;
            if (killtarget == null || !killtarget.isAlive() || !canSeeTarget(killtarget)) {
                killtarget = target();
                lastTargetDistance = killtarget != null ? mc.player.distanceTo(killtarget) : Double.MAX_VALUE;
                wasApproaching = false;
            }
        } else {
            blinkChargeTicks = 0;
            killtarget = null;
            lastTargetDistance = Double.MAX_VALUE;
            wasApproaching = false;
        }

        if (flushCooldown > 0) {
            flushCooldown--;
        }

        if (currentlyCharging && !wasCharging) {
            startBlink();
        }

        if (!currentlyCharging && wasCharging) {
            if (isBlinking) {
                if (killtarget != null) {
                    rotateToTarget(killtarget);
                }
                flushPackets();
                isBlinking = false;
                startPos = null;
            }
        }

        wasCharging = currentlyCharging;

        if (isBlinking && killtarget != null && currentlyCharging) {
            double currentDistance = mc.player.distanceTo(killtarget);
            boolean isApproaching = currentDistance < lastTargetDistance;
            boolean shouldFlush = false;

            if (currentDistance <= flushRange.get()) {
                shouldFlush = true;
            } else if (wasApproaching && !isApproaching && currentDistance < 8.0) {
                shouldFlush = true;
            } else if (!blinkLunge.get() && startPos != null && new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ()).distanceTo(startPos) >= maxflushRange.get()) {
                // Only force flush when NOT using blink lunge
                flushPackets();
                startBlink();
            }

            if (shouldFlush) {
                rotateToTarget(killtarget);
                flushPackets();

                // Set cooldown to stop lunge temporarily after flush
                if (blinkLunge.get()) {
                    flushCooldown = blinkLungeTicks.get();  // Wait same amount as lunge delay before lunging again
                }

                // Restart blink for continuous damage
                isBlinking = true;
                startPos = new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ());
                synchronized (packets) {
                    packets.clear();
                }
                lastTargetDistance = mc.player.distanceTo(killtarget);
                wasApproaching = false;
            } else {
                lastTargetDistance = currentDistance;
                wasApproaching = isApproaching;
            }
        }
    }
    private void handleReengage() {
        if (killtarget == null || !killtarget.isAlive()) {
            retreating = false;
            retreatTicks = 0;
            return;
        }

        double distance = mc.player.getEyePosition().distanceTo(killtarget.getBoundingBox().getCenter());
        rotateToTarget(killtarget);

        if (distance < retreatDistance.get()) {
            Vec3 center = killtarget.getBoundingBox().getCenter();
            Vec3 away = new Vec3(mc.player.getX() - center.x, 0, mc.player.getZ() - center.z);
            if (away.lengthSqr() > 1.0E-6) {
                mc.player.setSprinting(true);
                mc.player.setDeltaMovement(away.normalize().scale(retreatSpeed.get()));
            } else {
                mc.player.setDeltaMovement(0, 0, 0);
            }
        } else {
            mc.player.setDeltaMovement(0, 0, 0);
        }

        retreatTicks++;
        if ((distance >= retreatDistance.get() && retreatTicks >= reengageDelay.get()) || retreatTicks > 40) {
            retreating = false;
            retreatTicks = 0;
        }
    }

    private void handleFromAboveFall() {
        if (!fromAboveFallProtection.get()) {
            fromAboveFallGuard = false;
            return;
        }
        if (!fromAboveFallGuard || mc.player == null || mc.level == null) return;

        if (mc.player.onGround()) {
            if (!currentlyCharging) fromAboveFallGuard = false;
            return;
        }

        if (mc.player.isFallFlying() || mc.player.getAbilities().flying
                || mc.player.isInWater() || mc.player.isInLava()) {
            fromAboveFallGuard = false;
            return;
        }

        Vec3 velocity = mc.player.getDeltaMovement();
        if (velocity.y < -FROM_ABOVE_MAX_FALL_STEP) {
            mc.player.setDeltaMovement(velocity.x, -FROM_ABOVE_MAX_FALL_STEP, velocity.z);
            velocity = mc.player.getDeltaMovement();
        }

        if (velocity.y < 0.0) {
            // FromAbove dives can move more than three blocks per tick. Reset
            // both sides' fall distance while descending so the landing tick
            // cannot apply fall damage.
            mc.player.fallDistance = 0.0;
            if (mc.player.connection != null) {
                mc.player.connection.send(new ServerboundMovePlayerPacket.StatusOnly(true, false));
            }
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null || mc.level == null) return;

        if (mode.get() == Mode.Lunge) {
            drawPrediction(event);
            drawFlightPath(event);
            if (retreating) return;
            if (currentlyCharging) {
                if (killtarget == null) killtarget = target();
                if (killtarget != null && !killtarget.isAlive()) {
                    if (stop.get()) {
                        mc.player.setDeltaMovement(0, 0, 0);
                        mc.player.setSprinting(false);
                    }
                    killtarget = null;
                    firstPhase = false;
                    aboveTargetPos = null;
                }
                if (killtarget == null || !(killtarget instanceof LivingEntity)) return;
                if (!isValidTarget(killtarget)) return;
                LUNGE();
            } else {
                killtarget = null;
                firstPhase = false;
                aboveTargetPos = null;
                retreating = false;
                retreatTicks = 0;
                clearFlightPath();
            }
            return;
        }

        if (currentlyCharging && blinkAimbot.get() && killtarget != null) {
            rotateToTarget(killtarget);
        }

        // Blink Lunge: Launch towards target after charge delay
        // Stop lunging after flush to allow re-approach for next hit
        if (currentlyCharging && blinkLunge.get() && killtarget != null && flushCooldown == 0) {
            if (blinkChargeTicks >= blinkLungeTicks.get()) {
                rotateToTarget(killtarget);
                Vec3 viewDir = Vec3.directionFromRotation(mc.player.getXRot(), mc.player.getYRot());
                mc.player.setSprinting(true);
                mc.player.setDeltaMovement(viewDir.scale(blinkLungeStrength.get()));
            }
        }
    }

    private void LUNGE() {
        int readyTicks = mc.player.getUsedItemHand() == InteractionHand.MAIN_HAND
                ? getReadyTicks(mc.player.getMainHandItem().getItem())
                : getReadyTicks(mc.player.getOffhandItem().getItem());

        updateTargetVelocity(killtarget);
        if (killtarget instanceof LivingEntity living) motionTracker.observe(living, mc.player.tickCount);
        Vec3 predictedTarget = predictedTargetCenter(killtarget);
        // Movement goes for the lead point; aim switches to the real hitbox up close,
        // because the stab is along the look direction.
        double hitboxDistance = mc.player.getEyePosition().distanceTo(killtarget.getBoundingBox().getCenter());
        if (hitboxDistance <= hitboxAimRange.get()) {
            rotateToTarget(killtarget);
        } else {
            rotateToPoint(predictedTarget);
        }

        if (mc.player.getTicksUsingItem() > readyTicks) {
            AABB playerBox = mc.player.getBoundingBox().inflate(stopDistance.get());
            AABB targetBox = killtarget.getBoundingBox();
            boolean atTarget = playerBox.intersects(targetBox);

            if (atTarget) {
                if (reengage.get() && killtarget.isAlive()) {
                    retreating = true;
                    retreatTicks = 0;
                } else if (stop.get()) {
                    killtarget = null;
                    mc.player.setDeltaMovement(0, 0, 0);
                    mc.player.setSprinting(false);
                }
                firstPhase = false;
                aboveTargetPos = null;
                return;
            }

            double lungeSpeed = getLungeStrength.get();

            if (killtarget == null) return;

            boolean elytraTarget = isElytraTarget(killtarget);
            if (elytraTarget) {
                // FromAbove commits to a one-time point above the target.
                // A fall-flying target leaves that point almost immediately.
                firstPhase = false;
                aboveTargetPos = null;
            }

            lungeMode directionMode = elytraTarget ? lungeMode.DirectionBased : LungeDirectionMode.get();
            if (fromAboveFallProtection.get() && !elytraTarget
                    && (directionMode == lungeMode.FromAbove || directionMode == lungeMode.Auto_FromAboveFirst)) {
                fromAboveFallGuard = true;
            }
            Vec3 velocity;
            if (directionMode == lungeMode.DirectionBased) {
                velocity = flyTo(predictedTarget, lungeSpeed);
            } else {
                if (!firstPhase || aboveTargetPos == null) {
                    aboveTargetPos = new Vec3(predictedTarget.x, predictedTarget.y + aboveHeight.get(), predictedTarget.z);
                    firstPhase = true;
                }

                double distToAbove = mc.player.position().distanceTo(aboveTargetPos);
                boolean radiusCheck = directionMode == lungeMode.Auto_FromAboveFirst && checkdistanceinvalid.get();
                boolean aboveValid = isFromAbovePathValid(aboveTargetPos, killtarget, radiusCheck);

                if (!aboveValid || distToAbove < aboveHeightdistance.get()) {
                    // Above approach is blocked, or we are there: go for the target,
                    // pathing around anything in the way.
                    firstPhase = false;
                    velocity = flyTo(predictedTarget, lungeSpeed);
                } else {
                    velocity = flyTo(aboveTargetPos, lungeSpeed);
                }
            }

            mc.player.setSprinting(true);
            mc.player.setDeltaMovement(velocity);
        }
    }

    /**
     * Velocity toward {@code point}. Flies straight when nothing is in the way
     * (same as before); otherwise follows an A* flight path around obstacles.
     * Steering is worked out once per tick and reused for every frame of it.
     */
    private Vec3 flyTo(Vec3 point, double speed) {
        Vec3 direct = point.subtract(mc.player.position()).normalize().scale(speed);
        if (!pathfinding.get()) {
            clearFlightPath();
            return direct;
        }

        int tick = mc.player.tickCount;
        if (steerTick == tick && steerVelocity != null && flightPathGoal != null && flightPathGoal.distanceTo(point) < 0.5) {
            return steerVelocity;
        }

        FlightPathfinder finder = new FlightPathfinder(mc.level, mc.player);
        Vec3 here = mc.player.getBoundingBox().getCenter();
        Vec3 result;

        if (finder.clearFlight(here, point)) {
            flightPath = null;
            flightPathIndex = 0;
            result = direct;
        } else {
            boolean stale = flightPath == null || flightPath.isEmpty()
                    || flightPathIndex >= flightPath.size()
                    || flightPathGoal == null || flightPathGoal.distanceTo(point) > 2.0
                    || tick - flightPathTick >= 10
                    || !finder.clearFlight(here, flightPath.get(flightPathIndex));
            if (stale && tick != flightPathTick) {
                flightPath = finder.find(here, point, pathfindingMaxNodes.get());
                flightPathIndex = 0;
                flightPathTick = tick;
            }

            if (flightPath == null || flightPath.isEmpty()) {
                result = direct;
            } else {
                // Drop waypoints we've reached or can already see past.
                while (flightPathIndex < flightPath.size() - 1
                        && (here.distanceTo(flightPath.get(flightPathIndex)) < 0.75
                        || finder.clearFlight(here, flightPath.get(flightPathIndex + 1)))) {
                    flightPathIndex++;
                }
                Vec3 toWaypoint = flightPath.get(flightPathIndex).subtract(here);
                double length = toWaypoint.length();
                // Don't overshoot corners: never move further than the next waypoint in one tick.
                result = length < 1.0E-4 ? direct : toWaypoint.scale(Math.min(speed, length) / length);
            }
        }

        flightPathGoal = point;
        steerTick = tick;
        steerVelocity = result;
        return result;
    }

    private void updateTargetVelocity(Entity target) {
        if (mc.player == null || target == null) return;
        int tick = mc.player.tickCount;
        Vec3 pos = target.position();

        if (trackedTargetId != target.getId()) {
            trackedTargetId = target.getId();
            lastTargetPos = pos;
            lastTargetTick = tick;
            targetVelocity = Vec3.ZERO;
            return;
        }

        if (lastTargetPos == null || lastTargetTick < 0) {
            lastTargetPos = pos;
            lastTargetTick = tick;
            targetVelocity = Vec3.ZERO;
            return;
        }

        int elapsed = tick - lastTargetTick;
        if (elapsed <= 0) return;

        Vec3 sample = pos.subtract(lastTargetPos).scale(1.0 / elapsed);
        targetVelocity = targetVelocity.lerp(sample, 0.6);
        lastTargetPos = pos;
        lastTargetTick = tick;
    }

    /** Lead point, with the lead faded out inside Lead Falloff distance. */
    private Vec3 predictedTargetCenter(Entity target) {
        Vec3 center = target.getBoundingBox().getCenter();
        Vec3 predicted = fullLeadTargetCenter(target);
        double falloff = leadFalloff.get();
        if (falloff <= 0.0) return predicted;
        double distance = mc.player.getEyePosition().distanceTo(center);
        double factor = Math.clamp(distance / falloff, 0.0, 1.0);
        return center.add(predicted.subtract(center).scale(factor));
    }

    private Vec3 fullLeadTargetCenter(Entity target) {
        Vec3 center = target.getBoundingBox().getCenter();
        double prediction = targetPrediction.get();
        if (prediction <= 0.0) {
            renderPath = null;
            renderIntercept = null;
            return center;
        }

        Vec3 eye = mc.player.getEyePosition();
        double lungeSpeed = Math.max(getLungeStrength.get(), 0.1);

        if (predictionEngine.get() == PredictionEngine.Physics && target instanceof LivingEntity living) {
            // The physics path already models elytra flight, so its lead is not capped.
            return center.add(physicsLead(living, center, eye, lungeSpeed).scale(prediction));
        }
        renderPath = null;
        renderIntercept = null;

        double distance = eye.distanceTo(center);
        double ticks = Math.min(distance / lungeSpeed, 20.0);

        // Intercept-time lead: account for the target's closing speed rather
        // than assuming the lunge always takes distance / SpearVelocity.
        for (int i = 0; i < 3; i++) {
            Vec3 predicted = center.add(targetVelocity.scale(ticks));
            Vec3 delta = predicted.subtract(eye);
            double predictedDistance = delta.length();
            if (predictedDistance < 1.0E-4) break;

            double closing = lungeSpeed - targetVelocity.dot(delta.normalize());
            if (closing < 0.5) closing = 0.5;
            ticks = Math.min(predictedDistance / closing, 20.0);
        }

        Vec3 lead = targetVelocity.scale(ticks).scale(prediction);
        if (lead.lengthSqr() > 400.0) lead = lead.normalize().scale(20.0);
        return capElytraLead(target, center, eye, lead);
    }

    /**
     * Simulates the target forward with the vanilla movement engine and returns
     * the offset from its current center to the first simulated point we can
     * reach in time (or the last simulated point if none is reachable).
     */
    private Vec3 physicsLead(LivingEntity target, Vec3 center, Vec3 eye, double lungeSpeed) {
        List<Vec3> path = motionTracker.predict(target, mc.player.tickCount, predictionTicks.get(), pingLeadTicks());
        renderPath = path;
        if (path.isEmpty()) {
            renderIntercept = null;
            return Vec3.ZERO;
        }

        Vec3 intercept = path.get(path.size() - 1);
        Vec3 previous = TargetMotionTracker.serverPos(target).add(0.0, target.getBbHeight() / 2.0, 0.0);
        double previousSlack = eye.distanceTo(previous) / lungeSpeed;
        if (previousSlack <= 0.0) {
            intercept = previous;
        } else {
            for (int i = 0; i < path.size(); i++) {
                Vec3 point = path.get(i);
                double slack = eye.distanceTo(point) / lungeSpeed - (i + 1);
                if (slack <= 0.0) {
                    // Interpolate between the last unreachable and first reachable tick.
                    double t = previousSlack / (previousSlack - slack);
                    intercept = previous.lerp(point, Math.clamp(t, 0.0, 1.0));
                    break;
                }
                previous = point;
                previousSlack = slack;
            }
        }

        renderIntercept = intercept;
        return intercept.subtract(center);
    }

    /** Ticks to skip ahead for latency: round-trip ping scaled by Ping Compensation. */
    private int pingLeadTicks() {
        if (mc.getConnection() == null || mc.player == null) return 0;
        PlayerInfo info = mc.getConnection().getPlayerInfo(mc.player.getUUID());
        if (info == null) return 0;
        double ticks = info.getLatency() / 50.0 * (pingCompensation.get() / 100.0);
        return (int) Math.clamp(Math.round(ticks), 0, 20);
    }

    private Vec3 capElytraLead(Entity target, Vec3 center, Vec3 eye, Vec3 lead) {
        if (isElytraTarget(target)) {
            // The spear stabs along a look ray. Only the part of the lead that
            // is perpendicular to the aim line moves that ray off the target,
            // so keep the lateral offset small enough to stay in the hitbox.
            Vec3 toCenter = center.subtract(eye);
            double distanceToCenter = toCenter.length();
            if (distanceToCenter > 1.0E-4) {
                Vec3 aimDir = toCenter.scale(1.0 / distanceToCenter);
                Vec3 lateral = lead.subtract(aimDir.scale(lead.dot(aimDir)));
                double maxLateral = 1.0;
                if (lateral.lengthSqr() > maxLateral * maxLateral) {
                    lateral = lateral.normalize().scale(maxLateral);
                }
                lead = lateral;
            }
        }

        return center.add(lead);
    }

    private boolean isElytraTarget(Entity target) {
        return elytraHandling.get()
                && target instanceof Player player
                && player.isFallFlying();
    }

    private void rotateToPoint(Vec3 targetPos) {
        if (mc.player == null || targetPos == null) return;
        Vec3 toTarget = targetPos.subtract(mc.player.getEyePosition()).normalize();
        float yaw = (float) (Math.toDegrees(Math.atan2(toTarget.z, toTarget.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.asin(toTarget.y));
        mc.player.setYRot(yaw);
        mc.player.setYHeadRot(yaw);
        mc.player.setXRot(pitch);
    }

    private boolean isFromAbovePathValid(Vec3 abovePos, Entity target, boolean radiusCheck) {
        if (mc.level == null || abovePos == null) return false;

        Vec3 targetCenter = target.getBoundingBox().getCenter();

        if (invalid(abovePos)) {
            return false;
        }

        if (radiusCheck) {
            double checkDistance = aboveHeightdistance.get();
            int radius = (int)checkDistance;
            for (int x = -radius; x <= radius; x++) {
                for (int y = -radius; y <= radius; y++) {
                    for (int z = -radius; z <= radius; z++) {
                        Vec3 testPos = abovePos.add(x, y, z);
                        if (testPos.distanceTo(abovePos) <= checkDistance && invalid(testPos)) {
                            return false;
                        }
                    }
                }
            }
        }

        int pathSteps = Math.max(10, (int)(abovePos.distanceTo(targetCenter) * 2.5));
        for (int i = 1; i < pathSteps; i++) {
            double t = i / (double)pathSteps;
            Vec3 sample = abovePos.lerp(targetCenter, t);
            if (invalid(sample)) {
                return false;
            }
        }

        return true;
    }

    private final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
    private final Map<Vec3, Boolean> positionCache = new HashMap<>();
    private boolean invalid(Vec3 pos) {
        if (mc.level == null) return true;

        double clampedY = Math.clamp(pos.y, mc.level.getMinY(), mc.level.getMaxY() - 1);
        if (clampedY != pos.y) return true;

        BlockPos floored = BlockPos.containing(pos);
        int chunkX = floored.getX() >> 4;
        int chunkZ = floored.getZ() >> 4;
        if (mc.level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) return true;

        if (positionCache.containsKey(pos)) return positionCache.get(pos);

        Entity entity = mc.player;
        Vec3 delta = pos.subtract(entity.position());
        AABB box = entity.getBoundingBox().move(delta);

        mutablePos.set(floored);
        for (int x = -1; x <= 1; x++) {
            mutablePos.setX(floored.getX() + x);
            for (int y = -1; y <= 1; y++) {
                mutablePos.setY(floored.getY() + y);
                for (int z = -1; z <= 1; z++) {
                    mutablePos.setZ(floored.getZ() + z);
                    BlockState state = mc.level.getBlockState(mutablePos);
                    if (state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                            || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CAMPFIRE)
                            || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POWDER_SNOW)) {
                        positionCache.put(pos, true);
                        return true;
                    }
                }
            }
        }

        for (Entity e : mc.level.getEntities(entity, box)) {
            if (e.canBeCollidedWith(entity)) {
                positionCache.put(pos, true);
                return true;
            }
        }

        boolean collides = mc.level.getBlockCollisions(entity, box).iterator().hasNext();
        positionCache.put(pos, collides);
        return collides;
    }
    private void rotateToTarget(Entity target) {
        if (mc.player == null || target == null) return;
        Vec3 playerPos = mc.player.getEyePosition();
        AABB box = target.getBoundingBox();

        // Calculate height difference
        double targetCenterY = box.getCenter().y;
        double heightDiff = targetCenterY - playerPos.y;

        // Adjust aim point based on height difference
        // If target is above: aim lower (towards their feet)
        // If target is below: aim higher (towards their head)
        // Scale: more height diff = more offset
        double targetY;
        double boxHeight = box.maxY - box.minY;

        if (Math.abs(heightDiff) < 1.0) {
            // Same level - aim at center
            targetY = targetCenterY;
        } else if (heightDiff > 0) {
            // Target above - aim at lower part
            // More height diff = aim lower
            double offset = Math.min(heightDiff / 5.0, 0.4); // max 40% down from center
            targetY = targetCenterY - (boxHeight * offset);
        } else {
            // Target below - aim at upper part
            double offset = Math.min(-heightDiff / 5.0, 0.4); // max 40% up from center
            targetY = targetCenterY + (boxHeight * offset);
        }

        Vec3 targetPos = new Vec3(box.getCenter().x, targetY, box.getCenter().z);
        Vec3 toTarget = targetPos.subtract(playerPos).normalize();
        float yaw = (float) (Math.toDegrees(Math.atan2(toTarget.z, toTarget.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.asin(toTarget.y));
        mc.player.setYRot(yaw);
        mc.player.setYHeadRot(yaw);
        mc.player.setXRot(pitch);
    }

    private void drawFlightPath(Render3DEvent event) {
        if (!renderFlightPath.get() || !pathfinding.get() || !currentlyCharging || mc.player == null) return;
        List<Vec3> path = flightPath;
        if (path == null || path.isEmpty()) return;
        Vec3 previous = mc.player.getBoundingBox().getCenter();
        for (int i = Math.min(flightPathIndex, path.size() - 1); i < path.size(); i++) {
            Vec3 point = path.get(i);
            event.renderer.line(previous.x, previous.y, previous.z, point.x, point.y, point.z, flightPathColor.get());
            previous = point;
        }
    }

    private void drawPrediction(Render3DEvent event) {
        if (!renderPrediction.get() || predictionEngine.get() != PredictionEngine.Physics || !currentlyCharging) return;
        List<Vec3> path = renderPath;
        if (path == null || path.isEmpty() || killtarget == null) return;

        Vec3 previous = killtarget.getBoundingBox().getCenter();
        for (Vec3 point : path) {
            event.renderer.line(previous.x, previous.y, previous.z, point.x, point.y, point.z, predictionColor.get());
            previous = point;
        }

        Vec3 intercept = renderIntercept;
        if (intercept != null) {
            double hw = killtarget.getBbWidth() / 2.0;
            double hh = killtarget.getBbHeight() / 2.0;
            event.renderer.box(new AABB(intercept.x - hw, intercept.y - hh, intercept.z - hw,
                    intercept.x + hw, intercept.y + hh, intercept.z + hw),
                    predictionColor.get(), predictionColor.get(), ShapeMode.Lines, 0);
        }
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (!Utils.canUpdate()) return;
        if (!(event.packet instanceof ServerboundMovePlayerPacket p)) return;
        if (mode.get() == Mode.Blink && isBlinking && !isFlushing) {
            event.cancel();
            synchronized (packets) {
                if (!packets.isEmpty()) {
                    ServerboundMovePlayerPacket last = packets.get(packets.size() - 1);
                    if (isSamePacket(p, last)) return;
                }
                packets.add(p);
            }
        }
    }

    @EventHandler
    private void onReceivePacket(PacketEvent.Receive event) {
        if (mc.level == null) return;
        if (event.packet instanceof ClientboundSetEntityMotionPacket motion) {
            // Raw server velocity; RemotePlayer smooths it before it reaches getDeltaMovement().
            Entity target = killtarget;
            if (target != null && motion.id() == target.getId()) {
                motionTracker.onServerVelocity(motion.id(), motion.movement());
            }
            return;
        }
        if (!(event.packet instanceof ClientboundPlayerPositionPacket)) return;
        if (mode.get() == Mode.Blink && isBlinking) {
            synchronized (packets) {
                packets.clear();
            }
            startPos = new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ());
            lastTargetDistance = killtarget != null ? mc.player.distanceTo(killtarget) : Double.MAX_VALUE;
            wasApproaching = false;
        }
    }

    private int getReadyTicks(Item item) {
        String name = item.toString().toLowerCase();
        int value = 14;
        if (name.contains("wooden")) value = 14;
        else if (name.contains("stone") || name.contains("golden")) value = 13;
        else if (name.contains("copper")) value = 12;
        else if (name.contains("iron")) value = 11;
        else if (name.contains("diamond")) value = 9;
        else if (name.contains("netherite")) value = 7;
        return Math.round(value * (getreadyticksModifier.get() / 100.0f));
    }

    private void startBlink() {
        isBlinking = true;
        startPos = new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        synchronized (packets) {
            packets.clear();
        }
        lastTargetDistance = killtarget != null ? mc.player.distanceTo(killtarget) : Double.MAX_VALUE;
        wasApproaching = false;
    }

    private boolean isSamePacket(ServerboundMovePlayerPacket a, ServerboundMovePlayerPacket b) {
        return a.isOnGround() == b.isOnGround()
                && a.getYRot(-1) == b.getYRot(-1)
                && a.getXRot(-1) == b.getXRot(-1)
                && a.getX(-1) == b.getX(-1)
                && a.getY(-1) == b.getY(-1)
                && a.getZ(-1) == b.getZ(-1);
    }

    private void flushPackets() {
        if (mc.player == null || mc.player.connection == null) return;
        synchronized (packets) {
            if (packets.isEmpty()) return;
            isFlushing = true;
            Vec3 currentPos = new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ());
            double distance = startPos != null ? startPos.distanceTo(currentPos) : 0;
            if (distance < flushRange.get()) {
                packets.clear();
                isFlushing = false;
                return;
            }

            // Calculate boosted start position if boost is enabled
            // Raycast to find max valid position (avoid walls)
            Vec3 sendStartPos = startPos;
            double boost = blinkDistanceBoost.get();
            if (boost > 0 && startPos != null) {
                Vec3 direction = currentPos.subtract(startPos);
                Vec3 horizontalDir = new Vec3(direction.x, 0, direction.z).normalize();
                if (horizontalDir.length() > 0.01) {
                    // Target position with full boost
                    Vec3 targetPos = startPos.subtract(horizontalDir.scale(boost));

                    // Raycast from startPos backwards to check for walls
                    HitResult hit = mc.level.clip(new ClipContext(
                            startPos, targetPos,
                            ClipContext.Block.COLLIDER,
                            ClipContext.Fluid.NONE,
                            mc.player
                    ));

                    if (hit.getType() == HitResult.Type.MISS) {
                        // No wall, use full boost
                        sendStartPos = targetPos;
                    } else {
                        // Wall found, use position just before wall
                        sendStartPos = hit.getLocation().add(horizontalDir.scale(0.5));
                    }
                }
            }

            if (sendStartPos != null) {
                ServerboundMovePlayerPacket startPacket = new ServerboundMovePlayerPacket.PosRot(
                        sendStartPos.x, sendStartPos.y, sendStartPos.z,
                        mc.player.getYRot(), mc.player.getXRot(), false, false
                );
                mc.player.connection.send(startPacket);
            }
            if (chatFeedback) {
                double totalDist = sendStartPos != null ? sendStartPos.distanceTo(currentPos) : distance;
                info("Flush: %.1f blocks (actual=%.1f, boost=%.1f)", totalDist, distance, boost);
            }
            ServerboundMovePlayerPacket endPacket = new ServerboundMovePlayerPacket.PosRot(
                    currentPos.x, currentPos.y, currentPos.z,
                    mc.player.getYRot(), mc.player.getXRot(),
                    mc.player.onGround(), mc.player.horizontalCollision
            );
            mc.player.connection.send(endPacket);
            packets.clear();
            isFlushing = false;
        }
    }

    private Entity target() {
        if (mc.player == null || mc.level == null) return null;
        if (mc.hitResult instanceof EntityHitResult hit) {
            if (isValidTarget(hit.getEntity())) return hit.getEntity();
        }
        double maxRange = maxrange.get();
        Vec3 eyePos = mc.player.getEyePosition();
        Vec3 lookVec = mc.player.getViewVector(1.0f);
        HitResult blockHit = mc.level.clip(new ClipContext(eyePos,
                eyePos.add(lookVec.scale(maxRange)), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, mc.player));
        double rayLength = blockHit.getType() == HitResult.Type.MISS ? maxRange :
                eyePos.distanceTo(blockHit.getLocation());
        List<Entity> candidates = mc.level.getEntities(mc.player,
                mc.player.getBoundingBox().expandTowards(lookVec.scale(rayLength)),
                e -> e instanceof LivingEntity && e.isAlive() && e != mc.player);
        candidates.sort(Comparator.comparingDouble(e ->
                eyePos.distanceToSqr(e.getBoundingBox().getCenter())));
        double coneAngle = 0.999;
        for (Entity e : candidates) {
            double dist = eyePos.distanceTo(e.getBoundingBox().getCenter());
            if (dist > maxRange) break;
            if (!isValidTarget(e)) continue;
            if (!canSeeTarget(e)) continue;
            Vec3 toEntity = e.getBoundingBox().getCenter().subtract(eyePos).normalize();
            if (lookVec.dot(toEntity) > coneAngle) {
                return e;
            }
        }
        return null;
    }

    private boolean canSeeTarget(Entity target) {
        if (mc.player == null || mc.level == null) return false;
        Vec3 eyePos = mc.player.getEyePosition();
        Vec3 targetCenter = target.getBoundingBox().getCenter();
        HitResult result = mc.level.clip(new ClipContext(
                eyePos, targetCenter,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, mc.player
        ));
        if (result.getType() == HitResult.Type.MISS) return true;
        return eyePos.distanceTo(result.getLocation()) >= eyePos.distanceTo(targetCenter) - 0.5;
    }

    private boolean isValidTarget(Entity entity) {
        if (entity == null) return false;

        if (entity instanceof Player player && ignorefriends.get() && Friends.get().isFriend(player)) {
            return false;
        }

        EntityType<?> type = entity.getType();
        boolean inList = targetEntities.get().contains(type);
        if (targetListMode.get() == TargetListMode.Whitelist) {
            return inList || targetEntities.get().isEmpty();
        } else {
            return !inList;
        }
    }
}