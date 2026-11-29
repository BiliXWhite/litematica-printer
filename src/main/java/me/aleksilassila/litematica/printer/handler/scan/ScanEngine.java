package me.aleksilassila.litematica.printer.handler.scan;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Predicate;

/**
 * Feature-facing scan middleware for the bedrock subsystem.
 * <p>
 * The upstream project owns a chunk-indexed scan cache. This mod already has a printer box
 * iterator and an async candidate pipeline, so this adapter keeps the same feature-facing
 * contract with a lightweight resumable box cursor plus a block-update dirty log.
 */
public final class ScanEngine {
    private final Minecraft client;
    private final Long2LongOpenHashMap dirty = new Long2LongOpenHashMap();
    private final java.util.Map<String, Cursor> cursors = new java.util.HashMap<>();
    private long version = 1L;

    public ScanEngine(Minecraft client) {
        this.client = client;
    }

    public record DirtySnapshot(List<PrinterBox> boxes, long version) { }

    public void clear() {
        this.dirty.clear();
        this.cursors.clear();
        this.version++;
    }

    public void onBlockUpdate(BlockPos pos) {
        if (pos == null) return;
        this.version++;
        this.dirty.put(pos.asLong(), this.version);
        if (this.dirty.size() > 16384) {
            long floor = this.version - 512L;
            this.dirty.long2LongEntrySet().removeIf(entry -> entry.getLongValue() < floor);
        }
    }

    public void invalidate(BlockPos pos) {
        this.onBlockUpdate(pos);
    }

    public long dirtyVersion() {
        return this.version;
    }

    public DirtySnapshot dirtySnapshotAfter(long lastSeenVersion, PrinterBox bounds) {
        List<PrinterBox> boxes = new ArrayList<>();
        long latest = lastSeenVersion;
        for (var entry : this.dirty.long2LongEntrySet()) {
            if (entry.getLongValue() <= lastSeenVersion) continue;
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (bounds != null && !bounds.contains(pos)) continue;
            boxes.add(new PrinterBox(pos));
            latest = Math.max(latest, entry.getLongValue());
        }
        return new DirtySnapshot(boxes, Math.max(latest, this.version));
    }

    public void resetOwner(String ownerKey) {
        this.cursors.remove(ownerKey);
    }

    public Comparator<BlockPos> targetComparator(String ownerKey) {
        LocalPlayer player = this.client.player;
        Vec3 eye = player == null ? null : player.getEyePosition();
        return (first, second) -> {
            if (first == null) return second == null ? 0 : 1;
            if (second == null) return -1;
            if (eye != null) {
                double firstDistance = Vec3.atCenterOf(first).distanceToSqr(eye);
                double secondDistance = Vec3.atCenterOf(second).distanceToSqr(eye);
                int byDistance = Double.compare(firstDistance, secondDistance);
                if (byDistance != 0) return byDistance;
            }
            return first.compareTo(second);
        };
    }

    public Iterable<BlockPos> iterable(
            String ownerKey,
            List<PrinterBox> sourceBoxes,
            ClientLevel level,
            Object schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate,
            Predicate<BlockPos> preFilter
    ) {
        return new Source(ownerKey, sourceBoxes, scanGuardLimit, exactPredicate, preFilter);
    }

    private final class Source implements ScanCandidateIterable {
        private final String ownerKey;
        private final List<PrinterBox> boxes;
        private final int limit;
        private final Predicate<BlockPos> exactPredicate;
        private final Predicate<BlockPos> preFilter;
        private boolean paused;
        private boolean exhausted;

        private Source(String ownerKey, List<PrinterBox> boxes, int limit,
                       Predicate<BlockPos> exactPredicate, Predicate<BlockPos> preFilter) {
            this.ownerKey = ownerKey;
            this.boxes = boxes == null ? List.of() : List.copyOf(boxes);
            this.limit = limit;
            this.exactPredicate = exactPredicate == null ? pos -> true : exactPredicate;
            this.preFilter = preFilter == null ? pos -> true : preFilter;
        }

        private Cursor cursor() {
            Cursor cursor = cursors.get(this.ownerKey);
            if (cursor == null || !cursor.boxes.equals(this.boxes)) {
                cursor = new Cursor(this.boxes);
                cursors.put(this.ownerKey, cursor);
            }
            return cursor;
        }

        @Override
        public ScanAvailability availability() {
            if (this.exhausted) return ScanAvailability.COMPLETE;
            return this.paused ? ScanAvailability.PAUSED : ScanAvailability.READY;
        }

        @Override
        public boolean isBuffered() {
            return true;
        }

        @Override
        public Iterator<BlockPos> iterator() {
            return new Iterator<>() {
                private final Cursor cursor = Source.this.cursor();
                private final long deadline = System.nanoTime() + ScanWorkSlice.configuredTimeLimitNanos();
                private BlockPos next;
                private int emitted;
                private boolean done;

                @Override
                public boolean hasNext() {
                    if (this.next != null) return true;
                    if (this.done) return false;
                    while (true) {
                        if (this.emitted > 0 && System.nanoTime() >= this.deadline) {
                            Source.this.paused = true;
                            return false;
                        }
                        if (Source.this.limit > 0 && this.emitted >= Source.this.limit) {
                            Source.this.paused = true;
                            return false;
                        }
                        BlockPos candidate = this.cursor.next();
                        if (candidate == null) {
                            this.done = true;
                            Source.this.exhausted = true;
                            Source.this.paused = false;
                            return false;
                        }
                        if (!Source.this.preFilter.test(candidate)) continue;
                        if (!Source.this.exactPredicate.test(candidate)) continue;
                        this.next = candidate;
                        return true;
                    }
                }

                @Override
                public BlockPos next() {
                    if (!this.hasNext()) throw new NoSuchElementException("scan source exhausted");
                    BlockPos result = this.next;
                    this.next = null;
                    this.emitted++;
                    return result;
                }
            };
        }
    }

    private static final class Cursor {
        private final List<PrinterBox> boxes;
        private int boxIndex;
        private Iterator<BlockPos> current;

        private Cursor(List<PrinterBox> boxes) {
            this.boxes = boxes;
        }

        private BlockPos next() {
            while (true) {
                if (this.current != null && this.current.hasNext()) return this.current.next();
                if (this.boxIndex >= this.boxes.size()) return null;
                this.current = this.boxes.get(this.boxIndex++).iterator();
            }
        }
    }
}
