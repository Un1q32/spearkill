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

    private final Level level;
    private final Entity entity;
    private final double halfWidth;
    private final double halfHeight;
    private final Long2ByteOpenHashMap openCache = new Long2ByteOpenHashMap();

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
        for (int i = 1; i <= steps; i++) {
            if (!boxOpen(boxAt(from.add(delta.scale(i / (double) steps))))) return false;
        }
        return true;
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
        return new Vec3(BlockPos.getX(node) + 0.5, BlockPos.getY(node) + halfHeight, BlockPos.getZ(node) + 0.5);
    }

    private boolean nodeOpen(int x, int y, int z) {
        if (y < level.getMinY() || y >= level.getMaxY()) return false;
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return false;
        long key = BlockPos.asLong(x, y, z);
        byte cached = openCache.getOrDefault(key, (byte) -1);
        if (cached != -1) return cached == 1;
        boolean open = boxOpen(boxAt(new Vec3(x + 0.5, y + halfHeight, z + 0.5)));
        openCache.put(key, open ? (byte) 1 : (byte) 0);
        return open;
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
     * Returns an empty list if no progress is possible.
     */
    public List<Vec3> find(Vec3 start, Vec3 goal, int maxNodes) {
        long startNode = nearestOpenNode(start);
        if (startNode == Long.MIN_VALUE) return List.of();

        Long2DoubleOpenHashMap gScore = new Long2DoubleOpenHashMap();
        gScore.defaultReturnValue(Double.MAX_VALUE);
        Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
        PriorityQueue<QueueEntry> open = new PriorityQueue<>((a, b) -> Double.compare(a.f(), b.f()));

        gScore.put(startNode, 0.0);
        open.add(new QueueEntry(startNode, nodeCenter(startNode).distanceTo(goal)));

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
            if (entry.f() > g + h + 1.0E-6) continue; // stale queue entry
            expanded++;

            if (h < bestH) {
                bestH = h;
                bestNode = node;
            }
            if (h <= 1.0 || (h <= GOAL_CHECK_RANGE && clearFlight(c, goal))) {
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
                        open.add(new QueueEntry(next, ng + nodeCenter(next).distanceTo(goal)));
                    }
                }
            }
        }

        long end = reached != Long.MIN_VALUE ? reached : bestNode;
        if (end == startNode && reached == Long.MIN_VALUE) return List.of();

        List<Vec3> raw = new ArrayList<>();
        for (long n = end; n != startNode; n = cameFrom.get(n)) raw.add(nodeCenter(n));
        Collections.reverse(raw);
        if (reached != Long.MIN_VALUE) raw.add(goal);

        return smooth(start, raw);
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
