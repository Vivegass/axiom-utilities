package dev.axiomutilities;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.moulberry.axiom.ClientEvents;
import com.moulberry.axiom.collections.PositionSet;
import com.moulberry.axiom.packets.AxiomServerboundTickBlocks;
import com.moulberry.axiom.packets.SupportedProtocol;
import com.moulberry.axiom.world_modification.BlockBuffer;
import com.moulberry.axiom.world_modification.BlockOrBiomeBuffer;
import com.moulberry.axiom.world_modification.HistoryEntry;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
//? if <1.21.2 {
/*import net.minecraft.world.level.LevelAccessor;
 *///?}
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
//? if >=1.20.5 {
import net.minecraft.world.level.chunk.status.ChunkStatus;
//?} else {
/*import net.minecraft.world.level.chunk.ChunkStatus;
 *///?}
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.core.Holder;

/**
 * Automatic block updates after every world modification made through Axiom's
 * {@link com.moulberry.axiom.world_modification.Dispatcher#push}:
 * <ul>
 *   <li>triggerUpdates - runs a cascading {@code BlockState.updateShape} over the changed blocks and
 *       their neighbours, so grass/flowers/ropes/... that lost their support are removed and shapes
 *       (stairs, fences, panes, two-block-tall plants, ...) refresh immediately. All changes are
 *       written into the {@code forwards}/{@code backwards} buffers of the pushed history entry,
 *       which keeps them fully undoable with Ctrl+Z.</li>
 *   <li>tickBlocks - additionally asks the server to tick the touched positions
 *       ({@link AxiomServerboundTickBlocks}), so fluids start flowing and blocks start falling.
 *       The tick packet covers the changed positions <em>and their six direct neighbours</em>,
 *       otherwise neighbouring water would never notice a newly placed obstruction. Packets are
 *       deferred until Axiom has finished queueing its own buffer packets
 *       (see {@link TickSpreadTracker}), and the resulting server-side spread is tracked into the
 *       history entry, which keeps it fully undoable with Ctrl+Z.</li>
 * </ul>
 *
 * The cascade runs at the HEAD of {@code Dispatcher.push}: at that moment the pushed blocks are only
 * present in {@code entry.forwards()}, while the {@link ClientLevel} still contains the old world.
 * A lightweight {@link OverlayLevelReader} therefore serves the new states from {@code forwards} and
 * only falls back to the (stale) world for everything else - otherwise {@code canSurvive} of grass
 * would still see the not-yet-erased ground below it.
 */
public final class BlockUpdateOptions {
    /** Safety net against runaway cascades (huge pastes, weird modded blocks, ...). */
    public static final int MAX_CASCADED_UPDATES = 250_000;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG = AxiomUtilities.CONFIG_DIR.resolve("updates.json");
    /** Cached: {@code Direction.values()} clones its array on every call. */
    private static final Direction[] DIRECTIONS = Direction.values();

    private static volatile boolean triggerUpdates;
    private static volatile boolean tickBlocks;

    static {
        load();
    }

    private BlockUpdateOptions() {
    }

    // ---- getters / setters ----

    public static boolean isTriggerUpdatesEnabled() {
        return triggerUpdates;
    }

    public static void setTriggerUpdatesEnabled(boolean enabled) {
        triggerUpdates = enabled;
        save();
    }

    public static boolean isTickBlocksEnabled() {
        return tickBlocks;
    }

    public static void setTickBlocksEnabled(boolean enabled) {
        tickBlocks = enabled;
        save();
    }

    /** True when the connected (or singleplayer) server can run block ticks for us. */
    public static boolean serverCanTickBlocks() {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.hasSingleplayerServer()) {
                return true;
            }
            return ClientEvents.serverSupportsProtocol(SupportedProtocol.TICK_BLOCKS);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- dispatcher hook ----

    /** Re-entrancy guard: never let our own hooks trigger themselves. */
    private static final ThreadLocal<Boolean> RUNNING = ThreadLocal.withInitial(() -> false);

    private static ResourceKey<Level> pendingWorld;
    private static PositionSet pendingTickPositions;
    private static boolean pendingTickQueued;

    /** Called at the HEAD of {@code Dispatcher.push}, before Axiom applies the entry to the world. */
    public static void onPushHead(HistoryEntry<BlockOrBiomeBuffer> entry) {
        resetPending();
        if (RUNNING.get()) {
            return;
        }
        if (!triggerUpdates || entry == null) {
            return;
        }
        // Both buffers must be real block buffers: otherwise there is nowhere to record
        // the undo data for the neighbour states we are about to break.
        if (!(entry.forwards() instanceof BlockBuffer forwards)
            || !(entry.backwards() instanceof BlockBuffer backwards)) {
            return;
        }
        if (forwards.getSectionCount() == 0) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }

        boolean collectTicks = tickBlocks && serverCanTickBlocks();
        pendingWorld = collectTicks ? level.dimension() : null;
        pendingTickPositions = collectTicks ? new PositionSet() : null;
        RUNNING.set(true);
        try {
            applyUpdates(forwards, backwards, level);
        } catch (Exception e) {
            AxiomUtilities.LOG.warn("Failed to apply automatic block updates", e);
            resetPending();
        } finally {
            RUNNING.set(false);
        }
    }

    /** Called at the TAIL of {@code Dispatcher.push}: defers the server tick request if enabled. */
    public static void onPushTail(HistoryEntry<BlockOrBiomeBuffer> entry) {
        try {
            ResourceKey<Level> world = pendingWorld;
            if (world != null && tickBlocks && serverCanTickBlocks()) {
                Minecraft minecraft = Minecraft.getInstance();
                ClientLevel level = minecraft.level;
                if (level != null && level.dimension() == world) {
                    // Deferred: sent once Axiom's own AxiomServerboundSetBuffer packets are done,
                    // and tracked into the history entry so the server spread is undoable.
                    flushTickPositions();
                    if (pendingTickQueued) {
                        TickSpreadTracker.beginTracking(entry, level);
                    }
                }
            }
        } catch (Exception e) {
            AxiomUtilities.LOG.warn("Failed to queue tick blocks packet", e);
        }
        resetPending();
    }

    private static void resetPending() {
        pendingWorld = null;
        pendingTickPositions = null;
        pendingTickQueued = false;
    }

    // ---- the cascade ----

    private static void applyUpdates(BlockBuffer forwards, BlockBuffer backwards, ClientLevel level) {
        OverlayLevelReader overlay = new OverlayLevelReader(level, forwards);
        RandomSource random = RandomSource.create();
        LongQueue queue = new LongQueue(64);
        LongSet seeded = new LongSet(64);
        BlockPos.MutableBlockPos neighborPos = new BlockPos.MutableBlockPos();
        //? if >=1.21.2 {
        int minY = level.getMinY();
        int maxY = level.getMaxY();
        //?} else {
        /*int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
         *///?}

        // Seed the queue with every changed position and its six direct neighbours. Both the
        // positions themselves and all neighbours are included in the server tick packet: when a
        // brush (Painter, Freehand Draw, ...) drops a block into a stream, the surrounding water
        // must receive a tick to re-route around it and to dry up the cut-off flow below.
        // `seeded` tracks positions currently sitting in `queue` so cascading updates do not enqueue duplicates.
        forwards.forEach((x, y, z, state) -> {
            recordTickPosition(x, y, z);
            long self = BlockPos.asLong(x, y, z);
            if (y >= minY && y <= maxY && seeded.add(self)) {
                queue.add(self);
            }
            for (Direction direction : DIRECTIONS) {
                long neighbor = BlockPos.offset(self, direction);
                int ny = BlockPos.getY(neighbor);
                recordTickPosition(BlockPos.getX(neighbor), ny, BlockPos.getZ(neighbor));
                if (ny >= minY && ny <= maxY && seeded.add(neighbor)) {
                    queue.add(neighbor);
                }
            }
        });

        int processed = 0;
        while (queue.size() > 0 && processed < MAX_CASCADED_UPDATES) {
            long pos = queue.poll();
            seeded.remove(pos);
            processed++;
            int x = BlockPos.getX(pos);
            int y = BlockPos.getY(pos);
            int z = BlockPos.getZ(pos);
            if (y < minY || y > maxY) {
                continue;
            }

            BlockPos self = BlockPos.of(pos);
            BlockState current = overlay.getBlockState(self);
            if (current.isAir()) {
                continue;
            }

            // Recompute the shape against all six neighbours, exactly like vanilla's
            // updateNeighbourShapes, but reading through the overlay.
            BlockState updated = current;
            for (Direction direction : DIRECTIONS) {
                neighborPos.setWithOffset(self, direction);
                //? if >=1.21.2 {
                // 1.21.2+ takes a read accessor for the new states plus the writable level.
                updated = updated.updateShape(overlay, level, self, direction, neighborPos,
                    overlay.getBlockState(neighborPos), random);
                //?} else {
                /*// 1.21.1 and older: the 5-argument overload takes a LevelAccessor, which the
                // overlay implements by delegating everything to the level below.
                updated = updated.updateShape(direction, overlay.getBlockState(neighborPos), overlay, self, neighborPos);
                 *///?}
                if (updated.isAir()) {
                    break;
                }
            }

            if (updated != current) {
                if (backwards.get(x, y, z) == null) {
                    // Record the pre-push world state for undo, unless the brush already stored
                    // its own original for this position.
                    backwards.set(x, y, z, level.getBlockState(self));
                }
                forwards.set(x, y, z, updated);
                recordTickPosition(x, y, z);
                for (Direction direction : DIRECTIONS) {
                    long neighbor = BlockPos.offset(pos, direction);
                    int ny = BlockPos.getY(neighbor);
                    recordTickPosition(BlockPos.getX(neighbor), ny, BlockPos.getZ(neighbor));
                    // The change may break or reshape its own neighbours: re-check them too.
                    if (ny >= minY && ny <= maxY && seeded.add(neighbor)) {
                        queue.add(neighbor);
                    }
                }
            }
        }
    }

    /** Adds a position to the server tick packet; {@link PositionSet} deduplicates. */
    private static void recordTickPosition(int x, int y, int z) {
        if (pendingTickPositions == null) {
            return;
        }
        pendingTickPositions.add(x, y, z);
        // Split oversized strokes (diagonal Freehand Draw) into several precise packets instead
        // of one huge bounding box.
        if (pendingTickPositions.count() >= TickSpreadTracker.MAX_POSITIONS_PER_PACKET) {
            flushTickPositions();
        }
    }

    /** Queues the accumulated tick positions (gated on the tickBlocks setting). */
    private static void flushTickPositions() {
        PositionSet positions = pendingTickPositions;
        if (positions == null || positions.isEmpty() || !tickBlocks || !serverCanTickBlocks()) {
            pendingTickPositions = null;
            return;
        }
        pendingTickPositions = new PositionSet();
        ResourceKey<Level> world = pendingWorld;
        if (world != null) {
            TickSpreadTracker.enqueueTickPackets(world, positions);
            pendingTickQueued = true;
        }
    }

    // ---- overlay level reader ----

    /**
     * Delegates everything to the real {@link ClientLevel} except {@link #getBlockState} and
     * {@link #getFluidState}, which first consult the pushed {@code forwards} buffer. This is the
     * only way {@code updateShape}/{@code canSurvive} can see the new blocks that are not in the
     * world yet.
     *
     * <p>On 1.21.1 and older {@code BlockState.updateShape} expects a {@link LevelAccessor}, so the
     * reader additionally implements that interface (delegating to {@link #base}); on 1.21.2+ the
     * reader/accessor pair is passed to the overload directly.</p>
     */
    //? if <1.21.2 {
    /*private static final class OverlayLevelReader implements LevelReader, LevelAccessor {
     *///?} else {
    private static final class OverlayLevelReader implements LevelReader {
    //?}
        private final ClientLevel base;
        private final BlockBuffer forwards;

        OverlayLevelReader(ClientLevel base, BlockBuffer forwards) {
            this.base = base;
            this.forwards = forwards;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            BlockState state = forwards.get(pos.getX(), pos.getY(), pos.getZ());
            return state != null ? state : base.getBlockState(pos);
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            BlockState state = forwards.get(pos.getX(), pos.getY(), pos.getZ());
            return state != null ? state.getFluidState() : base.getFluidState(pos);
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return base.getBlockEntity(pos);
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return base.getLightEngine();
        }

        @Override
        public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean load) {
            return base.getChunk(chunkX, chunkZ, status, load);
        }

        @Override
        public boolean hasChunk(int chunkX, int chunkZ) {
            return base.hasChunk(chunkX, chunkZ);
        }

        @Override
        public int getHeight(Heightmap.Types type, int x, int z) {
            return base.getHeight(type, x, z);
        }

        @Override
        public int getSkyDarken() {
            return base.getSkyDarken();
        }

        @Override
        public BiomeManager getBiomeManager() {
            return base.getBiomeManager();
        }

        @Override
        public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
            return base.getUncachedNoiseBiome(x, y, z);
        }

        @Override
        public Holder<Biome> getNoiseBiome(int x, int y, int z) {
            return base.getUncachedNoiseBiome(x, y, z);
        }

        @Override
        public boolean isClientSide() {
            return base.isClientSide();
        }

        @Override
        public int getSeaLevel() {
            return base.getSeaLevel();
        }

        @Override
        public DimensionType dimensionType() {
            return base.dimensionType();
        }

        @Override
        public WorldBorder getWorldBorder() {
            return base.getWorldBorder();
        }

        @Override
        public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
            return base.getChunkForCollisions(chunkX, chunkZ);
        }

        @Override
        public java.util.List<VoxelShape> getEntityCollisions(Entity entity, AABB box) {
            return base.getEntityCollisions(entity, box);
        }

        @Override
        public net.minecraft.core.RegistryAccess registryAccess() {
            return base.registryAccess();
        }

        @Override
        public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
            return base.enabledFeatures();
        }

        //? if >=1.21.11 {
        @Override
        public net.minecraft.world.attribute.EnvironmentAttributeReader environmentAttributes() {
            return base.environmentAttributes();
        }
        //?}

        //? if >=1.21.2 && <26.1 {
        /*// 1.21.2-1.21.11 keep the shade lookup abstract on LevelReader.
        @Override
        public float getShade(Direction direction, boolean shade) {
            return base.getShade(direction, shade);
        }
         *///?}

        //? if <1.21.2 {
        /*// Extra abstract methods of the 1.20.1/1.21.1 LevelAccessor chain (implemented by
        // ClientLevel; delegated so updateShape's canSurvive checks read the real level).
        @Override
        public float getShade(Direction direction, boolean shade) {
            return base.getShade(direction, shade);
        }

        @Override
        public void levelEvent(Player player, int type, BlockPos pos, int data) {
            base.levelEvent(player, type, pos, data);
        }

        @Override
        public void addParticle(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
                                double xSpeed, double ySpeed, double zSpeed) {
            base.addParticle(options, x, y, z, xSpeed, ySpeed, zSpeed);
        }

        @Override
        public void playSound(Player player, BlockPos pos, net.minecraft.sounds.SoundEvent sound,
                              net.minecraft.sounds.SoundSource source, float volume, float pitch) {
            base.playSound(player, pos, sound, source, volume, pitch);
        }

        @Override
        public RandomSource getRandom() {
            return base.getRandom();
        }

        @Override
        public net.minecraft.world.level.chunk.ChunkSource getChunkSource() {
            return base.getChunkSource();
        }

        @Override
        public net.minecraft.server.MinecraftServer getServer() {
            return base.getServer();
        }

        @Override
        public net.minecraft.world.DifficultyInstance getCurrentDifficultyAt(BlockPos pos) {
            return base.getCurrentDifficultyAt(pos);
        }

        @Override
        public net.minecraft.world.level.storage.LevelData getLevelData() {
            return base.getLevelData();
        }

        @Override
        public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.material.Fluid> getFluidTicks() {
            return base.getFluidTicks();
        }

        @Override
        public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
            return base.getBlockTicks();
        }

        @Override
        public long nextSubTickCount() {
            return base.nextSubTickCount();
        }

        @Override
        public java.util.List<? extends Player> players() {
            return base.players();
        }

        @Override
        public <T extends Entity> java.util.List<T> getEntities(
                net.minecraft.world.level.entity.EntityTypeTest<Entity, T> type, AABB box,
                java.util.function.Predicate<? super T> predicate) {
            return base.getEntities(type, box, predicate);
        }

        @Override
        public java.util.List<Entity> getEntities(Entity except, AABB box,
                                                  java.util.function.Predicate<? super Entity> predicate) {
            return base.getEntities(except, box, predicate);
        }

        @Override
        public boolean isFluidAtPosition(BlockPos pos, java.util.function.Predicate<FluidState> predicate) {
            return predicate.test(getFluidState(pos));
        }

        @Override
        public boolean isStateAtPosition(BlockPos pos, java.util.function.Predicate<BlockState> predicate) {
            return predicate.test(getBlockState(pos));
        }

        @Override
        public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
            return base.setBlock(pos, state, flags, recursionLeft);
        }

        @Override
        public boolean removeBlock(BlockPos pos, boolean move) {
            return base.removeBlock(pos, move);
        }

        @Override
        public boolean destroyBlock(BlockPos pos, boolean drop, Entity breakingEntity, int limit) {
            return base.destroyBlock(pos, drop, breakingEntity, limit);
        }
         *///?}

        // The gameEvent signature changed in 1.21: the event became a registry holder.
        //? if >=1.21 && <1.21.2 {
        /*@Override
        public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
            base.gameEvent(event, pos, context);
        }
         *///?}
        //? if <1.21 {
        /*@Override
        public void gameEvent(GameEvent event, Vec3 pos, GameEvent.Context context) {
            base.gameEvent(event, pos, context);
        }
         *///?}
    }

    // ---- primitive collections (no fastutil dependency) ----

    /** Growable FIFO queue of packed positions. */
    private static final class LongQueue {
        private long[] data;
        private int head;
        private int size;

        LongQueue(int capacity) {
            this.data = new long[Math.max(8, capacity)];
        }

        int size() {
            return size;
        }

        void add(long value) {
            if (size == data.length) {
                long[] grown = new long[data.length * 2];
                int first = Math.min(size, data.length - head);
                System.arraycopy(data, head, grown, 0, first);
                System.arraycopy(data, 0, grown, first, size - first);
                data = grown;
                head = 0;
            }
            data[(head + size) % data.length] = value;
            size++;
        }

        long poll() {
            long value = data[head];
            head = (head + 1) % data.length;
            size--;
            return value;
        }
    }

    /** Open-addressing set of packed positions, zero-free keys with a separate flag for 0L. */
    private static final class LongSet {
        private long[] keys;
        private int mask;
        private int count;
        private boolean hasZero;

        LongSet(int capacity) {
            int cap = 16;
            while (cap < capacity * 2) {
                cap <<= 1;
            }
            keys = new long[cap];
            mask = cap - 1;
        }

        private static int hash(long value) {
            value ^= value >>> 33;
            value *= 0xff51afd7ed55819dL;
            value ^= value >>> 33;
            return (int) (value ^ (value >>> 32));
        }

        boolean add(long value) {
            if (value == 0) {
                if (hasZero) {
                    return false;
                }
                hasZero = true;
                count++;
                return true;
            }
            long[] localKeys = keys;
            int index = hash(value) & mask;
            long key;
            while ((key = localKeys[index]) != 0) {
                if (key == value) {
                    return false;
                }
                index = (index + 1) & mask;
            }
            localKeys[index] = value;
            count++;
            if (count > localKeys.length * 3 / 4) {
                grow();
            }
            return true;
        }

        void remove(long value) {
            if (value == 0) {
                if (hasZero) {
                    hasZero = false;
                    count--;
                }
                return;
            }
            long[] localKeys = keys;
            int index = hash(value) & mask;
            long key;
            while ((key = localKeys[index]) != 0) {
                if (key == value) {
                    count--;
                    int hole = index;
                    while (true) {
                        index = (index + 1) & mask;
                        long next = localKeys[index];
                        if (next == 0) {
                            localKeys[hole] = 0;
                            return;
                        }
                        int natural = hash(next) & mask;
                        if ((index > hole && (natural <= hole || natural > index))
                            || (index < hole && (natural <= hole && natural > index))) {
                            localKeys[hole] = next;
                            hole = index;
                        }
                    }
                }
                index = (index + 1) & mask;
            }
        }

        private void grow() {
            long[] oldKeys = keys;
            long[] grown = new long[oldKeys.length * 2];
            mask = grown.length - 1;
            for (long key : oldKeys) {
                if (key != 0) {
                    int index = hash(key) & mask;
                    while (grown[index] != 0) {
                        index = (index + 1) & mask;
                    }
                    grown[index] = key;
                }
            }
            keys = grown;
        }
    }

    // ---- config ----

    private static void load() {
        AxiomUtilities.migrateOldConfig();
        if (!Files.isRegularFile(CONFIG)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(CONFIG, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject()) {
                return;
            }
            JsonObject obj = root.getAsJsonObject();
            triggerUpdates = obj.has("triggerUpdates") && obj.get("triggerUpdates").getAsBoolean();
            tickBlocks = obj.has("tickBlocks") && obj.get("tickBlocks").getAsBoolean();
        } catch (Exception e) {
            AxiomUtilities.LOG.warn("Failed to read {}", CONFIG, e);
        }
    }

    private static synchronized void save() {
        JsonObject root = new JsonObject();
        root.addProperty("triggerUpdates", triggerUpdates);
        root.addProperty("tickBlocks", tickBlocks);
        try (Writer writer = Files.newBufferedWriter(CONFIG, StandardCharsets.UTF_8)) {
            GSON.toJson(root, writer);
        } catch (Exception e) {
            AxiomUtilities.LOG.warn("Failed to save {}", CONFIG, e);
        }
    }
}
