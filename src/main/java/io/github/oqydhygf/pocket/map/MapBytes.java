package io.github.oqydhygf.pocket.map;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/**
 * A map file decompressed whole into memory and read through a cursor, bounds-checked as a stream
 * would be: reading past its end fails with an {@link EOFException}, never anything else.
 *
 * <p>Reading a tile byte by byte through a stack of buffered, decompressing and data streams cost
 * several times as long as decompressing it; each thread instead inflates every file into one
 * buffer it keeps, so a cursor only steps through an array.
 */
final class MapBytes {
    // Far more than any tile or LOD image takes: only a corrupt or hostile file is larger.
    static final int MAX_FILE_BYTES = 128 << 20;
    private static final int INITIAL_BUFFER = 1 << 20;
    // Buffers grown past this (for anomalous or corrupt files) are not kept permanently per thread.
    static final int MAX_RETAINED_BUFFER = 4 << 20;

    // Kept per thread (the map's readers and its writer), grown to the largest file read so far.
    private static final ThreadLocal<byte[][]> BUFFER =
            ThreadLocal.withInitial(() -> new byte[][] {new byte[INITIAL_BUFFER]});

    private final byte[] buf;
    private int pos;
    private final int end;

    MapBytes(byte[] buf, int pos, int end) {
        this.buf = buf;
        this.pos = pos;
        this.end = end;
    }

    /**
     * Decompresses a GZIP file, read whole into {@code file}, into this thread's buffer, checking
     * every member's checksum. The cursor is valid until the thread decompresses another file.
     */
    static MapBytes gunzip(byte[] file) throws IOException {
        byte[][] holder = BUFFER.get();
        byte[] buf = holder[0];
        int len = 0;
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(file), 1 << 16)) {
            while (true) {
                if (len == buf.length) {
                    if (buf.length >= MAX_FILE_BYTES) {
                        throw new IOException(
                                "Map file inflates past " + MAX_FILE_BYTES + " bytes");
                    }
                    buf = Arrays.copyOf(buf, Math.min(MAX_FILE_BYTES, buf.length * 2));
                    if (buf.length <= MAX_RETAINED_BUFFER) holder[0] = buf;
                }
                int n = in.read(buf, len, buf.length - len);
                if (n < 0) break;
                len += n;
            }
        }
        return new MapBytes(buf, 0, len);
    }

    /** A signed number as an unsigned one, small when it is near zero either way. */
    static int zigzag(int v) {
        return (v << 1) ^ (v >> 31);
    }

    static int unzigzag(int v) {
        return (v >>> 1) ^ -(v & 1);
    }

    static long zigzag(long v) {
        return (v << 1) ^ (v >> 63);
    }

    static long unzigzag(long v) {
        return (v >>> 1) ^ -(v & 1);
    }

    /** The array this cursor reads, for decoders that step through it at {@link #position}. */
    byte[] array() {
        return buf;
    }

    int position() {
        return pos;
    }

    int remaining() {
        return end - pos;
    }

    /** A cursor over the next {@code length} bytes, which this one then skips. */
    MapBytes slice(int length) throws EOFException {
        need(length);
        MapBytes slice = new MapBytes(buf, pos, pos + length);
        pos += length;
        return slice;
    }

    /** Fails unless every byte was read: trailing data means a damaged or foreign file. */
    void requireEnd() throws IOException {
        if (pos != end) throw new IOException("Unexpected trailing map data");
    }

    private void need(int n) throws EOFException {
        if (n < 0 || end - pos < n) throw new EOFException("Truncated map data");
    }

    int readUnsignedByte() throws EOFException {
        if (pos >= end) throw new EOFException("Truncated map data");
        return buf[pos++] & 0xFF;
    }

    byte readByte() throws EOFException {
        if (pos >= end) throw new EOFException("Truncated map data");
        return buf[pos++];
    }

    short readShort() throws EOFException {
        need(2);
        short v = (short) ((buf[pos] & 0xFF) << 8 | (buf[pos + 1] & 0xFF));
        pos += 2;
        return v;
    }

    int readUnsignedShort() throws EOFException {
        return readShort() & 0xFFFF;
    }

    int readInt() throws EOFException {
        need(4);
        int v =
                (buf[pos] & 0xFF) << 24
                        | (buf[pos + 1] & 0xFF) << 16
                        | (buf[pos + 2] & 0xFF) << 8
                        | (buf[pos + 3] & 0xFF);
        pos += 4;
        return v;
    }

    long readLong() throws EOFException {
        return (long) readInt() << 32 | (readInt() & 0xFFFFFFFFL);
    }

    void readFully(byte[] dst, int off, int len) throws EOFException {
        need(len);
        System.arraycopy(buf, pos, dst, off, len);
        pos += len;
    }

    /** A LEB128 varint of up to 32 bits, as {@link SurfaceData#writeVarInt} writes them. */
    int readVarInt() throws IOException {
        if (pos >= end) throw new EOFException("Truncated map data");
        int b = buf[pos++];
        return b >= 0 ? b : readVarIntAfter(b & 0xFF);
    }

    /** A 64-bit LEB128 varint, as {@link Sink#writeVarLong} writes them. */
    long readVarLong() throws IOException {
        long result = 0;
        for (int shift = 0; ; shift += 7) {
            if (pos >= end) throw new EOFException("Truncated map data");
            int b = buf[pos++];
            // The tenth byte only has room for the top bit of 64.
            if (shift == 63 && (b & 0xFE) != 0) throw new IOException("VarLong overflow");
            result |= (long) (b & 0x7F) << shift;
            if (b >= 0) return result;
        }
    }

    /** The rest of a varint whose first byte, {@code first}, was read already. */
    int readVarIntAfter(int first) throws IOException {
        if ((first & 0x80) == 0) return first;
        int result = first & 0x7F;
        for (int shift = 7; ; shift += 7) {
            if (pos >= end) throw new EOFException("Truncated map data");
            int b = buf[pos++];
            // The fifth byte only has room for the top 4 of 32 bits.
            if (shift == 28 && (b & 0xF0) != 0) throw new IOException("VarInt overflow");
            result |= (b & 0x7F) << shift;
            if (b >= 0) return result;
        }
    }

    /** A string as {@link java.io.DataOutputStream#writeUTF} writes it. */
    String readUTF() throws IOException {
        int len = readUnsignedShort();
        need(len);
        int start = pos;
        pos += len;
        boolean ascii = true;
        for (int i = start; i < start + len && ascii; i++) ascii = buf[i] > 0;
        // Block and biome names are plain ASCII; anything else takes the general decoder.
        if (ascii) return new String(buf, start, len, StandardCharsets.ISO_8859_1);
        return new java.io.DataInputStream(
                        new java.io.ByteArrayInputStream(buf, start - 2, len + 2))
                .readUTF();
    }

    /** A growable byte array written to the way {@link MapBytes} reads it back. */
    static final class Sink {
        private byte[] buf;
        private int len;

        Sink(int capacity) {
            buf = new byte[Math.max(16, capacity)];
        }

        int size() {
            return len;
        }

        byte[] array() {
            return buf;
        }

        private void ensure(int more) {
            if (buf.length - len < more) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + more));
            }
        }

        void writeByte(int b) {
            ensure(1);
            buf[len++] = (byte) b;
        }

        void writeInt(int v) {
            ensure(4);
            buf[len++] = (byte) (v >>> 24);
            buf[len++] = (byte) (v >>> 16);
            buf[len++] = (byte) (v >>> 8);
            buf[len++] = (byte) v;
        }

        void writeBytes(byte[] src, int off, int n) {
            ensure(n);
            System.arraycopy(src, off, buf, len, n);
            len += n;
        }

        /** A LEB128 varint, as {@link MapBytes#readVarInt} reads it. */
        void writeVarInt(int v) {
            ensure(5);
            while ((v & ~0x7F) != 0) {
                buf[len++] = (byte) ((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            buf[len++] = (byte) v;
        }

        /** A 64-bit LEB128 varint, as {@link MapBytes#readVarLong} reads it. */
        void writeVarLong(long v) {
            ensure(10);
            while ((v & ~0x7FL) != 0) {
                buf[len++] = (byte) ((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            buf[len++] = (byte) v;
        }
    }
}
