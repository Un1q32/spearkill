package com.spearkill.physics;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 3D A* through open air for a free-flying hitbox (the lunge ignores gravity
 * while it is driving velocity). Nodes are block cells; a node is open when
 * the entity's box, with its feet at the cell's bottom center, fits there and
 * nothing dangerous is touching it. The search stops at the first node with an
 * unobstructed straight flight to the goal, and the result is string-pulled so
 * it only turns where it has to.
 *
 * All points here are box centers, not feet positions.
 */
public final class FlightPathfinder {
    private static final double CLEAR_STEP = 0.4;
    private static final double GOAL_CHECK_RANGE = 24.0;
    /** >1 makes the search greedier, so the node budget isn't spent flooding open air. */
    private static final double HEURISTIC_WEIGHT = 1.5;
    /** Feet heights tried inside a cell, so carpets, open trapdoors, snow and slabs don't close it off. */
    private static final double[] FEET_OFFSETS = {0.0, 0.0625, 0.125, 0.1875, 0.25, 0.375, 0.5};
    /** Hover heights tried to clear carpet-sized lips; all fit under a 2-block ceiling. */
    private static final double[] LIFTS = {0.0, 0.07, 0.13, 0.19};
    /** Height changes this small are made in full at the start of a step (vanilla moves Y first). */
    private static final double SMALL_RISE = 0.3;
    private static final double[] STEP_SCALES = {1.0, 0.75, 0.5, 0.35, 0.25, 0.15};

    private final Level level;
    private final Entity entity;
    private final double halfWidth;
    private final double halfHeight;
    /** Index into FEET_OFFSETS, or CLOSED. */
    private final Long2ByteOpenHashMap openCache = new Long2ByteOpenHashMap();
    private static final byte UNKNOWN = -1;
    private static final byte CLOSED = -2;
    private boolean reachedGoal;

    public FlightPathfinder(Level level, Entity entity) {
        this.level = level;
        this.entity = entity;
        this.halfWidth = entity.getBbWidth() / 2.0;
        this.halfHeight = entity.getBbHeight() / 2.0;
    }

    /** Box of the entity centered on {@code center}, shrunk a hair so resting on a surface is not a collision. */
    public AABB boxAt(Vec3 center) {
        return new AABB(center.x - halfWidth, center.y - halfHeight, center.z - halfWidth,
                center.x + halfWidth, center.y + halfHeight, center.z + halfWidth).deflate(0.01);
    }

    /** True if the box can travel in a straight line from {@code from} to {@code to} without hitting anything. */
    public boolean clearFlight(Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double length = delta.length();
        int steps = Math.max(1, (int) Math.ceil(length / CLEAR_STEP));
        // If we already touch a hazard, let the flight leave it instead of refusing every direction.
        boolean leavingHazard = touchesHazard(boxAt(from));
        for (int i = 1; i <= steps; i++) {
            AABB box = boxAt(from.add(delta.scale(i / (double) steps)));
            if (!level.noCollision(entity, box)) return false;
            if (touchesHazard(box)) {
                if (!leavingHazard || length * i / steps > 1.5) return false;
            } else {
                leavingHazard = false;
            }
        }
        return true;
    }

    /** True if the last {@link #find} found a complete route, not just the closest approach. */
    public boolean reachedGoal() {
        return reachedGoal;
    }

    /**
     * Closest position to {@code point} where our box fits. A target's center is
     * often not one: our box is taller than most mobs and would be in the floor.
     */
    public Vec3 nearestFit(Vec3 point) {
        if (boxOpen(boxAt(point))) return point;
        Vec3 best = null;
        double bestDist = Double.MAX_VALUE;
        for (int iy = -4; iy <= 8; iy++) {
            for (int ix = -2; ix <= 2; ix++) {
                for (int iz = -2; iz <= 2; iz++) {
                    Vec3 offset = new Vec3(ix * 0.3, iy * 0.2, iz * 0.3);
                    double dist = offset.lengthSqr();
                    if (dist >= bestDist) continue;
                    Vec3 candidate = point.add(offset);
                    if (!boxOpen(boxAt(candidate))) continue;
                    best = candidate;
                    bestDist = dist;
                }
            }
        }
        return best != null ? best : point;
    }

    /** One tick of movement from {@code from} toward {@code to}, covering {@code distance} blocks of it. */
    public static Vec3 step(Vec3 from, Vec3 to, double distance) {
        Vec3 delta = to.subtract(from);
        double length = delta.length();
        if (length < 1.0E-4) return Vec3.ZERO;
        Vec3 step = delta.scale(distance / length);
        if (distance < length && Math.abs(delta.y) <= SMALL_RISE) step = new Vec3(step.x, delta.y, step.z);
        return step;
    }

    /**
     * How far to move this tick when attacking. The spear can't hit anything nearer
     * than 2 blocks from the eye, so stop {@code standoff} short of the target
     * instead of landing on or past it.
     */
    public static double attackDistance(double distance, double speed, double standoff) {
        return Math.min(speed, distance > standoff + 0.25 ? distance - standoff : distance);
    }

    /**
     * A goal at (nearly) our own height that can be reached by flying level, hovering
     * a few pixels up if that clears floor clutter. Null if there is none.
     */
    public Vec3 levelGoal(Vec3 from, Vec3 goal) {
        if (Math.abs(goal.y - from.y) > SMALL_RISE) return null;
        for (double lift : LIFTS) {
            Vec3 raised = from.add(0.0, lift, 0.0);
            Vec3 level = new Vec3(goal.x, raised.y, goal.z);
            if (clearFlight(from, raised) && clearFlight(raised, level)) return level;
        }
        return null;
    }

    /** Where one tick of movement really ends: vanilla moves Y first, then the horizontal axes one by one. */
    private Vec3 land(Vec3 center, Vec3 movement) {
        return center.add(Entity.collideBoundingBox(entity, movement, boxAt(center), level, List.of()));
    }

    /**
     * Shortens a one-tick move if the axis-by-axis collision would catch on a
     * corner that the straight line misses (doorways, ledges, stairwells). A
     * clipped move is fine as long as {@code goal} is still in clear flight from
     * where it ends and it gets us closer.
     */
    public Vec3 safeStep(Vec3 center, Vec3 movement, Vec3 goal) {
        double distance = center.distanceTo(goal);
        for (double scale : STEP_SCALES) {
            Vec3 step = movement.scale(scale);
            Vec3 landed = land(center, step);
            if (landed.distanceToSqr(center.add(step)) < 0.0025) return step;
            if (landed.distanceTo(goal) < distance - 0.2 && clearFlight(landed, goal)) return step;
        }
        return movement;
    }

    /**
     * Picks a spot to back off to: the straight flight that gets farthest from
     * {@code threat} (up to {@code wanted}) in the space there is, preferring
     * level moves away from it that keep it in view.
     */
    public Vec3 findRetreat(Vec3 start, Vec3 threat, double wanted) {
        Vec3 away = new Vec3(start.x - threat.x, 0.0, start.z - threat.z);
        away = away.lengthSqr() > 1.0E-4 ? away.normalize() : Vec3.ZERO;
        double baseYaw = away == Vec3.ZERO ? 0.0 : Math.atan2(away.z, away.x);
        Vec3 best = start;
        double bestScore = Math.min(start.distanceTo(threat), wanted) + 0.25;
        for (double pitch : new double[]{0.0, 25.0, 50.0, 90.0}) {
            double up = Math.sin(Math.toRadians(pitch));
            double flat = Math.cos(Math.toRadians(pitch));
            // 16 directions around "away", then the 8 compass ones: in a narrow tunnel
            // anything not parallel to the walls runs into them almost immediately.
            int yaws = pitch == 90.0 ? 1 : 24;
            for (int i = 0; i < yaws; i++) {
                double yaw = i < 16 ? baseYaw + i * Math.PI / 8.0 : (i - 16) * Math.PI / 4.0;
                Vec3 dir = new Vec3(Math.cos(yaw) * flat, up, Math.sin(yaw) * flat);
                for (double lift : LIFTS) {
                    if (lift > 0.0 && pitch != 0.0) break;
                    Vec3 end = start.add(0.0, lift, 0.0);
                    if (lift > 0.0 && !clearFlight(start, end)) break;
                    for (double travelled = 0.0; travelled < wanted * 2.0 && end.distanceTo(threat) < wanted; travelled += 0.5) {
                        Vec3 next = end.add(dir.scale(0.5));
                        if (!clearFlight(end, next)) break;
                        end = next;
                    }
                    double score = Math.min(end.distanceTo(threat), wanted)
                            - 0.05 * end.distanceTo(start) - up - (dir.dot(away) < -0.3 ? 1.0 : 0.0);
                    if (score <= bestScore) continue;
                    if (!clearFlight(end, threat) && levelGoal(end, threat) == null) score -= 3.0;
                    if (score > bestScore) {
                        bestScore = score;
                        best = end;
                    }
                }
            }
        }
        return best;
    }

    private boolean boxOpen(AABB box) {
        if (!level.noCollision(entity, box)) return false;
        return !touchesHazard(box);
    }

    private boolean touchesHazard(AABB box) {
        AABB area = box.inflate(0.3);
        BlockPos min = BlockPos.containing(area.minX, area.minY, area.minZ);
        BlockPos max = BlockPos.containing(area.maxX, area.maxY, area.maxZ);
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            if (isHazard(level.getBlockState(p))) return true;
        }
        return false;
    }

    private static boolean isHazard(BlockState s) {
        return s.is(Blocks.LAVA) || s.is(Blocks.FIRE) || s.is(Blocks.SOUL_FIRE)
                || s.is(Blocks.MAGMA_BLOCK) || s.is(Blocks.CAMPFIRE) || s.is(Blocks.SOUL_CAMPFIRE)
                || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.POWDER_SNOW) || s.is(Blocks.COBWEB)
                || s.is(Blocks.CACTUS) || s.is(Blocks.WITHER_ROSE);
    }

    private Vec3 nodeCenter(long node) {
        return new Vec3(BlockPos.getX(node) + 0.5, BlockPos.getY(node) + feetOffset(node) + halfHeight, BlockPos.getZ(node) + 0.5);
    }

    private double feetOffset(long node) {
        byte index = openCache.getOrDefault(node, UNKNOWN);
        return index >= 0 ? FEET_OFFSETS[index] : 0.0;
    }

    private boolean nodeOpen(int x, int y, int z) {
        if (y < level.getMinY() || y >= level.getMaxY()) return false;
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return false;
        long key = BlockPos.asLong(x, y, z);
        byte cached = openCache.getOrDefault(key, UNKNOWN);
        if (cached != UNKNOWN) return cached != CLOSED;
        byte result = CLOSED;
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.getBlockState(pos).isCollisionShapeFullBlock(level, pos)) {
            for (byte i = 0; i < FEET_OFFSETS.length; i++) {
                if (boxOpen(boxAt(new Vec3(x + 0.5, y + FEET_OFFSETS[i] + halfHeight, z + 0.5)))) {
                    result = i;
                    break;
                }
            }
        }
        openCache.put(key, result);
        return result != CLOSED;
    }

    /** Diagonal steps are only allowed if every cell they cut through is open (no corner clipping). */
    private boolean stepOpen(int x, int y, int z, int dx, int dy, int dz) {
        for (int ix = Math.min(0, dx); ix <= Math.max(0, dx); ix++) {
            for (int iy = Math.min(0, dy); iy <= Math.max(0, dy); iy++) {
                for (int iz = Math.min(0, dz); iz <= Math.max(0, dz); iz++) {
                    if (!nodeOpen(x + ix, y + iy, z + iz)) return false;
                }
            }
        }
        return true;
    }

    /** Find an open cell at or right next to {@code center} to start/finish the search from. */
    private long nearestOpenNode(Vec3 center) {
        int bx = (int) Math.floor(center.x);
        int by = (int) Math.floor(center.y - halfHeight + 0.05);
        int bz = (int) Math.floor(center.z);
        if (nodeOpen(bx, by, bz)) return BlockPos.asLong(bx, by, bz);
        long best = Long.MIN_VALUE;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (!nodeOpen(bx + dx, by + dy, bz + dz)) continue;
                    long n = BlockPos.asLong(bx + dx, by + dy, bz + dz);
                    double d = nodeCenter(n).distanceToSqr(center);
                    // Don't start on the other side of a wall we're pressed against.
                    if (!clearFlight(center, nodeCenter(n))) d += 100.0;
                    if (d < bestDist) {
                        bestDist = d;
                        best = n;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Plans a flight from {@code start} to {@code goal} (both box centers).
     * Returns waypoints after the start, ending with {@code goal}. If the goal
     * cannot be reached within {@code maxNodes} expansions, returns a path to
     * the explored cell that got closest, so the caller still makes progress.
     * Returns an empty list if no progress is possible. With {@code smooth}
     * off, the path goes through every cell center, which squeezes past
     * whatever the shortcut was catching on.
     */
    public List<Vec3> find(Vec3 start, Vec3 goal, int maxNodes, boolean smooth) {
        reachedGoal = false;
        boolean goalFits = boxOpen(boxAt(goal));
        long startNode = nearestOpenNode(start);
        if (startNode == Long.MIN_VALUE) return List.of();

        Long2DoubleOpenHashMap gScore = new Long2DoubleOpenHashMap();
        gScore.defaultReturnValue(Double.MAX_VALUE);
        Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
        PriorityQueue<QueueEntry> open = new PriorityQueue<>((a, b) -> Double.compare(a.f(), b.f()));

        gScore.put(startNode, 0.0);
        open.add(new QueueEntry(startNode, HEURISTIC_WEIGHT * nodeCenter(startNode).distanceTo(goal)));

        long bestNode = startNode;
        double bestH = nodeCenter(startNode).distanceTo(goal);
        long reached = Long.MIN_VALUE;
        int expanded = 0;

        while (!open.isEmpty() && expanded < maxNodes) {
            QueueEntry entry = open.poll();
            long node = entry.node();
            double g = gScore.get(node);
            Vec3 c = nodeCenter(node);
            double h = c.distanceTo(goal);
            if (entry.f() > g + HEURISTIC_WEIGHT * h + 1.0E-6) continue; // stale queue entry
            expanded++;

            if (h < bestH) {
                bestH = h;
                bestNode = node;
            }
            if ((!goalFits && h <= 1.5) || (h <= GOAL_CHECK_RANGE && clearFlight(c, goal))) {
                reached = node;
                break;
            }

            int x = BlockPos.getX(node), y = BlockPos.getY(node), z = BlockPos.getZ(node);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        if (!stepOpen(x, y, z, dx, dy, dz)) continue;
                        long next = BlockPos.asLong(x + dx, y + dy, z + dz);
                        double ng = g + Math.sqrt(dx * dx + dy * dy + dz * dz);
                        if (ng >= gScore.get(next)) continue;
                        gScore.put(next, ng);
                        cameFrom.put(next, node);
                        open.add(new QueueEntry(next, ng + HEURISTIC_WEIGHT * nodeCenter(next).distanceTo(goal)));
                    }
                }
            }
        }

        reachedGoal = reached != Long.MIN_VALUE;
        long end = reached != Long.MIN_VALUE ? reached : bestNode;
        if (end == startNode && reached == Long.MIN_VALUE) return List.of();

        List<Vec3> raw = new ArrayList<>();
        for (long n = end; n != startNode; n = cameFrom.get(n)) raw.add(nodeCenter(n));
        // Center up in our own cell first if the first leg isn't clear from here.
        raw.add(nodeCenter(startNode));
        Collections.reverse(raw);
        if (reached != Long.MIN_VALUE) raw.add(goal);

        return smooth ? smooth(start, raw) : raw;
    }

    private record QueueEntry(long node, double f) {
    }

    /** String-pull: from each point jump to the farthest later waypoint in straight view. */
    private List<Vec3> smooth(Vec3 start, List<Vec3> raw) {
        List<Vec3> out = new ArrayList<>();
        Vec3 from = start;
        int i = 0;
        while (i < raw.size()) {
            int far = i;
            for (int j = raw.size() - 1; j > i; j--) {
                if (clearFlight(from, raw.get(j))) {
                    far = j;
                    break;
                }
            }
            from = raw.get(far);
            out.add(from);
            i = far + 1;
        }
        return out;
    }
}
