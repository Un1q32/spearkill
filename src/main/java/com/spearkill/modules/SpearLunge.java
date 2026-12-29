//Written by etianl (Lunge mode) and Kimtaeho (Blink mode)
//Kimtaeho: https://github.com/needitem
//etianl: https://github.com/etianl
package com.spearkill.modules;

import com.spearkill.physics.FlightPathfinder;
import com.spearkill.physics.TargetMotionTracker;
import meteordevelopment.meteorclient.events.entity.player.SendMovementPacketsEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.KineticWeapon;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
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

    private final Setting<Boolean> silentAim = sgGeneral.add(new BoolSetting.Builder()
            .name("Silent Aim")
            .description("Aim at the target only in the packets sent to the server. Your camera stays free. Off = lock the camera on.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Boolean> lockOn = sgGeneral.add(new BoolSetting.Builder()
            .name("Lock On")
            .description("Stay on one target until it dies, leaves range, or you let go of right click, wherever you look. Off = go for whoever is closest to your crosshair on every pass.")
            .defaultValue(true)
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
            .description("Minimum distance to back away to before re-engaging. Direct lunges back off further when SpearVelocity needs a longer run-up.")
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
    private Entity pickedTarget = null;
    private int lockedId = -1;
    private int pickTick = -1;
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
    private Vec3 flightPathPlannedGoal = null;
    private boolean flightPathReaches = true;
    private boolean diving = false;
    private int skipAboveUntil = -1;
    private int aboveCheckTick = -1;
    private boolean aboveCheckResult = false;
    private int chaseActualUntil = -1;
    private int forcePathUntil = -1;
    private int lungeTick = -1;
    private Vec3 lungePos = null;
    private Vec3 previousLungePos = null;
    private int stuckTicks = 0;
    private int stuckCount = 0;
    /** Contact distance for this pass; shorter than Stop Distance when there was no room to back off. */
    private double passStopDistance = -1.0;
    private Vec3 retreatPoint = null;
    /** Distance from the target this retreat is trying to reach. */
    private double retreatWanted = 0.0;
    private float aimYaw;
    private float aimPitch;
    /** aimYaw/aimPitch hold a silent aim for the current charge. */
    private boolean aimSet = false;
    /** The silent aim was updated since the last movement packet. */
    private boolean aimPending = false;
    private Vec3 retreatLastPos = null;
    private int retreatStall = 0;
    private static final int STUCK_TICKS = 4;
    /** Center-to-center distance to end a lunge at: just outside the spear's 2-block minimum range. */
    private static final double ATTACK_STANDOFF = 2.4;
    /** Extra run-up so a target closing in during the retreat doesn't shorten the lunge. */
    private static final double RUN_UP_MARGIN = 1.0;
    /** Spear max reach; the server adds this tick's forward movement to it. */
    private static final double SPEAR_REACH = 4.5;
    /** The server ignores repeat contacts with the same entity for this long. */
    private static final int STAB_COOLDOWN = 10;
    /** Vanilla rejects more than 10 blocks per move packet; leave room for walking input. */
    private static final double MAX_LUNGE_STEP = 9.75;
    /** When two move packets land in one server tick the limit drops to about 7 blocks each. */
    private static final double MAX_RETREAT_STEP = 7.0;
    private int nextStabTick = 0;
    private Vec3 lastSentPos = null;
    private int lastSentTick = -1;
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
        aimSet = false;
        aimPending = false;
        pickedTarget = null;
        pickTick = -1;
        lockedId = -1;
        resetPass();
    }

    /** Forget everything about the current pass (target changed, died, or the spear was lowered). */
    private void resetPass() {
        firstPhase = false;
        aboveTargetPos = null;
        diving = false;
        skipAboveUntil = -1;
        aboveCheckTick = -1;
        chaseActualUntil = -1;
        forcePathUntil = -1;
        nextStabTick = 0;
        passStopDistance = -1.0;
        stuckCount = 0;
        retreatPoint = null;
        resetProgress();
        clearFlightPath();
    }

    private void resetProgress() {
        lungeTick = -1;
        lungePos = null;
        previousLungePos = null;
        stuckTicks = 0;
    }

    private void clearFlightPath() {
        flightPath = null;
        flightPathIndex = 0;
        flightPathTick = -1000;
        flightPathGoal = null;
        flightPathPlannedGoal = null;
        flightPathReaches = true;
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
            if (currentlyCharging && killtarget != null) {
                rechargeIfSpent();
                currentlyCharging = isUsingSpear();
            }
            // Also steer from the tick itself, so low FPS can't reuse a stale velocity.
            updateLunge();
            if (currentlyCharging && retreating) {
                handleReengage();
            } else if (!currentlyCharging) {
                retreating = false;
                retreatTicks = 0;
            }
            handleFromAboveFall();
            return;
        }

        fromAboveFallGuard = false;

        if (currentlyCharging) {
            blinkChargeTicks++;
            if (killtarget == null || !killtarget.isAlive()
                    || (isLockedOn() ? mc.player.distanceTo(killtarget) > maxrange.get() : !isAnyPartVisible(killtarget))) {
                killtarget = target();
                lockedId = killtarget != null ? killtarget.getId() : -1;
                lastTargetDistance = killtarget != null ? mc.player.distanceTo(killtarget) : Double.MAX_VALUE;
                wasApproaching = false;
            }
        } else {
            blinkChargeTicks = 0;
            killtarget = null;
            lockedId = -1;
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

                // Next pass: closest to the crosshair
                repickTarget();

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
    private void startRetreat() {
        Vec3 here = mc.player.getBoundingBox().getCenter();
        FlightPathfinder finder = new FlightPathfinder(mc.level, mc.player);
        Vec3 threat = finder.nearestFit(killtarget.getBoundingBox().getCenter());
        // Dives get their run-up from the above point; direct lunges need it from the retreat.
        boolean direct = !diving && !firstPhase;
        retreatWanted = direct ? Math.max(retreatDistance.get(), runUpDistance()) : retreatDistance.get();
        resetPass();
        retreatPoint = finder.findRetreat(here, threat, retreatWanted);
        retreatLastPos = null;
        retreatStall = 0;
        retreating = true;
        retreatTicks = 0;
    }

    /** Room needed for one full-speed step that still ends at the attack standoff. Damage scales with that step. */
    private double runUpDistance() {
        return ATTACK_STANDOFF + lungeSpeed() + RUN_UP_MARGIN;
    }

    private double lungeSpeed() {
        double speed = getLungeStrength.get();
        // 10 is right on the server's limit. Anything higher was chosen on purpose.
        return speed <= 10.0 ? Math.min(speed, MAX_LUNGE_STEP) : speed;
    }

    private void endRetreat() {
        retreating = false;
        retreatTicks = 0;
        retreatPoint = null;
        resetProgress();
        // A new pass goes for whatever is closest to the crosshair now.
        repickTarget();
        if (killtarget != null) {
            // In a tight space we may still be inside Stop Distance. Shrink it for
            // this pass, or we would "arrive" before ever moving and retreat forever.
            double gap = Math.sqrt(mc.player.getBoundingBox().distanceToSqr(killtarget.getBoundingBox()));
            passStopDistance = Math.min(stopDistance.get(), gap * 0.5);
        }
    }

    private void handleReengage() {
        if (killtarget == null || !killtarget.isAlive() || retreatPoint == null) {
            retreating = false;
            retreatTicks = 0;
            return;
        }

        Vec3 here = mc.player.getBoundingBox().getCenter();
        double distance = mc.player.getEyePosition().distanceTo(killtarget.getBoundingBox().getCenter());
        rotateToTarget(killtarget);

        Vec3 toPoint = retreatPoint.subtract(here);
        double remaining = toPoint.length();
        if (retreatLastPos != null && here.distanceTo(retreatLastPos) < 0.1) retreatStall++;
        else retreatStall = 0;
        retreatLastPos = here;

        // Backed off as far as there is room for, or something is holding us.
        boolean done = distance >= retreatWanted || remaining < 0.3 || retreatStall >= 3;
        if (done) {
            mc.player.setDeltaMovement(0, 0, 0);
        } else {
            FlightPathfinder finder = new FlightPathfinder(mc.level, mc.player);
            Vec3 step = FlightPathfinder.step(here, retreatPoint, Math.min(Math.min(retreatSpeed.get(), MAX_RETREAT_STEP), remaining));
            mc.player.setSprinting(true);
            mc.player.setDeltaMovement(finder.safeStep(here, step, retreatPoint));
        }

        retreatTicks++;
        if ((done && retreatTicks >= reengageDelay.get()) || retreatTicks > 40) endRetreat();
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
            updateLunge();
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
                Vec3 viewDir = Vec3.directionFromRotation(sentPitch(), sentYaw());
                mc.player.setSprinting(true);
                mc.player.setDeltaMovement(viewDir.scale(blinkLungeStrength.get()));
            }
        }
    }

    private void updateLunge() {
        if (!currentlyCharging) {
            killtarget = null;
            lockedId = -1;
            retreating = false;
            retreatTicks = 0;
            resetPass();
            return;
        }
        if (retreating) return;
        if (killtarget != null && !killtarget.isAlive()) {
            if (stop.get()) {
                mc.player.setDeltaMovement(0, 0, 0);
                mc.player.setSprinting(false);
            }
            killtarget = null;
            resetPass();
        }
        if (isLockedOn() && mc.player.distanceTo(killtarget) > maxrange.get()) {
            killtarget = null;
            lockedId = -1;
            resetPass();
        }
        if (killtarget == null) {
            killtarget = target();
        } else if (silentAim.get() && mc.player.getTicksUsingItem() <= currentReadyTicks()) {
            // Still charging: follow the crosshair. Once we launch, the target is locked for
            // the pass. (With the camera locked on, the crosshair is ours, not the player's.)
            repickTarget();
        }
        if (!(killtarget instanceof LivingEntity) || !isValidTarget(killtarget)) return;
        LUNGE();
    }

    private void LUNGE() {
        int readyTicks = currentReadyTicks();

        updateTargetVelocity(killtarget);
        if (killtarget instanceof LivingEntity living) motionTracker.observe(living, mc.player.tickCount);
        Vec3 predictedTarget = predictedTargetCenter(killtarget);
        aimForStab(predictedTarget);

        if (mc.player.getTicksUsingItem() > readyTicks) {
            // Launching: from here on this is the target.
            lockedId = killtarget.getId();
            trackProgress();

            if (madeContact(killtarget)) {
                if (reengage.get()) {
                    startRetreat();
                } else {
                    if (stop.get()) {
                        killtarget = null;
                        mc.player.setDeltaMovement(0, 0, 0);
                        mc.player.setSprinting(false);
                    }
                    resetPass();
                }
                return;
            }

            if (stuckTicks >= STUCK_TICKS && handleStuck()) return;

            double lungeSpeed = lungeSpeed();

            int tick = mc.player.tickCount;
            Vec3 chasePoint = tick < chaseActualUntil ? killtarget.getBoundingBox().getCenter() : predictedTarget;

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
            boolean goAbove = directionMode != lungeMode.DirectionBased && !diving && tick >= skipAboveUntil;
            if (goAbove) {
                if (!firstPhase || aboveTargetPos == null) {
                    aboveTargetPos = new Vec3(predictedTarget.x, predictedTarget.y + aboveHeight.get(), predictedTarget.z);
                    firstPhase = true;
                    aboveCheckTick = -1;
                }
                if (aboveCheckTick != tick) {
                    boolean radiusCheck = directionMode == lungeMode.Auto_FromAboveFirst && checkdistanceinvalid.get();
                    aboveCheckResult = isFromAbovePathValid(aboveTargetPos, killtarget, radiusCheck);
                    aboveCheckTick = tick;
                }

                if (!aboveCheckResult) {
                    // Blocked. Don't flip back to it the moment a gap opens overhead.
                    skipAboveUntil = tick + 20;
                    goAbove = false;
                } else if (mc.player.getBoundingBox().getCenter().distanceTo(aboveTargetPos) < aboveHeightdistance.get()) {
                    // We're there. Commit to the dive until this pass ends; re-checking the
                    // distance would send us back up as soon as we left the trigger radius.
                    diving = true;
                    goAbove = false;
                }
            }

            if (goAbove) {
                velocity = flyTo(aboveTargetPos, lungeSpeed, true);
                if (!flightPathReaches) {
                    skipAboveUntil = tick + 40;
                    goAbove = false;
                    clearFlightPath();
                }
            } else {
                velocity = null;
            }
            if (!goAbove) {
                firstPhase = false;
                aboveTargetPos = null;
                velocity = flyTo(chasePoint, lungeSpeed, false);
                // Lead point can't be reached (e.g. behind a wall): chase the target itself for a bit.
                if (!flightPathReaches && tick >= chaseActualUntil) chaseActualUntil = tick + 20;
            }

            mc.player.setSprinting(true);
            mc.player.setDeltaMovement(velocity);
        }
    }

    /** Once per tick: remember where we were and whether we're actually moving. */
    private void trackProgress() {
        int tick = mc.player.tickCount;
        if (tick == lungeTick) return;
        Vec3 here = mc.player.getBoundingBox().getCenter();
        boolean consecutive = lungePos != null && tick - lungeTick <= 2;
        previousLungePos = consecutive ? lungePos : null;
        if (consecutive && here.distanceTo(lungePos) < 0.2) stuckTicks++;
        else stuckTicks = 0;
        if (tick > forcePathUntil + 20) stuckCount = 0;
        lungePos = here;
        lungeTick = tick;
    }

    /**
     * We've been lunging without moving. First re-plan cell by cell and give up
     * on the above point; if that doesn't help, back off and start a new pass.
     * Returns true if it took over movement.
     */
    private boolean handleStuck() {
        int tick = mc.player.tickCount;
        boolean reachable = flightPathReaches;
        stuckTicks = 0;
        stuckCount++;
        clearFlightPath();
        skipAboveUntil = tick + 40;
        forcePathUntil = tick + 10;
        if (stuckCount >= 2 && reachable && reengage.get()) {
            startRetreat();
            skipAboveUntil = tick + 40;
            return true;
        }
        return false;
    }

    /**
     * True if we are within stop distance of the target, or flew through it
     * during the last tick. Being close through a wall or floor doesn't count.
     */
    private boolean madeContact(Entity target) {
        double reach = contactReach();
        AABB playerBox = mc.player.getBoundingBox();
        AABB targetBox = target.getBoundingBox();
        if (playerBox.intersects(targetBox)) return true;
        if (playerBox.inflate(reach).intersects(targetBox)
                && (canSeeTarget(target) || hasLineOfSight(playerBox.getCenter(), targetBox.getCenter()))) return true;

        if (previousLungePos == null) return false;
        AABB swept = targetBox.inflate(playerBox.getXsize() / 2.0 + reach,
                playerBox.getYsize() / 2.0 + reach, playerBox.getZsize() / 2.0 + reach);
        return swept.clip(previousLungePos, playerBox.getCenter())
                .filter(hit -> hasLineOfSight(hit, targetBox.getCenter()))
                .isPresent();
    }

    private boolean hasLineOfSight(Vec3 from, Vec3 to) {
        return mc.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, mc.player)).getType() == HitResult.Type.MISS;
    }

    /** Scales the whole vector to respect the fall cap; clamping only Y would bend us off the path. */
    private Vec3 limitDescent(Vec3 velocity) {
        if (!fromAboveFallGuard || velocity.y >= -FROM_ABOVE_MAX_FALL_STEP) return velocity;
        return velocity.scale(-FROM_ABOVE_MAX_FALL_STEP / velocity.y);
    }

    /**
     * In the open, capping only the fall speed keeps the sideways speed of a slanted
     * attack. Null if the cap doesn't apply or there isn't room to leave the straight line.
     */
    private Vec3 openDescent(FlightPathfinder finder, Vec3 from, Vec3 to, double speed) {
        Vec3 full = attackStep(from, to, speed);
        if (!fromAboveFallGuard || full.y >= -FROM_ABOVE_MAX_FALL_STEP) return null;
        Vec3 step = new Vec3(full.x, -FROM_ABOVE_MAX_FALL_STEP, full.z);
        Vec3 landed = from.add(step);
        return finder.clearFlight(from, landed) && finder.clearFlight(landed, to) ? step : null;
    }

    /**
     * Velocity that brings our box center to {@code point}. Flies straight when
     * nothing is in the way; otherwise follows an A* flight path around
     * obstacles. {@code arrive} stops at the point instead of flying through it.
     * Steering is worked out once per tick and reused for every frame of it.
     */
    private Vec3 flyTo(Vec3 point, double speed, boolean arrive) {
        Vec3 here = mc.player.getBoundingBox().getCenter();
        if (!pathfinding.get()) {
            clearFlightPath();
            return steer(here, point, speed, arrive);
        }

        int tick = mc.player.tickCount;
        if (steerTick == tick && steerVelocity != null && flightPathGoal != null && flightPathGoal.distanceTo(point) < 0.5) {
            return steerVelocity;
        }

        FlightPathfinder finder = new FlightPathfinder(mc.level, mc.player);
        Vec3 goal = finder.nearestFit(point);
        boolean forcePath = tick < forcePathUntil;
        Vec3 result;

        // Under low ceilings a tiny height difference or a carpet edge shouldn't cost us the straight run.
        boolean clear = finder.clearFlight(here, goal);
        if (!clear) {
            Vec3 level = finder.levelGoal(here, goal);
            if (level != null) {
                goal = level;
                clear = true;
            }
        }

        if (!forcePath && clear) {
            flightPath = null;
            flightPathIndex = 0;
            flightPathReaches = true;
            Vec3 step = arrive ? null : openDescent(finder, here, goal, speed);
            result = step != null ? step : finder.safeStep(here, steer(here, goal, speed, arrive), goal);
        } else {
            int age = tick - flightPathTick;
            boolean replan;
            if (flightPathPlannedGoal == null) {
                replan = true;
            } else if (flightPath == null || flightPath.isEmpty()) {
                // Nothing found last time: a full search every tick would only cost FPS.
                replan = flightPath == null || age >= 5;
            } else {
                replan = age >= 10
                        || flightPathPlannedGoal.distanceTo(goal) > 2.0
                        || (age >= 3 && !finder.clearFlight(here, flightPath.get(flightPathIndex)));
            }
            if (replan && age != 0) {
                int budget = pathfindingMaxNodes.get() * (1 + Math.min(stuckCount, 3));
                flightPath = finder.find(here, goal, budget, !forcePath);
                flightPathReaches = finder.reachedGoal();
                flightPathIndex = 0;
                flightPathTick = tick;
                flightPathPlannedGoal = goal;
            }

            if (flightPath == null || flightPath.isEmpty()) {
                result = steer(here, goal, speed, arrive);
            } else {
                while (flightPathIndex < flightPath.size() - 1
                        && canAdvance(finder, here, flightPath.get(flightPathIndex), flightPath.get(flightPathIndex + 1), forcePath)) {
                    flightPathIndex++;
                }
                // Don't overshoot corners: never move further than the next waypoint in one tick.
                Vec3 waypoint = flightPath.get(flightPathIndex);
                // The last waypoint is the target itself, unless the route is only partial.
                boolean last = flightPathReaches && flightPathIndex == flightPath.size() - 1;
                result = finder.safeStep(here, steer(here, waypoint, speed, arrive || !last), waypoint);
            }
        }

        flightPathGoal = point;
        steerTick = tick;
        steerVelocity = result;
        return result;
    }

    /** Being near a waypoint isn't enough: turning before the next leg is clear hangs us on the corner. */
    private boolean canAdvance(FlightPathfinder finder, Vec3 here, Vec3 waypoint, Vec3 next, boolean exact) {
        double distance = here.distanceTo(waypoint);
        if (distance < 0.1) return true;
        return (!exact || distance < 0.3) && finder.clearFlight(here, next);
    }

    /** {@code arrive}: land on the point. Otherwise it's the target: stop in stabbing range of it. */
    private Vec3 steer(Vec3 from, Vec3 to, double speed, boolean arrive) {
        return limitDescent(arrive
                ? FlightPathfinder.step(from, to, Math.min(speed, from.distanceTo(to)))
                : attackStep(from, to, speed));
    }

    private Vec3 attackStep(Vec3 from, Vec3 to, double speed) {
        return FlightPathfinder.step(from, to, FlightPathfinder.attackDistance(
                from.distanceTo(to), speed, Math.min(ATTACK_STANDOFF, contactReach() + 0.5)));
    }

    private double contactReach() {
        return passStopDistance >= 0.0 ? passStopDistance : stopDistance.get();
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

    /**
     * Movement goes for the lead point; aim switches to the real hitbox up close,
     * because the stab is along the look direction.
     */
    private void aimForStab(Vec3 predictedTarget) {
        double hitboxDistance = mc.player.getEyePosition().distanceTo(killtarget.getBoundingBox().getCenter());
        if (hitboxDistance <= hitboxAimRange.get()) rotateToTarget(killtarget);
        else rotateToPoint(predictedTarget);
    }

    private void applyAim(float yaw, float pitch) {
        if (silentAim.get()) {
            aimYaw = yaw;
            aimPitch = pitch;
            aimSet = true;
            aimPending = true;
            return;
        }
        aimSet = false;
        aimPending = false;
        mc.player.setYRot(yaw);
        mc.player.setYHeadRot(yaw);
        mc.player.setXRot(pitch);
    }

    private float sentYaw() {
        return aimSet ? aimYaw : mc.player.getYRot();
    }

    private float sentPitch() {
        return aimSet ? aimPitch : mc.player.getXRot();
    }

    /**
     * Queue the silent aim once per tick. Aim is worked out every frame, and each
     * queued rotation is its own packet. Runs before Meteor's own handler, which
     * swaps the rotation in for this tick's packet and then restores the camera.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    private void onSendMovementPackets(SendMovementPacketsEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;
        int tick = mc.player.tickCount;
        Vec3 pos = mc.player.position();
        Vec3 moved = lastSentPos != null && tick - lastSentTick == 1 ? pos.subtract(lastSentPos) : Vec3.ZERO;
        lastSentPos = pos;
        lastSentTick = tick;

        if (!currentlyCharging) {
            aimSet = false;
            aimPending = false;
            return;
        }
        if (!aimPending) return;
        if (mode.get() == Mode.Lunge && silentAim.get() && killtarget != null && killtarget.isAlive()) {
            aimAfterMove(moved, tick);
        }
        aimPending = false;
        Rotations.rotate(aimYaw, aimPitch, 100);
    }

    /**
     * Final aim for this tick's packet, from where we ended up: the server stabs from
     * there, and on a flat run the pre-move pitch goes over short targets.
     *
     * The server stabs every tick the spear is held, and any contact starts the
     * cooldown for that target even if we were too slow to do damage. So the spear is
     * only on the target for the first good contact of a pass, and points away while
     * hovering, backing off or creeping in. Only pitch moves away: the server's stab
     * uses last tick's yaw, which therefore has to stay on the target.
     */
    private void aimAfterMove(Vec3 moved, int tick) {
        if (retreating) rotateToTarget(killtarget);
        else aimForStab(predictedTargetCenter(killtarget));

        Vec3 look = Vec3.directionFromRotation(aimPitch, aimYaw);
        double forward = moved.dot(look);
        if (!retreating && forward >= minStabSpeed() && tick >= nextStabTick) {
            Vec3 center = killtarget.getBoundingBox().getCenter();
            Vec3 eye = mc.player.getEyePosition();
            if (mc.player.getTicksUsingItem() > currentReadyTicks()
                    && eye.distanceTo(center) <= SPEAR_REACH + forward + 0.2
                    && hasLineOfSight(eye, center)) {
                nextStabTick = tick + STAB_COOLDOWN;
                // At speed the stab reaches well past Hitbox Aim Range. We've already moved,
                // so the lead point's travel time would put it ahead of the target.
                if (eye.distanceTo(center) > hitboxAimRange.get()) aimAtArrival(center);
            }
            return;
        }
        aimPitch = look.y > 0.5 ? 90.0f : -90.0f;
    }

    /** Aim at the target where the server will have it when this packet arrives: ping lead only, no travel time. */
    private void aimAtArrival(Vec3 center) {
        if (targetPrediction.get() > 0.0 && predictionEngine.get() == PredictionEngine.Physics
                && killtarget instanceof LivingEntity living && pingLeadTicks() > 0) {
            List<Vec3> path = motionTracker.predict(living, mc.player.tickCount, predictionTicks.get(), pingLeadTicks());
            if (!path.isEmpty()) {
                rotateToPoint(center.add(path.get(0).subtract(center).scale(targetPrediction.get())));
                return;
            }
        }
        rotateToTarget(killtarget);
    }

    private KineticWeapon heldSpear() {
        return mc.player.getUseItem().get(DataComponents.KINETIC_WEAPON);
    }

    /** Slowest forward speed (blocks per tick) that still does damage. */
    private double minStabSpeed() {
        KineticWeapon spear = heldSpear();
        float perSecond = spear == null ? 4.6f : spear.damageConditions().map(KineticWeapon.Condition::minRelativeSpeed).orElse(4.6f);
        return perSecond / 20.0 + 0.02;
    }

    /**
     * A held spear stops doing damage after a few seconds (8.75 for netherite), however
     * fast you go. Lower and raise it again when that runs out.
     */
    private void rechargeIfSpent() {
        KineticWeapon spear = heldSpear();
        if (spear == null || mc.gameMode == null || spear.damageConditions().isEmpty()) return;
        int lastDamageTick = spear.delayTicks() + spear.damageConditions().get().maxDurationTicks();
        if (mc.player.getTicksUsingItem() < lastDamageTick) return;
        InteractionHand hand = mc.player.getUsedItemHand();
        mc.gameMode.releaseUsingItem(mc.player);
        mc.gameMode.useItem(mc.player, hand);
    }

    private void rotateToPoint(Vec3 targetPos) {
        if (mc.player == null || targetPos == null) return;
        Vec3 toTarget = targetPos.subtract(mc.player.getEyePosition()).normalize();
        float yaw = (float) (Math.toDegrees(Math.atan2(toTarget.z, toTarget.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.asin(toTarget.y));
        applyAim(yaw, pitch);
    }

    private boolean isFromAbovePathValid(Vec3 abovePos, Entity target, boolean radiusCheck) {
        if (mc.level == null || abovePos == null) return false;

        // Everything here is a box center. End the drop with our feet level with the
        // target's; at a short mob's center our own box would always be in the floor.
        Vec3 targetCenter = target.position().add(0.0, mc.player.getBbHeight() / 2.0 + 0.01, 0.0);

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
    private boolean invalid(Vec3 center) {
        if (mc.level == null) return true;
        Vec3 pos = center.subtract(0.0, mc.player.getBbHeight() / 2.0, 0.0);

        double clampedY = Math.clamp(pos.y, mc.level.getMinY(), mc.level.getMaxY() - 1);
        if (clampedY != pos.y) return true;

        BlockPos floored = BlockPos.containing(pos);
        int chunkX = floored.getX() >> 4;
        int chunkZ = floored.getZ() >> 4;
        if (mc.level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) return true;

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
                        return true;
                    }
                }
            }
        }

        for (Entity e : mc.level.getEntities(entity, box)) {
            if (e.canBeCollidedWith(entity)) {
                return true;
            }
        }

        return mc.level.getBlockCollisions(entity, box).iterator().hasNext();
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
        applyAim(yaw, pitch);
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

    private int currentReadyTicks() {
        return mc.player.getUsedItemHand() == InteractionHand.MAIN_HAND
                ? getReadyTicks(mc.player.getMainHandItem().getItem())
                : getReadyTicks(mc.player.getOffhandItem().getItem());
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
                        sentYaw(), sentPitch(), false, false
                );
                mc.player.connection.send(startPacket);
            }
            if (chatFeedback) {
                double totalDist = sendStartPos != null ? sendStartPos.distanceTo(currentPos) : distance;
                info("Flush: %.1f blocks (actual=%.1f, boost=%.1f)", totalDist, distance, boost);
            }
            ServerboundMovePlayerPacket endPacket = new ServerboundMovePlayerPacket.PosRot(
                    currentPos.x, currentPos.y, currentPos.z,
                    sentYaw(), sentPitch(),
                    mc.player.onGround(), mc.player.horizontalCollision
            );
            mc.player.connection.send(endPacket);
            packets.clear();
            isFlushing = false;
        }
    }

    /**
     * The on-screen, unobstructed target closest to the crosshair, or null.
     * Anything the crosshair is actually on counts as 0 degrees; ties go to the
     * nearer one. Searched once per tick.
     */
    private Entity target() {
        if (mc.player == null || mc.level == null) return null;
        int tick = mc.player.tickCount;
        if (pickTick == tick && (pickedTarget == null || pickedTarget.isAlive())) return pickedTarget;
        pickTick = tick;
        pickedTarget = null;

        Vec3 eye = mc.player.getEyePosition();
        Vec3 look = mc.player.getViewVector(1.0f);
        List<Candidate> candidates = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity) || e == mc.player || !e.isAlive() || e.isSpectator()) continue;
            if (e == mc.player.getVehicle() || !isValidTarget(e)) continue;
            // Decoration, unless it was explicitly whitelisted.
            if (e instanceof ArmorStand && !(targetListMode.get() == TargetListMode.Whitelist
                    && targetEntities.get().contains(e.getType()))) continue;

            AABB box = e.getBoundingBox();
            double distance = eye.distanceTo(box.getCenter());
            if (distance > maxrange.get()) continue;

            double angle = 0.0;
            if (!box.contains(eye) && box.clip(eye, eye.add(look.scale(distance + 4.0))).isEmpty()) {
                // Angle to the part of the hitbox nearest the crosshair, so big or close mobs aren't penalized.
                Vec3 onRay = eye.add(look.scale(distance));
                Vec3 nearest = new Vec3(Math.clamp(onRay.x, box.minX, box.maxX),
                        Math.clamp(onRay.y, box.minY, box.maxY),
                        Math.clamp(onRay.z, box.minZ, box.maxZ)).subtract(eye);
                if (!isOnScreen(nearest)) continue;
                angle = Math.acos(Math.clamp(nearest.normalize().dot(look), -1.0, 1.0));
            }
            candidates.add(new Candidate(e, angle, distance));
        }

        candidates.sort(Comparator.comparingDouble(Candidate::angle).thenComparingDouble(Candidate::distance));
        for (Candidate c : candidates) {
            if (isAnyPartVisible(c.entity())) {
                pickedTarget = c.entity();
                break;
            }
        }
        return pickedTarget;
    }

    private record Candidate(Entity entity, double angle, double distance) {
    }

    /** Whether a direction from the eye falls inside the player's view, using the FOV setting and window shape. */
    private boolean isOnScreen(Vec3 direction) {
        Vec3 forward = mc.player.getViewVector(1.0f);
        Vec3 up = Vec3.directionFromRotation(mc.player.getXRot() - 90.0f, mc.player.getYRot());
        Vec3 right = forward.cross(up);
        double depth = direction.dot(forward);
        if (depth <= 0.0) return false;
        double tanV = Math.tan(Math.toRadians(mc.options.fov().get() / 2.0));
        double tanH = tanV * mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
        return Math.abs(direction.dot(up)) <= depth * tanV && Math.abs(direction.dot(right)) <= depth * tanH;
    }

    private boolean isAnyPartVisible(Entity target) {
        if (canSeeTarget(target)) return true;
        Vec3 eye = mc.player.getEyePosition();
        return hasLineOfSight(eye, target.getEyePosition())
                || hasLineOfSight(eye, target.position().add(0.0, 0.1, 0.0));
    }

    private boolean isLockedOn() {
        return lockOn.get() && killtarget != null && killtarget.getId() == lockedId;
    }

    /** Switch to whatever is closest to the crosshair now; keep the current target if nothing is in view. */
    private void repickTarget() {
        if (isLockedOn()) return;
        Entity picked = target();
        if (picked == null || picked == killtarget) return;
        killtarget = picked;
        resetPass();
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