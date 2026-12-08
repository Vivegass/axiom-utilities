package dev.axiomutilities;

import com.moulberry.axiom.collections.PositionSet;
import com.moulberry.axiom.packets.AxiomServerboundTickBlocks;
import com.moulberry.axiom.world_modification.BlockBuffer;
import com.moulberry.axiom.world_modification.BlockOrBiomeBuffer;
import com.moulberry.axiom.world_modification.Dispatcher;
import com.moulberry.axiom.world_modification.HistoryBuffer;
import com.moulberry.axiom.world_modification.HistoryEntry;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Makes Axiom's server-side block ticks (fluid flow, falling sand, ...) fully undoable with
 * Ctrl+Z, and guarantees that {@link AxiomServerboundTickBlocks} is processed by the server
 * <em>after</em> the blocks of the stroke itself (order guarantee for Freehand Draw).
 *
 * <h2>How the server consequences are captured (undo support)</h2>
 * After a stroke with "Tick blocks" enabled, the vanilla server ticks the touched fluids every
 * few ticks and spreads them far beyond the stroke. Axiom's {@code Ctrl+Z} only reverts the
 * buffers of the pushed {@link HistoryEntry}, so the spread used to stay in the world and flooded
 * back into the reverted area. This class opens a tracking session for the entry:
 * <ol>
 *   <li>{@code ClientLevelMixin} reports every <em>server-verified</em> block change that actually
 *       lands in the {@link ClientLevel} ({@code setServerVerifiedBlockState}) here. Changes Axiom
 *       applies itself never go through that method (they arrive as whole chunk packets), so the
 *       stroke itself is never double-recorded.</li>
 *   <li>A change is accepted when its position is inside the tracked zone or adjacent to it - the
 *       zone grows dynamically along the chain of spreading water / falling blocks.</li>
 *   <li>The original state is written into {@code entry.backwards()} (only where it is still
 *       empty) and the server state into {@code entry.forwards()}. Undo therefore reverts the
 *       whole waterfall, and Redo restores the final picture.</li>
 * </ol>
 * The session ends on the next {@code Dispatcher.push}, on {@code Dispatcher.undo}, on a world
 * change, after the idle timeout, once the safety limit is reached - or as soon as its entry is
 * no longer the topmost entry of {@code Dispatcher.history}. A third-party mod that inserts an
 * entry into the {@link HistoryBuffer} directly (bypassing {@code Dispatcher.push}) buries the
 * tracked entry; from that moment on, recording server updates into it would corrupt the
 * undo/redo of the entries above it, so the session is closed cleanly instead.
 *
 * <h2>Order guarantee for the tick packet</h2>
 * {@code Dispatcher.push} may still be queueing {@code AxiomServerboundSetBuffer} packets after it
 * returns: either via {@code Dispatcher.dispatchTasks} (throttled sends) or via an asynchronous
 * {@code IntegratedServer.submit} in singleplayer. Sending the tick packet immediately can make it
 * arrive on the server before the chunk sections are written, so the ticks would run against the
 * old world. Tick packets are therefore held in a small queue and flushed from
 * {@code Dispatcher.tick} only when the dispatch queue is empty and at least a full client tick
 * (plus one extra barrier tick in singleplayer) has passed.
 */
public final class TickSpreadTracker {
    /** Defensive limit on the tracked spread of one history entry. */
    public static final int MAX_TRACKED_POSITIONS = 100_000;
    /** Positions per {@link AxiomServerboundTickBlocks}: above this the set is split into several packets. */
    public static final int MAX_POSITIONS_PER_PACKET = 100_000;
    /** Client ticks without any tracked server update before a session is dropped. */
    private static final int IDLE_TIMEOUT_TICKS = 100;
    /** Client ticks of extra patience when reflection on the dispatch queue is unavailable. */
    private static final int FALLBACK_BARRIER_TICKS = 5;
    /** Extra barrier ticks in singleplayer, where the buffer is applied via IntegratedServer.submit. */
    private static final int SINGLEPLAYER_BARRIER_TICKS = 2;
    /** Minimum barrier ticks on servers, where the buffer is sent through Dispatcher.dispatchTasks. */
    private static final int MIN_BARRIER_TICKS = 1;

    private static final Direction[] DIRECTIONS = Direction.values();

    private TickSpreadTracker() {
    }

    /** Tracking session for one pushed history entry. */
    private static final class Session {
        final HistoryEntry<BlockOrBiomeBuffer> entry;
        final ClientLevel level;
        /** Every accepted server-ticked position plus the seeding stroke + 1-block shell. */
        final LongOpenHashSet zone = new LongOpenHashSet(1024);
        int idleTicks;
        boolean overLimit;

        Session(HistoryEntry<BlockOrBiomeBuffer> entry, ClientLevel level) {
            this.entry = entry;
            this.level = level;
        }
    }

    private static Session active;
    private static long clientTicks;

    /** Set at the HEAD of {@code Dispatcher.undo}, consumed at its TAIL. */
    private static Session pendingUndo;

    /** Capture slot shared by the HEAD/TAIL injections of {@code setServerVerifiedBlockState}. */
    private static long capturedPos;
    private static BlockState capturedOldState;

    /** Sentinel owner for stroke tick packets queued before {@link #beginTracking} binds the entry. */
    private static final Object UNATTACHED = new Object();

    /** One deferred {@link AxiomServerboundTickBlocks} waiting for the dispatch queue to drain. */
    private record Deferred(
        AxiomServerboundTickBlocks packet,
        ClientLevel level,
        Object owner,
        boolean singleplayer,
        long enqueuedTick
    ) {
    }

    private static final List<Deferred> deferredPackets = new ArrayList<>();

    private static volatile Field dispatcherHistoryField;
    private static volatile Field dispatcherTasksField;
    private static volatile boolean dispatchQueueReflectionBroken;

    // ---- session lifecycle (called from DispatcherMixin / BlockUpdateOptions) ----

    /**
     * Opens a tracking session for {@code entry}. The tracked zone is seeded with every position
     * of the change plus its six direct neighbours - exactly the area the server tick packets
     * cover. Called at the TAIL of {@code Dispatcher.push}.
     */
    public static void beginTracking(HistoryEntry<BlockOrBiomeBuffer> entry, ClientLevel level) {
        if (entry == null || level == null) {
            return;
        }
        BlockOrBiomeBuffer forwardsBuffer = entry.forwards();
        if (!(forwardsBuffer instanceof BlockBuffer forwards)
            || !(entry.backwards() instanceof BlockBuffer)) {
            return;
        }
        Session session = new Session(entry, level);
        if (!isHistoryTop(session)) {
            // The push never landed on top of the history stack (permission-denied push, or a
            // foreign HistoryBuffer write in the same tick): the entry is not the one the next
            // undo would revert, so tracking - and recording into it - would be wrong from the
            // very start.
            return;
        }
        for (int i = 0; i < deferredPackets.size(); i++) {
            Deferred d = deferredPackets.get(i);
            if (d.owner() == UNATTACHED && d.level() == level && d.enqueuedTick() == clientTicks) {
                deferredPackets.set(i, new Deferred(d.packet(), d.level(), entry, d.singleplayer(), d.enqueuedTick()));
            }
        }
        forwards.forEach((x, y, z, state) -> {
            if (session.zone.size() >= MAX_TRACKED_POSITIONS) {
                return;
            }
            long self = BlockPos.asLong(x, y, z);
            session.zone.add(self);
            for (Direction direction : DIRECTIONS) {
                session.zone.add(BlockPos.offset(self, direction));
            }
        });
        active = session;
    }

    /** HEAD of {@code Dispatcher.undo}: stop tracking so late spreads no longer touch the entry. */
    public static void onUndoStart() {
        Session session = active;
        if (session == null) {
            return;
        }
        if (!isHistoryTop(session)) {
            // Our entry is buried somewhere deeper in the stack (a foreign HistoryBuffer write
            // pushed entries above it): closing cleanly here guarantees that this undo - and any
            // later one - can never receive server-verified blocks that do not belong to it.
            active = null;
            pendingUndo = null;
            return;
        }
        pendingUndo = session;
        active = null;
    }

    /** TAIL of {@code Dispatcher.undo}: settle the boundary of the reverted zone on the server. */
    public static void onUndoEnd() {
        Session session = pendingUndo;
        pendingUndo = null;
        if (session == null) {
            return;
        }
        HistoryEntry<?> undone = historyEntryUndoneByLastUndo();
        if (undone == session.entry) {
            deferredPackets.removeIf(d -> d.owner() == session.entry);
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft.level;
            if (level != null && level == session.level
                && BlockUpdateOptions.isTickBlocksEnabled() && BlockUpdateOptions.serverCanTickBlocks()) {
                enqueueBoundaryTick(session, level);
            }
        } else if (undone == null && isHistoryTop(session)) {
            // Nothing was actually undone: Dispatcher.undo exited early (no permission, nothing
            // to undo, a modifier blocked the top entry or the selection history was undone
            // instead) and our entry is still the topmost one - keep tracking.
            active = session;
        }
        // Otherwise the undo reverted a different entry (or our entry can no longer be verified
        // as the top one): the session stays closed, so the entry is never written into again.
    }

    /** TAIL of {@code Dispatcher.tick}: runs once per client tick. */
    public static void onClientTick() {
        clientTicks++;
        Minecraft minecraft = Minecraft.getInstance();
        Session session = active;
        if (session != null
            && (minecraft.level != session.level
                || ++session.idleTicks > IDLE_TIMEOUT_TICKS
                || !isHistoryTop(session))) {
            if (minecraft.level == session.level && session.idleTicks <= IDLE_TIMEOUT_TICKS) {
                // The entry lost its place at the top of the history stack (a foreign mod pushed
                // a new entry directly into Dispatcher.history): close the session cleanly, so
                // late server updates can never be recorded into the buried entry.
                AxiomUtilities.LOG.debug(
                    "Tick spread tracking stopped: the tracked history entry is no longer the topmost one");
            }
            active = null;
        }
        flushDeferredPackets(minecraft);
    }

    // ---- capture of server-verified block updates (called from ClientLevelMixin) ----

    public static boolean hasActiveSession() {
        return active != null;
    }

    /** HEAD of {@code setServerVerifiedBlockState}: remember the state that is about to be replaced. */
    public static void captureOldState(BlockPos pos, BlockState oldState) {
        capturedPos = pos.asLong();
        capturedOldState = oldState;
    }

    /** TAIL of {@code setServerVerifiedBlockState}: returns the captured old state for this position. */
    public static BlockState consumeCaptured(BlockPos pos) {
        BlockState oldState = capturedOldState;
        long captured = capturedPos;
        capturedPos = 0L;
        capturedOldState = null;
        return (oldState != null && captured == pos.asLong()) ? oldState : null;
    }

    /**
     * A server block update really landed in the world. If it belongs to the tracked spread,
     * record the original state for undo and the final state for redo, and grow the zone.
     */
    public static void onServerBlockUpdate(ClientLevel level, BlockPos pos, BlockState oldState, BlockState newState) {
        if (oldState == null || oldState == newState) {
            return;
        }
        Session session = active;
        if (session == null || session.overLimit || level != session.level) {
            return;
        }
        if (!isHistoryTop(session)) {
            // The tracked entry is buried below newer history entries: never record server blocks
            // into it - undo/redo of the entries above it would replay the wrong world picture.
            active = null;
            return;
        }
        BlockOrBiomeBuffer forwardsBuffer = session.entry.forwards();
        BlockOrBiomeBuffer backwardsBuffer = session.entry.backwards();
        if (!(forwardsBuffer instanceof BlockBuffer forwards)
            || !(backwardsBuffer instanceof BlockBuffer backwards)) {
            active = null;
            return;
        }

        long packed = pos.asLong();
        boolean tracked = session.zone.contains(packed);
        if (!tracked) {
            for (Direction direction : DIRECTIONS) {
                if (session.zone.contains(BlockPos.offset(packed, direction))) {
                    tracked = true;
                    break;
                }
            }
        }
        if (!tracked) {
            return;
        }
        session.idleTicks = 0;
        if (session.zone.size() >= MAX_TRACKED_POSITIONS) {
            session.overLimit = true;
            AxiomUtilities.LOG.warn("Tick spread tracking limit of {} blocks reached, stopping", MAX_TRACKED_POSITIONS);
            return;
        }

        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (backwards.get(x, y, z) == null) {
            // The brush did not store an original state here: record the pre-spread state for undo.
            backwards.set(x, y, z, oldState);
        }
        forwards.set(x, y, z, newState);
        session.zone.add(packed);
    }

    // ---- deferred AxiomServerboundTickBlocks ----

    /**
     * Queues a tick packet for {@code positions}. Callers must keep the set within
     * {@link #MAX_POSITIONS_PER_PACKET} and split larger changes themselves, so the server always
     * ticks exactly the stroke + 1-block shell instead of a huge bounding box.
     */
    public static void enqueueTickPackets(ResourceKey<Level> world, PositionSet positions) {
        enqueueInternal(world, positions, UNATTACHED);
    }

    private static void enqueueInternal(ResourceKey<Level> world, PositionSet positions, Object owner) {
        if (world == null || positions == null || positions.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (minecraft.getConnection() == null || level == null || level.dimension() != world) {
            return;
        }
        if (positions.count() > MAX_POSITIONS_PER_PACKET) {
            AxiomUtilities.LOG.warn("Tick blocks position set of {} exceeds the packet limit and is skipped",
                positions.count());
            return;
        }
        deferredPackets.add(new Deferred(new AxiomServerboundTickBlocks(world, positions),
            level, owner, minecraft.hasSingleplayerServer(), clientTicks));
    }

    private static void flushDeferredPackets(Minecraft minecraft) {
        if (deferredPackets.isEmpty()) {
            return;
        }
        ClientLevel currentLevel = minecraft.level;
        if (minecraft.getConnection() == null || currentLevel == null) {
            deferredPackets.clear();
            return;
        }
        boolean queueEmpty = isDispatchQueueEmpty();
        List<Deferred> remaining = new ArrayList<>(deferredPackets.size());
        for (Deferred deferred : deferredPackets) {
            if (deferred.level() != currentLevel) {
                continue;
            }
            int barrier = deferred.singleplayer ? SINGLEPLAYER_BARRIER_TICKS : MIN_BARRIER_TICKS;
            if (dispatchQueueReflectionBroken) {
                barrier = FALLBACK_BARRIER_TICKS;
            }
            if (queueEmpty && clientTicks - deferred.enqueuedTick() >= barrier) {
                try {
                    deferred.packet().send();
                } catch (Exception e) {
                    AxiomUtilities.LOG.warn("Failed to send tick blocks packet", e);
                }
            } else {
                remaining.add(deferred);
            }
        }
        deferredPackets.clear();
        deferredPackets.addAll(remaining);
    }

    /** True when no {@code AxiomServerboundSetBuffer} is queued or in flight in {@code Dispatcher}. */
    private static boolean isDispatchQueueEmpty() {
        Field field = dispatcherTasksField;
        try {
            if (field == null) {
                field = Dispatcher.class.getDeclaredField("dispatchTasks");
                field.setAccessible(true);
                dispatcherTasksField = field;
            }
            List<?> tasks = (List<?>) field.get(null);
            return tasks == null || tasks.isEmpty();
        } catch (Throwable t) {
            dispatchQueueReflectionBroken = true;
            AxiomUtilities.LOG.warn("Cannot read Dispatcher.dispatchTasks, falling back to a fixed delay", t);
            return true;
        }
    }

    // ---- undo boundary ----

    /**
     * Ticks the 1-block shell around the reverted zone: neighbouring fluids and falling blocks get
     * re-evaluated by the server immediately, so no phantom streams survive the undo.
     */
    private static void enqueueBoundaryTick(Session session, ClientLevel level) {
        PositionSet shell = new PositionSet();
        LongIterator it = session.zone.iterator();
        while (it.hasNext()) {
            long packed = it.nextLong();
            for (Direction direction : DIRECTIONS) {
                long neighbor = BlockPos.offset(packed, direction);
                if (!session.zone.contains(neighbor)) {
                    shell.add(BlockPos.getX(neighbor), BlockPos.getY(neighbor), BlockPos.getZ(neighbor));
                    if (shell.count() >= MAX_POSITIONS_PER_PACKET) {
                        enqueueInternal(level.dimension(), shell, null);
                        shell = new PositionSet();
                    }
                }
            }
        }
        enqueueInternal(level.dimension(), shell, null);
    }

    // ---- reflection into Dispatcher ----

    /**
     * True while {@code session.entry} is the topmost (currently applied) entry of Axiom's history
     * stack - the entry the next {@code Dispatcher.undo} would revert. {@code HistoryBuffer}
     * starts with {@code position == -1}, {@code push} appends the entry and then increments
     * {@code position} (so the just-pushed entry sits at {@code entries.get(position)}), and
     * {@code undo} reads {@code entries.get(position)} before decrementing it - the same indexing
     * {@link #historyEntryUndoneByLastUndo} relies on with {@code position + 1}. Only a topmost
     * entry may receive server-verified block updates: writing into a buried entry would corrupt
     * the undo/redo of the entries above it.
     */
    private static boolean isHistoryTop(Session session) {
        HistoryBuffer<?> history = axiomHistory();
        if (history == null) {
            // Fail closed: without access to the history we cannot verify where the entry sits,
            // so recording into it is not allowed.
            return false;
        }
        try {
            int position = history.getPosition();
            return position >= 0 && position < history.getSize()
                && history.getHistoryEntry(position) == session.entry;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The entry the last {@code Dispatcher.undo} reverted, or null if nothing was undone. */
    private static HistoryEntry<?> historyEntryUndoneByLastUndo() {
        HistoryBuffer<?> history = axiomHistory();
        if (history == null) {
            return null;
        }
        try {
            // HistoryBuffer.undo reads entries.get(position) and then decrements position.
            int index = history.getPosition() + 1;
            if (index < 0 || index >= history.getSize()) {
                return null;
            }
            return history.getHistoryEntry(index);
        } catch (Throwable t) {
            return null;
        }
    }

    private static HistoryBuffer<?> axiomHistory() {
        Field field = dispatcherHistoryField;
        try {
            if (field == null) {
                field = Dispatcher.class.getDeclaredField("history");
                field.setAccessible(true);
                dispatcherHistoryField = field;
            }
            return (HistoryBuffer<?>) field.get(null);
        } catch (Throwable t) {
            AxiomUtilities.LOG.warn("Cannot access Dispatcher.history", t);
            return null;
        }
    }
}
