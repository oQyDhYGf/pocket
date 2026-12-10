package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Brings one map (a dimension, or its caverns) up to date with every chunk the server has saved, in
 * the background, whether the map screen is open or not.
 *
 * <p>It lists the dimension's regions, reads their headers a few regions at a time, and compares
 * each saved chunk's stamp with the one the map keeps: a chunk the map lacks is asked for, one
 * whose stamp differs is checked by its hash, and one whose stamp matches costs nothing. Running it
 * again therefore skips what an earlier sync (or the map view) already brought up to date, so a
 * stopped sync resumes for free. Chunks the client has loaded are recorded live and skipped.
 *
 * <p>Regions are worked through one at a time, nearest to the player first, which keeps the
 * server's reads within one region file. A map tile covers exactly one region, so a region's header
 * is compared with one tile. Client thread only.
 */
public final class MapSync {
    public enum Phase {
        IDLE,
        LISTING,
        SYNCING,
        DONE,
        CANCELLED,
        FAILED
    }

    public enum Failure {
        NONE,
        /** The server does not allow map sync. */
        DISABLED,
        /** The server allows map sync for operators only. */
        OPERATORS_ONLY,
        /** The server stopped answering. */
        NO_ANSWER
    }

    /** What a sync needs from the map service. */
    interface Host {
        @Nullable MapTileStore store();

        int nextRequestId();

        void send(CustomPacketPayload payload);

        /** Chunks the client has loaded are recorded live, so a sync never asks about them. */
        boolean loadedByClient(String key, int chunkX, int chunkZ);

        /** The sync ended by itself: done, or failed. */
        void finished(MapSync sync);

        /**
         * Whether to sync fast: as fast as the server can read the chunks, past the player's rate
         * limit. The server serves it so only when it allows it, so this asks for it only then.
         */
        boolean fast();
    }

    /** A surface request the sync awaits. */
    record Sent(
            Region region,
            String key,
            long[] chunks,
            long[] hashes,
            long[] stamps,
            boolean unseen,
            long sentNanos) {}

    /** What a region's header asks of the map. */
    record Plan(long[] unseen, long[] checks, long[] hashes, long[] stamps, int upToDate) {}

    /** A chunk filter by position. */
    interface ChunkFilter {
        boolean test(int chunkX, int chunkZ);
    }

    static final int UNSEEN_BATCH = 32;
    static final int FAST_UNSEEN_BATCH = MapPayloads.MAX_SURFACE_CHUNKS;
    static final int CHECK_BATCH = MapPayloads.MAX_SURFACE_CHUNKS;
    static final int MAX_IN_FLIGHT = 2;

    /** Requests a fast sync keeps waiting, so the server always has the next ones. */
    static final int FAST_IN_FLIGHT = 6;

    static final int MAX_ATTEMPTS = 4;

    /**
     * How long the server may stay silent before what it was asked is asked again. The server
     * answers the map view first, so a sync's requests can wait long while the view keeps it busy;
     * they only time out once the server stops answering anything.
     */
    static final long ANSWER_TIMEOUT_NANOS = 30_000_000_000L;

    /** How long a request may wait while the server keeps answering others. */
    static final long MAX_WAIT_NANOS = 600_000_000_000L;

    /** Timed-out requests whose answers are still saved if they arrive. */
    private static final int MAX_LATE = 2 * FAST_IN_FLIGHT * MAX_ATTEMPTS;

    static final long RETRY_DELAY_NANOS = 3_000_000_000L;
    private static final int MAX_HEADER_ATTEMPTS = 3;

    /** Regions read ahead of the work, so the next one is ready when one ends. */
    private static final int MAX_OPEN_REGIONS = 32;

    /** Fewer chunks than this waiting to be asked about lets the next headers be read. */
    private static final int LOOKAHEAD_CHUNKS = 2 * MapRegions.CHUNKS;

    // The work left is counted as the server charges it, in surface tokens (MapTokenBucket): a
    // region header read costs 1, a chunk surface sent costs 1, and an unchanged chunk checked
    // costs an eighth. Chunks up to date by stamp are never asked about and cost nothing.
    static final double HEADER_COST = 1.0;
    static final double UNCHANGED_COST = 0.125;

    // Until a checked chunk has been answered, how many of them are taken to have changed.
    private static final double PRIOR_CHANGED_SHARE = 0.25;

    // Until a region has been planned, how much work a sector of region file is taken to hold:
    // a saved chunk takes two or three 4 KiB sectors, and none of them is on the map yet.
    private static final double PRIOR_WORK_PER_SECTOR = 0.4;

    // A region file's own header takes its first two sectors.
    private static final int HEADER_SECTORS = 2;

    // The speed is measured over the last minute, so the estimate follows the server's pace: the
    // map view, served first, can slow a sync down for a while.
    private static final long RATE_WINDOW_NANOS = 60_000_000_000L;
    private static final long RATE_SAMPLE_NANOS = 5_000_000_000L;
    static final long ETA_MIN_NANOS = 10_000_000_000L;

    private final Host host;

    private Phase phase = Phase.IDLE;
    private Failure failure = Failure.NONE;
    private String key;
    private Identifier dimension;
    private boolean underRoof;
    private int firstRequestId;
    private int listingId;
    private long listingSentNanos;

    private long[] regions = new long[0];
    private final Long2IntOpenHashMap regionSectors = new Long2IntOpenHashMap();
    private int nextRegion;
    private int headersId = -1;
    private long[] headersRegions;
    private long headersSentNanos;
    private int headerAttempts;

    private final ArrayDeque<Region> waiting = new ArrayDeque<>();
    private final List<Region> working = new ArrayList<>();
    private final Map<Integer, Sent> inFlight = new HashMap<>();
    private final Map<Integer, Sent> late =
            new LinkedHashMap<>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Integer, Sent> eldest) {
                    return size() > MAX_LATE;
                }
            };
    private long lastAnswerNanos;

    private int regionsDone;
    private int failedRegions;

    // What the work is estimated from: region file sectors not planned yet, and the chunks the
    // planned regions asked for, per sector of their files.
    private long unplannedSectors;
    private long plannedSectors;
    private long plannedUnseen;
    private long plannedChecks;
    private int headersAnswered;
    private long checksAnswered;
    private long checksChanged;
    private double workDone;
    private double shownProgress;
    private final ArrayDeque<RateSample> rateSamples = new ArrayDeque<>();
    private long newChunks;
    private long updatedChunks;
    private long unchangedChunks;
    private long failedChunks;

    MapSync(Host host) {
        this.host = host;
    }

    // ---------------------------------------------------------------------------------------
    // Control
    // ---------------------------------------------------------------------------------------

    /**
     * Starts syncing the map {@code key} (a dimension, or its {@link MapTileStore#cavesKey
     * caverns}) unless a sync is already running.
     */
    boolean start(String key, Identifier dimension, boolean underRoof, long nowNanos) {
        if (running()) return false;
        clear();
        this.key = key;
        this.dimension = dimension;
        this.underRoof = underRoof;
        phase = Phase.LISTING;
        failure = Failure.NONE;
        listingId = host.nextRequestId();
        firstRequestId = listingId;
        listingSentNanos = nowNanos;
        lastAnswerNanos = nowNanos;
        host.send(new MapPayloads.SyncRegionsRequest(dimension, listingId));
        return true;
    }

    /** Stops a running sync at the user's request and tells the server to drop its work. */
    void cancel() {
        if (!running()) return;
        host.send(new MapPayloads.CancelRequest(MapPayloads.CANCEL_SYNC, host.nextRequestId()));
        clearWork();
        phase = Phase.CANCELLED;
    }

    /** Forgets any sync, without a word to the server (the world was left). */
    void reset() {
        clear();
        phase = Phase.IDLE;
        failure = Failure.NONE;
        key = null;
    }

    /** The server no longer lets this player fill the map. */
    void permissionLost() {
        if (running()) fail(Failure.DISABLED);
    }

    private void fail(Failure reason) {
        clearWork();
        failure = reason;
        phase = Phase.FAILED;
        host.finished(this);
    }

    private void clear() {
        clearWork();
        regions = new long[0];
        regionSectors.clear();
        regionsDone = 0;
        failedRegions = 0;
        unplannedSectors = 0;
        plannedSectors = 0;
        plannedUnseen = 0;
        plannedChecks = 0;
        headersAnswered = 0;
        checksAnswered = 0;
        checksChanged = 0;
        workDone = 0;
        shownProgress = 0;
        rateSamples.clear();
        newChunks = 0;
        updatedChunks = 0;
        unchangedChunks = 0;
        failedChunks = 0;
    }

    private void clearWork() {
        nextRegion = regions.length;
        headersId = -1;
        headersRegions = null;
        waiting.clear();
        working.clear();
        inFlight.clear();
        late.clear();
    }

    // ---------------------------------------------------------------------------------------
    // Answers
    // ---------------------------------------------------------------------------------------

    void onRegions(MapPayloads.SyncRegions payload) {
        if (!running() || payload.requestId() < firstRequestId) return;
        if (payload.deny() != MapPayloads.DENY_NONE) {
            fail(
                    payload.deny() == MapPayloads.DENY_OPS_ONLY
                            ? Failure.OPERATORS_ONLY
                            : Failure.DISABLED);
            return;
        }
        if (phase != Phase.LISTING || payload.requestId() != listingId) return;
        regions = payload.regions();
        for (int i = 0; i < regions.length; i++) {
            int sectors = i < payload.sectors().length ? payload.sectors()[i] : 0;
            int data = Math.max(0, sectors - HEADER_SECTORS);
            regionSectors.put(regions[i], data);
            unplannedSectors += data;
        }
        nextRegion = 0;
        phase = Phase.SYNCING;
    }

    /** The server answered something, the map view's requests included: it is still there. */
    void serverAnswered(long nowNanos) {
        lastAnswerNanos = nowNanos;
    }

    void onHeaders(MapPayloads.SyncHeaders payload, long nowNanos) {
        if (phase != Phase.SYNCING || payload.requestId() != headersId) return;
        serverAnswered(nowNanos);
        long[] asked = headersRegions;
        headersId = -1;
        headersRegions = null;
        // Only the regions asked about count, whatever else the answer holds.
        Map<Long, long[]> answered = new HashMap<>();
        for (int i = 0; i < payload.regions().length; i++) {
            long[] stamps = payload.stamps()[i];
            if (stamps != null && stamps.length == MapRegions.CHUNKS) {
                answered.putIfAbsent(payload.regions()[i], stamps);
            }
        }
        headersAnswered += asked.length;
        workDone += asked.length * HEADER_COST;
        for (long region : asked) {
            long[] stamps = answered.get(region);
            if (stamps == null) {
                failedRegions++;
                regionsDone++;
                unplannedSectors -= regionSectors.get(region);
            } else {
                waiting.add(new Region(ChunkPos.getX(region), ChunkPos.getZ(region), stamps));
            }
        }
    }

    /** Takes the awaited surface request with this ID, or {@code null} if it is not the sync's. */
    @Nullable Sent claim(int requestId) {
        return phase == Phase.SYNCING ? inFlight.remove(requestId) : null;
    }

    /**
     * Takes a request that timed out before its answer came, or {@code null}. Its answer is still
     * worth saving, but its chunks were already asked again, so it is not counted.
     */
    @Nullable Sent claimLate(int requestId) {
        return late.remove(requestId);
    }

    /**
     * Counts an answer the map service has applied; {@code surfaces} is how many chunk surfaces it
     * saved from it. Chunks the server could not read are asked again later, a few times.
     */
    void answered(Sent sent, MapPayloads.SurfaceResponse payload, int surfaces, long nowNanos) {
        serverAnswered(nowNanos);
        Region region = sent.region;
        region.inFlight -= sent.chunks.length;
        int ok = 0;
        for (int i = 0; i < sent.chunks.length; i++) {
            if (i >= payload.checkedCount() || payload.unavailableBits().get(i)) {
                retry(region, sent.chunks[i], sent.hashes[i], sent.stamps[i], nowNanos);
            } else {
                region.answered++;
                ok++;
            }
        }
        if (sent.unseen) {
            workDone += ok;
        } else {
            int unchanged = Math.min(ok, payload.unchangedBits().cardinality());
            workDone += unchanged * UNCHANGED_COST + (ok - unchanged);
            checksAnswered += ok;
            checksChanged += ok - unchanged;
        }
        if (sent.unseen) newChunks += surfaces;
        else updatedChunks += surfaces;
        unchangedChunks += payload.unchangedBits().cardinality();
        if (region.done()) completeRegion(region);
        if (host.fast()) sendBatches(nowNanos);
    }

    private void retry(Region region, long chunk, long hash, long stamp, long nowNanos) {
        int attempts = region.attempts.addTo(chunk, 1) + 1;
        if (attempts >= MAX_ATTEMPTS) {
            failedChunks++;
            region.answered++;
            return;
        }
        region.retries.add(new Retry(chunk, hash, stamp, nowNanos + RETRY_DELAY_NANOS * attempts));
    }

    // ---------------------------------------------------------------------------------------
    // Work
    // ---------------------------------------------------------------------------------------

    void tick(long nowNanos) {
        if (phase == Phase.LISTING) {
            if (nowNanos - listingSentNanos > ANSWER_TIMEOUT_NANOS) fail(Failure.NO_ANSWER);
            return;
        }
        if (phase != Phase.SYNCING) return;
        sampleRate(nowNanos);
        MapTileStore store = host.store();
        if (store == null) return;
        expire(nowNanos);
        if (phase != Phase.SYNCING) return;
        requestHeaders(nowNanos);
        planWaiting(store);
        keepTilesLoaded(store);
        promoteRetries(nowNanos);
        sendBatches(nowNanos);
        if (nextRegion >= regions.length
                && headersId == -1
                && waiting.isEmpty()
                && working.isEmpty()
                && inFlight.isEmpty()) {
            phase = Phase.DONE;
            host.finished(this);
        }
    }

    /** Asks again about what the server did not answer in time. */
    private void expire(long nowNanos) {
        Iterator<Map.Entry<Integer, Sent>> it = inFlight.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Sent> entry = it.next();
            Sent sent = entry.getValue();
            if (!overdue(sent.sentNanos, nowNanos)) continue;
            it.remove();
            late.put(entry.getKey(), sent);
            sent.region.inFlight -= sent.chunks.length;
            for (int i = 0; i < sent.chunks.length; i++) {
                retry(sent.region, sent.chunks[i], sent.hashes[i], sent.stamps[i], nowNanos);
            }
            if (sent.region.done()) completeRegion(sent.region);
        }
        if (headersId != -1 && overdue(headersSentNanos, nowNanos)) {
            if (++headerAttempts >= MAX_HEADER_ATTEMPTS) {
                fail(Failure.NO_ANSWER);
                return;
            }
            sendHeaders(headersRegions, nowNanos);
        }
    }

    /**
     * Whether a request sent at {@code sentNanos} has waited too long: the server has answered
     * nothing for {@link #ANSWER_TIMEOUT_NANOS} since it was sent, or it has waited {@link
     * #MAX_WAIT_NANOS} in all.
     */
    private boolean overdue(long sentNanos, long nowNanos) {
        long waited = nowNanos - sentNanos;
        long quiet = Math.min(waited, nowNanos - lastAnswerNanos);
        return quiet >= ANSWER_TIMEOUT_NANOS || waited >= MAX_WAIT_NANOS;
    }

    private void requestHeaders(long nowNanos) {
        if (headersId != -1 || nextRegion >= regions.length) return;
        if (waiting.size() + working.size() >= MAX_OPEN_REGIONS) return;
        if (queuedChunks() >= LOOKAHEAD_CHUNKS) return;
        int n = Math.min(MapPayloads.MAX_SYNC_HEADER_REGIONS, regions.length - nextRegion);
        long[] batch = new long[n];
        System.arraycopy(regions, nextRegion, batch, 0, n);
        nextRegion += n;
        headerAttempts = 0;
        sendHeaders(batch, nowNanos);
    }

    private void sendHeaders(long[] batch, long nowNanos) {
        headersRegions = batch;
        headersId = host.nextRequestId();
        headersSentNanos = nowNanos;
        host.send(new MapPayloads.SyncHeadersRequest(dimension, headersId, batch, host.fast()));
    }

    private int queuedChunks() {
        int queued = 0;
        for (Region region : working) queued += region.queued();
        return queued;
    }

    /** Compares each read region with the map once its tile has loaded (or has no file). */
    private void planWaiting(MapTileStore store) {
        Iterator<Region> it = waiting.iterator();
        while (it.hasNext()) {
            Region region = it.next();
            MapTile tile = store.getLoadedTile(key, region.x, region.z);
            if (tile == null && !store.isKnownMissing(key, 0, region.x, region.z)) {
                store.requestTileAsync(key, 0, region.x, region.z);
                continue;
            }
            it.remove();
            Plan plan =
                    plan(
                            region.x,
                            region.z,
                            region.stamps,
                            tile,
                            (cx, cz) -> host.loadedByClient(key, cx, cz));
            region.fill(plan);
            unchangedChunks += plan.upToDate;
            long sectors = regionSectors.get(ChunkPos.pack(region.x, region.z));
            unplannedSectors -= sectors;
            plannedSectors += sectors;
            plannedUnseen += plan.unseen.length;
            plannedChecks += plan.checks.length;
            if (region.done()) completeRegion(region);
            else working.add(region);
        }
    }

    /** Keeps the tiles being synced in memory, so stamps of unchanged chunks are recorded. */
    private void keepTilesLoaded(MapTileStore store) {
        for (Region region : working) {
            if (store.getLoadedTile(key, region.x, region.z) == null) {
                store.requestTileAsync(key, 0, region.x, region.z);
            }
        }
    }

    private void promoteRetries(long nowNanos) {
        for (Region region : working) {
            Iterator<Retry> it = region.retries.iterator();
            while (it.hasNext()) {
                Retry retry = it.next();
                if (nowNanos - retry.readyNanos < 0) continue;
                it.remove();
                region.queue(retry.chunk, retry.hash, retry.stamp);
            }
        }
    }

    private void sendBatches(long nowNanos) {
        boolean fast = host.fast();
        while (inFlight.size() < (fast ? FAST_IN_FLIGHT : MAX_IN_FLIGHT)) {
            Region region = null;
            for (Region candidate : working) {
                if (!candidate.unseen.isEmpty() || !candidate.checks.isEmpty()) {
                    region = candidate;
                    break;
                }
            }
            if (region == null) return;
            boolean unseen = !region.unseen.isEmpty();
            long[] chunks;
            long[] hashes;
            long[] stamps;
            if (unseen) {
                chunks = take(region.unseen, fast ? FAST_UNSEEN_BATCH : UNSEEN_BATCH);
                hashes = new long[chunks.length];
                stamps = new long[chunks.length];
            } else {
                int n = Math.min(CHECK_BATCH, region.checks.size());
                hashes = take(region.checkHashes, n);
                stamps = take(region.checkStamps, n);
                chunks = take(region.checks, n);
            }
            region.inFlight += chunks.length;
            int requestId = host.nextRequestId();
            inFlight.put(
                    requestId, new Sent(region, key, chunks, hashes, stamps, unseen, nowNanos));
            host.send(
                    new MapPayloads.SyncSurfaceRequest(
                            new MapPayloads.SurfaceRequest(
                                    dimension, requestId, chunks, hashes, stamps, underRoof),
                            fast));
        }
    }

    /** Removes and returns the first {@code n} values of {@code list}. */
    private static long[] take(LongArrayList list, int n) {
        n = Math.min(n, list.size());
        long[] out = new long[n];
        list.getElements(0, out, 0, n);
        list.removeElements(0, n);
        return out;
    }

    private void completeRegion(Region region) {
        working.remove(region);
        regionsDone++;
    }

    /**
     * What the header of region ({@code regionX}, {@code regionZ}) asks of the map, given the map's
     * {@code tile} of it ({@code null} when it has none): saved chunks the map lacks are unseen,
     * and those whose stamp differs (or whose save is still pending) are checked. Chunks {@code
     * skip} accepts are left out.
     */
    static Plan plan(
            int regionX,
            int regionZ,
            long[] serverStamps,
            @Nullable MapTile tile,
            ChunkFilter skip) {
        LongArrayList unseen = new LongArrayList();
        LongArrayList checks = new LongArrayList();
        LongArrayList hashes = new LongArrayList();
        LongArrayList stamps = new LongArrayList();
        int upToDate = 0;
        for (int i = 0; i < MapRegions.CHUNKS; i++) {
            long serverStamp = serverStamps[i];
            if (serverStamp == MapStorageAccess.STAMP_ABSENT) continue;
            int cx = (regionX << MapTile.TILE_SHIFT) + (i & MapTile.TILE_MASK);
            int cz = (regionZ << MapTile.TILE_SHIFT) + (i >> MapTile.TILE_SHIFT);
            if (skip.test(cx, cz)) continue;
            long packed = ChunkPos.pack(cx, cz);
            int local = MapTile.localIndex(cx, cz);
            if (tile == null || tile.status(local) != SurfaceData.STATUS_PRESENT) {
                unseen.add(packed);
                continue;
            }
            long stamp = tile.stamp(local);
            if (serverStamp != MapStorageAccess.STAMP_PENDING && stamp == serverStamp) {
                upToDate++;
                continue;
            }
            checks.add(packed);
            hashes.add(tile.hash(local));
            stamps.add(stamp);
        }
        return new Plan(
                unseen.toLongArray(),
                checks.toLongArray(),
                hashes.toLongArray(),
                stamps.toLongArray(),
                upToDate);
    }

    // ---------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------

    public Phase phase() {
        return phase;
    }

    public Failure failure() {
        return failure;
    }

    public boolean running() {
        return phase == Phase.LISTING || phase == Phase.SYNCING;
    }

    /** The map being synced (or last synced): a dimension, or its caverns. */
    public @Nullable String key() {
        return key;
    }

    /**
     * How far the sync is, from 0 to 1: the share of its work done, counted as the server charges
     * it. It never goes back, even when the work left is estimated higher than before.
     */
    public double progress() {
        if (phase == Phase.DONE) return 1.0;
        if (phase != Phase.SYNCING) return phase == Phase.LISTING ? 0.0 : shownProgress;
        double total = workDone + workLeft();
        double share = total <= 0 ? 0.0 : Math.min(1.0, workDone / total);
        shownProgress = Math.max(shownProgress, share);
        return shownProgress;
    }

    /**
     * An estimate of the seconds left, or -1 until there is enough to go on: the work left divided
     * by the pace of the last minute.
     */
    public long secondsLeft(long nowNanos) {
        if (phase != Phase.SYNCING || rateSamples.isEmpty()) return -1;
        RateSample first = rateSamples.peekFirst();
        long span = nowNanos - first.nanos;
        if (span < ETA_MIN_NANOS) return -1;
        double perSecond = (workDone - first.work) / (span / 1e9);
        if (perSecond <= 0) return -1;
        return Math.round(workLeft() / perSecond);
    }

    /**
     * The work left, in surface tokens: headers not read; regions not planned, by the size of their
     * files and the work the planned ones held per sector; and the chunks still to ask about,
     * waiting or awaited.
     */
    double workLeft() {
        double check = UNCHANGED_COST + (1 - UNCHANGED_COST) * changedShare();
        double left = (regions.length - headersAnswered) * HEADER_COST;
        double perSector =
                plannedSectors > 0
                        ? (plannedUnseen + plannedChecks * check) / plannedSectors
                        : PRIOR_WORK_PER_SECTOR;
        left += Math.max(0, unplannedSectors) * perSector;
        for (Region region : working) {
            left += region.unseen.size() + region.checks.size() * check;
            for (Retry retry : region.retries) left += retry.hash == 0L ? 1 : check;
        }
        for (Sent sent : inFlight.values()) left += sent.chunks.length * (sent.unseen ? 1 : check);
        return left;
    }

    /** The share of checked chunks the server found changed so far. */
    private double changedShare() {
        return checksAnswered == 0 ? PRIOR_CHANGED_SHARE : (double) checksChanged / checksAnswered;
    }

    private void sampleRate(long nowNanos) {
        RateSample last = rateSamples.peekLast();
        if (last != null && nowNanos - last.nanos < RATE_SAMPLE_NANOS) return;
        rateSamples.addLast(new RateSample(nowNanos, workDone));
        while (rateSamples.size() > 2
                && nowNanos - rateSamples.peekFirst().nanos > RATE_WINDOW_NANOS) {
            rateSamples.removeFirst();
        }
    }

    private record RateSample(long nanos, double work) {}

    public int regionsDone() {
        return regionsDone;
    }

    public int regionsTotal() {
        return regions.length;
    }

    /** Regions whose header the server could not read. */
    public int failedRegions() {
        return failedRegions;
    }

    /** Chunks the map did not have and now does. */
    public long newChunks() {
        return newChunks;
    }

    /** Chunks the map had and the server sent again, changed. */
    public long updatedChunks() {
        return updatedChunks;
    }

    /** Chunks already up to date, by stamp or by hash. */
    public long unchangedChunks() {
        return unchangedChunks;
    }

    /** Chunks the server could not read after several tries. */
    public long failedChunks() {
        return failedChunks;
    }

    int inFlightCount() {
        return inFlight.size();
    }

    // ---------------------------------------------------------------------------------------
    // Regions
    // ---------------------------------------------------------------------------------------

    private record Retry(long chunk, long hash, long stamp, long readyNanos) {}

    static final class Region {
        final int x;
        final int z;
        final long[] stamps;
        final LongArrayList unseen = new LongArrayList();
        final LongArrayList checks = new LongArrayList();
        final LongArrayList checkHashes = new LongArrayList();
        final LongArrayList checkStamps = new LongArrayList();
        final ArrayDeque<Retry> retries = new ArrayDeque<>();
        final Long2IntOpenHashMap attempts = new Long2IntOpenHashMap();
        boolean planned;
        int plannedChunks;
        int answered;
        int inFlight;

        Region(int x, int z, long[] stamps) {
            this.x = x;
            this.z = z;
            this.stamps = stamps;
        }

        void fill(Plan plan) {
            planned = true;
            unseen.addElements(0, plan.unseen);
            checks.addElements(0, plan.checks);
            checkHashes.addElements(0, plan.hashes);
            checkStamps.addElements(0, plan.stamps);
            plannedChunks = plan.unseen.length + plan.checks.length;
        }

        /** Queues a chunk again: unseen when the map had no hash for it. */
        void queue(long chunk, long hash, long stamp) {
            if (hash == 0L) {
                unseen.add(chunk);
            } else {
                checks.add(chunk);
                checkHashes.add(hash);
                checkStamps.add(stamp);
            }
        }

        int queued() {
            return unseen.size() + checks.size() + retries.size();
        }

        boolean done() {
            return planned && queued() == 0 && inFlight == 0;
        }
    }
}
