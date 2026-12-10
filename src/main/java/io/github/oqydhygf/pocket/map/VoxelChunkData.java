package io.github.oqydhygf.pocket.map;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.jspecify.annotations.Nullable;

/**
 * 3D voxel representation of one chunk: global block state IDs (0 is air) palette-compressed per
 * 16³ section, plus each section's 4×4×4 biome cells for tinting. All-air sections are omitted.
 *
 * <p>States are normalized for display: every kind of air becomes 0 and a moving piston becomes
 * air, so a running piston contraption does not count as a change. Fluids keep their level and
 * falling state, which the 3D view needs to shape flowing water and lava like the game does.
 *
 * <p>Kept strictly in memory (never written to disk). Typical deflated size is 2–8 KB per chunk.
 */
public final class VoxelChunkData {
    public static final int SECTION_BLOCKS = 4096;
    public static final int BIOME_CELLS = 64;
    private static final int MAX_PALETTE = SECTION_BLOCKS;

    /** Vanilla's tallest allowed dimension (4064 blocks) has 254 sections. */
    public static final int MAX_SECTIONS = 256;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final int[] states = new int[SECTION_BLOCKS];
        final Int2IntOpenHashMap toPalette = new Int2IntOpenHashMap();
        final int[] palette = new int[MAX_PALETTE];
    }

    /** One non-empty 16×16×16 voxel section, bit-packed against its local state palette. */
    public static final class Section {
        public final int sectionY;
        public final int[] palette;
        public final int bitsPerBlock;
        public final byte[] packed;

        /** Biome registry ID per 4×4×4 cell ({@code (y << 4) | (z << 2) | x}), or null. */
        public final short @Nullable [] biomes;

        public Section(
                int sectionY,
                int[] palette,
                int bitsPerBlock,
                byte[] packed,
                short @Nullable [] biomes) {
            this.sectionY = sectionY;
            this.palette = palette;
            this.bitsPerBlock = bitsPerBlock;
            this.packed = packed;
            this.biomes = biomes;
        }

        public int estimatedBytes() {
            return 64 + palette.length * 4 + packed.length + (biomes == null ? 0 : 128);
        }

        /** Global block state ID (0 = air) at local {@code (lx, ly, lz)}. */
        public int stateAt(int lx, int ly, int lz) {
            if (bitsPerBlock == 0) return palette[0];
            int idx = (ly << 8) | (lz << 4) | lx;
            int pIdx = readBits(packed, idx * bitsPerBlock, bitsPerBlock);
            return pIdx < palette.length ? palette[pIdx] : 0;
        }

        /** Biome registry ID at local {@code (lx, ly, lz)}, or -1 when unknown. */
        public int biomeAt(int lx, int ly, int lz) {
            return biomes == null ? -1 : biomes[((ly >> 2) << 4) | ((lz >> 2) << 2) | (lx >> 2)];
        }

        /**
         * Unpacks all 4096 states into {@code out4096} in {@code (y << 8) | (z << 4) | x} order.
         */
        public void unpackTo(int[] out4096) {
            if (bitsPerBlock == 0) {
                Arrays.fill(out4096, palette[0]);
                return;
            }
            int bits = bitsPerBlock;
            int bitPos = 0;
            for (int i = 0; i < SECTION_BLOCKS; i++) {
                int pIdx = readBits(packed, bitPos, bits);
                out4096[i] = pIdx < palette.length ? palette[pIdx] : 0;
                bitPos += bits;
            }
        }

        boolean sameContent(Section other) {
            return other != null
                    && sectionY == other.sectionY
                    && bitsPerBlock == other.bitsPerBlock
                    && Arrays.equals(palette, other.palette)
                    && Arrays.equals(packed, other.packed)
                    && Arrays.equals(biomes, other.biomes);
        }
    }

    /** Lightweight owner-thread snapshot of non-empty chunk sections for off-thread encoding. */
    public record LoadedSnapshot(
            int minSectionY,
            int sectionCount,
            int[] sectionYs,
            PalettedContainer<BlockState>[] containers,
            short[][] biomes) {}

    public final int minSectionY;
    public final int sectionCount;
    private final Section[] sections;
    private final int nonEmptyCount;
    private final int estimatedBytes;

    public VoxelChunkData(int minSectionY, int sectionCount, Section[] sections) {
        this.minSectionY = minSectionY;
        this.sectionCount = sectionCount;
        this.sections = sections;
        int nonEmpty = 0;
        int bytes = 64 + sections.length * 8;
        for (Section s : sections) {
            if (s != null) {
                nonEmpty++;
                bytes += s.estimatedBytes();
            }
        }
        this.nonEmptyCount = nonEmpty;
        this.estimatedBytes = bytes;
    }

    public int nonEmptySectionCount() {
        return nonEmptyCount;
    }

    public int estimatedBytes() {
        return estimatedBytes;
    }

    public Section sectionByIndex(int index) {
        return index >= 0 && index < sections.length ? sections[index] : null;
    }

    public Section sectionAtY(int sectionY) {
        return sectionByIndex(sectionY - minSectionY);
    }

    /** Global block state ID (0 = air) at chunk-local {@code (lx, lz)} and world {@code y}. */
    public int stateAt(int lx, int worldY, int lz) {
        Section s = sectionAtY(worldY >> 4);
        return s == null ? 0 : s.stateAt(lx, worldY & 15, lz);
    }

    /**
     * The highest block of column {@code (lx, lz)} still drawn when showing what lies under a roof
     * whose top is at {@code roofTop} (The Nether's caverns): the first floor below the first
     * opening under the roof, as the 2D map's cavern view picks it ({@link SurfaceData}). {@link
     * Integer#MAX_VALUE} for a column solid all the way down, where nothing is cut, and below the
     * chunk for one open all the way down.
     */
    public int caveTop(int lx, int lz, int roofTop) {
        int bottom = minSectionY << 4;
        boolean open = false;
        for (int y = roofTop; y >= bottom; y--) {
            Section section = sectionAtY(y >> 4);
            if (section == null) {
                // A missing section is all air: skip to the top of the one below.
                open = true;
                y &= ~15;
                continue;
            }
            boolean empty = colorless(section.stateAt(lx, y & 15, lz));
            if (!open) {
                open = empty;
            } else if (!empty) {
                return y;
            }
        }
        return open ? bottom - 1 : Integer.MAX_VALUE;
    }

    /**
     * A copy without the roof over the caverns: in each column, the blocks above {@link #caveTop}
     * become air.
     */
    public VoxelChunkData withoutRoof(int roofTop) {
        int[] tops = new int[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) tops[(z << 4) | x] = caveTop(x, z, roofTop);
        }
        Section[] out = new Section[sections.length];
        int[] states = new int[SECTION_BLOCKS];
        for (int i = 0; i < sections.length; i++) {
            Section section = sections[i];
            if (section == null) continue;
            int base = section.sectionY << 4;
            boolean cut = false;
            for (int top : tops) cut |= top < base + 15;
            if (!cut) {
                out[i] = section;
                continue;
            }
            section.unpackTo(states);
            boolean any = false;
            for (int y = 0; y < 16; y++) {
                for (int column = 0; column < 256; column++) {
                    int idx = (y << 8) | column;
                    if (base + y > tops[column]) states[idx] = 0;
                    any |= states[idx] != 0;
                }
            }
            out[i] = any ? packSection(section.sectionY, states, section.biomes) : null;
        }
        return new VoxelChunkData(minSectionY, sectionCount, out);
    }

    private static volatile boolean @Nullable [] colorless;

    /** Forgets {@link #colorless} by state number, after Fabric renumbered the block states. */
    static void blockStatesRenumbered() {
        colorless = null;
    }

    /** Whether a block state has no map color (air, glass...), as the 2D map treats it. */
    private static boolean colorless(int stateId) {
        if (stateId == 0) return true;
        boolean[] table = colorless;
        if (table == null) {
            table = new boolean[Block.BLOCK_STATE_REGISTRY.size()];
            for (int id = 0; id < table.length; id++) {
                BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
                table[id] =
                        state == null
                                || state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).id
                                        == 0;
            }
            colorless = table;
        }
        return stateId < table.length && table[stateId];
    }

    /** Whether both chunks hold exactly the same voxels and biomes. */
    public boolean sameContent(@Nullable VoxelChunkData other) {
        if (other == null
                || other.minSectionY != minSectionY
                || other.sectionCount != sectionCount
                || other.sections.length != sections.length) {
            return false;
        }
        for (int i = 0; i < sections.length; i++) {
            Section a = sections[i];
            Section b = other.sections[i];
            if (a == null ? b != null : !a.sameContent(b)) return false;
        }
        return true;
    }

    /**
     * Whether the outermost block columns on all four sides match, so neighboring chunks (whose
     * border faces depend on them) do not need to be rebuilt.
     */
    public boolean sameBorders(@Nullable VoxelChunkData other) {
        if (other == null || other.minSectionY != minSectionY) return false;
        int minY = minSectionY << 4;
        int maxY =
                Math.max(minSectionY + sectionCount, other.minSectionY + other.sectionCount) << 4;
        for (int y = minY; y < maxY; y++) {
            for (int i = 0; i < 16; i++) {
                if (stateAt(i, y, 0) != other.stateAt(i, y, 0)
                        || stateAt(i, y, 15) != other.stateAt(i, y, 15)
                        || stateAt(0, y, i) != other.stateAt(0, y, i)
                        || stateAt(15, y, i) != other.stateAt(15, y, i)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Display ID of a block state: 0 for every kind of air and for moving pistons, otherwise the
     * global block state ID (fluids keep their level).
     */
    public static int displayId(@Nullable Object entry) {
        if (!(entry instanceof BlockState state) || state.isAir()) return 0;
        if (state.getBlock() == Blocks.MOVING_PISTON) return 0;
        return Math.max(0, Block.getId(state));
    }

    /** Captures a lightweight copy of non-empty section containers on the owning thread. */
    @SuppressWarnings("unchecked")
    public static LoadedSnapshot captureLoadedChunk(LevelChunk chunk) {
        Registry<Biome> biomeRegistry = null;
        try {
            biomeRegistry = chunk.getLevel().registryAccess().lookupOrThrow(Registries.BIOME);
        } catch (RuntimeException ignored) {
        }
        LevelChunkSection[] chunkSections = chunk.getSections();
        int minSy = chunk.getMinSectionY();
        int nonEmpty = 0;
        for (LevelChunkSection sec : chunkSections) {
            if (sec != null && !sec.hasOnlyAir()) nonEmpty++;
        }
        int[] ys = new int[nonEmpty];
        PalettedContainer<BlockState>[] copied = new PalettedContainer[nonEmpty];
        short[][] biomes = new short[nonEmpty][];
        int p = 0;
        for (int i = 0; i < chunkSections.length; i++) {
            LevelChunkSection sec = chunkSections[i];
            if (sec != null && !sec.hasOnlyAir()) {
                ys[p] = minSy + i;
                copied[p] = sec.getStates().copy();
                biomes[p] = biomeCells(sec.getBiomes(), biomeRegistry);
                p++;
            }
        }
        return new LoadedSnapshot(minSy, chunkSections.length, ys, copied, biomes);
    }

    private static short @Nullable [] biomeCells(
            PalettedContainerRO<Holder<Biome>> container, @Nullable Registry<Biome> registry) {
        if (registry == null) return null;
        short[] out = new short[BIOME_CELLS];
        for (int y = 0; y < 4; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++) {
                    out[(y << 4) | (z << 2) | x] =
                            (short) SurfaceData.biomeId(registry, container.get(x, y, z));
                }
            }
        }
        return out;
    }

    /** Encodes a captured {@link LoadedSnapshot} off the owning thread. */
    public static VoxelChunkData fromLoadedSnapshot(LoadedSnapshot snap) {
        Section[] out = new Section[snap.sectionCount];
        int[] states = SCRATCH.get().states;
        for (int i = 0; i < snap.sectionYs.length; i++) {
            int sy = snap.sectionYs[i];
            int idx = sy - snap.minSectionY;
            if (idx < 0 || idx >= out.length) continue;
            PalettedContainer<BlockState> container = snap.containers[i];
            boolean any =
                    ((PalettedContainerMapAccess) (Object) container)
                            .pocket$extractBlockStateIds(states, VoxelChunkData::displayId);
            if (any) out[idx] = packSection(sy, states, snap.biomes[i]);
        }
        return new VoxelChunkData(snap.minSectionY, snap.sectionCount, out);
    }

    /**
     * Extracts palette-compressed voxel sections from unloaded chunk NBT off the server thread.
     * {@code biomeIds} maps biome names to registry IDs (-1 unknown), or is null to skip biomes.
     */
    public static VoxelChunkData fromNbtSections(
            ListTag sectionsList,
            int minY,
            int levelHeight,
            @Nullable ToIntFunction<String> biomeIds) {
        int minSy = minY >> 4;
        int count = (levelHeight + 15) >> 4;
        Section[] out = new Section[count];
        int[] states = SCRATCH.get().states;
        for (int i = 0; i < sectionsList.size(); i++) {
            CompoundTag sec = sectionsList.getCompound(i).orElse(null);
            if (sec == null) continue;
            int sy = sec.getByteOr("Y", (byte) 0);
            int idx = sy - minSy;
            if (idx < 0 || idx >= count) continue;
            CompoundTag bs = sec.getCompound("block_states").orElse(null);
            if (bs == null) continue;
            ListTag paletteList = bs.getListOrEmpty("palette");
            int palSize = paletteList.size();
            if (palSize == 0) continue;
            int[] blockPal = new int[palSize];
            boolean anyNonZero = false;
            for (int j = 0; j < palSize; j++) {
                CompoundTag entry = paletteList.getCompound(j).orElse(null);
                if (entry == null) continue;
                blockPal[j] = displayId(NbtUtils.readBlockState(BuiltInRegistries.BLOCK, entry));
                if (blockPal[j] != 0) anyNonZero = true;
            }
            if (!anyNonZero) continue;
            short[] biomes =
                    biomeIds == null
                            ? null
                            : nbtBiomes(sec.getCompound("biomes").orElse(null), biomeIds);
            if (palSize == 1) {
                out[idx] = new Section(sy, new int[] {blockPal[0]}, 0, new byte[0], biomes);
                continue;
            }
            long[] data = bs.getLongArray("data").orElse(null);
            if (data == null) continue;
            int bits = Math.max(4, Mth.ceillog2(palSize));
            SimpleBitStorage storage;
            try {
                storage = new SimpleBitStorage(bits, SECTION_BLOCKS, data);
            } catch (SimpleBitStorage.InitializationException ignored) {
                continue;
            }
            boolean any = false;
            for (int b = 0; b < SECTION_BLOCKS; b++) {
                int pIdx = storage.get(b);
                int id = pIdx < palSize ? blockPal[pIdx] : 0;
                states[b] = id;
                if (id != 0) any = true;
            }
            if (any) out[idx] = packSection(sy, states, biomes);
        }
        return new VoxelChunkData(minSy, count, out);
    }

    static short @Nullable [] nbtBiomes(
            @Nullable CompoundTag biomesTag, ToIntFunction<String> biomeIds) {
        if (biomesTag == null) return null;
        ListTag palette = biomesTag.getListOrEmpty("palette");
        int size = palette.size();
        if (size == 0) return null;
        short[] ids = new short[size];
        for (int i = 0; i < size; i++) {
            Tag entry = palette.get(i);
            String name = entry.asString().orElse("");
            ids[i] = (short) biomeIds.applyAsInt(name);
        }
        short[] out = new short[BIOME_CELLS];
        if (size == 1) {
            Arrays.fill(out, ids[0]);
            return out;
        }
        long[] data = biomesTag.getLongArray("data").orElse(null);
        if (data == null) return null;
        SimpleBitStorage storage;
        try {
            storage = new SimpleBitStorage(Mth.ceillog2(size), BIOME_CELLS, data);
        } catch (SimpleBitStorage.InitializationException ignored) {
            return null;
        }
        for (int i = 0; i < BIOME_CELLS; i++) {
            int p = storage.get(i);
            out[i] = p < size ? ids[p] : -1;
        }
        return out;
    }

    /** Packs 4096 block state IDs into a compact palette-compressed {@link Section}. */
    public static Section packSection(int sectionY, int[] states4096, short @Nullable [] biomes) {
        Scratch s = SCRATCH.get();
        s.toPalette.clear();
        s.toPalette.defaultReturnValue(-1);
        int palCount = 0;
        for (int i = 0; i < SECTION_BLOCKS; i++) {
            int id = states4096[i];
            if (s.toPalette.get(id) < 0) {
                s.toPalette.put(id, palCount);
                s.palette[palCount++] = id;
            }
        }
        int[] palette = Arrays.copyOf(s.palette, palCount);
        short[] biomeCopy = biomes == null ? null : biomes.clone();
        if (palCount == 1) {
            return new Section(sectionY, palette, 0, new byte[0], biomeCopy);
        }
        int bits = Mth.ceillog2(palCount); // 1..12
        byte[] packed = new byte[(SECTION_BLOCKS * bits + 7) >>> 3];
        long bitPos = 0;
        for (int i = 0; i < SECTION_BLOCKS; i++) {
            writeBits(packed, bitPos, bits, s.toPalette.get(states4096[i]));
            bitPos += bits;
        }
        return new Section(sectionY, palette, bits, packed, biomeCopy);
    }

    private static void writeBits(byte[] dst, long bitPos, int bits, int value) {
        int byteIdx = (int) (bitPos >>> 3);
        int shift = (int) (bitPos & 7);
        int remaining = bits;
        int v = value;
        while (remaining > 0) {
            int room = 8 - shift;
            dst[byteIdx] |= (byte) ((v & ((1 << Math.min(room, remaining)) - 1)) << shift);
            int written = Math.min(room, remaining);
            v >>>= written;
            remaining -= written;
            byteIdx++;
            shift = 0;
        }
    }

    private static int readBits(byte[] src, int bitPos, int bits) {
        int byteIdx = bitPos >>> 3;
        int shift = bitPos & 7;
        int raw = (src[byteIdx] & 0xFF) >>> shift;
        int have = 8 - shift;
        int next = byteIdx + 1;
        while (have < bits) {
            raw |= (src[next++] & 0xFF) << have;
            have += 8;
        }
        return raw & ((1 << bits) - 1);
    }

    /** Encodes this chunk's non-empty sections into Deflate-compressed binary bytes. */
    public byte[] encodeDeflated() {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(Math.max(128, nonEmptyCount * 768));
        try (DataOutputStream out = new DataOutputStream(raw)) {
            out.writeShort(minSectionY);
            out.writeShort(sectionCount);
            out.writeShort(nonEmptyCount);
            for (Section s : sections) {
                if (s == null) continue;
                out.writeShort(s.sectionY);
                SurfaceData.writeVarInt(out, s.palette.length);
                for (int id : s.palette) SurfaceData.writeVarInt(out, id);
                if (s.palette.length > 1) {
                    out.writeByte(s.bitsPerBlock);
                    out.write(s.packed);
                }
                if (s.biomes == null) {
                    out.writeByte(0);
                } else {
                    out.writeByte(1);
                    for (short b : s.biomes) out.writeShort(b);
                }
            }
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return SurfaceData.deflate(raw.toByteArray(), raw.size());
    }

    /** Decodes a Deflate-compressed {@link VoxelChunkData} payload. */
    public static VoxelChunkData decodeDeflated(byte[] compressed) throws IOException {
        byte[] raw = SurfaceData.inflate(compressed, 4 * 1024 * 1024);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            int minSy = in.readShort();
            int secCount = in.readUnsignedShort();
            int nonEmpty = in.readUnsignedShort();
            if (secCount == 0 || secCount > MAX_SECTIONS || nonEmpty > secCount) {
                throw new IOException("Invalid voxel chunk section counts");
            }
            Section[] sections = new Section[secCount];
            for (int i = 0; i < nonEmpty; i++) {
                int sy = in.readShort();
                int palLen = SurfaceData.readVarInt(in);
                if (palLen < 1 || palLen > MAX_PALETTE) {
                    throw new IOException("Invalid voxel palette size: " + palLen);
                }
                int[] pal = new int[palLen];
                for (int p = 0; p < palLen; p++) {
                    pal[p] = SurfaceData.readVarInt(in);
                    if (pal[p] < 0) throw new IOException("Invalid voxel state ID");
                }
                int bits = 0;
                byte[] packed;
                if (palLen > 1) {
                    bits = in.readUnsignedByte();
                    if (bits < 1 || bits > 12 || (1 << bits) < palLen) {
                        throw new IOException("Invalid voxel bits: " + bits);
                    }
                    packed = new byte[(SECTION_BLOCKS * bits + 7) >>> 3];
                    in.readFully(packed);
                } else {
                    packed = new byte[0];
                }
                short[] biomes = null;
                if (in.readUnsignedByte() != 0) {
                    biomes = new short[BIOME_CELLS];
                    for (int b = 0; b < BIOME_CELLS; b++) biomes[b] = in.readShort();
                }
                int idx = sy - minSy;
                if (idx >= 0 && idx < secCount) {
                    sections[idx] = new Section(sy, pal, bits, packed, biomes);
                }
            }
            return new VoxelChunkData(minSy, secCount, sections);
        }
    }
}
