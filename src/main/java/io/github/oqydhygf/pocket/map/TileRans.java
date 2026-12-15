package io.github.oqydhygf.pocket.map;

import java.io.EOFException;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Fast 4-way interleaved 16-bit rANS entropy coder with automatic zero-run coding, used by {@link
 * TileFormat} (layout 9) to compress each column stream on its own.
 *
 * <p>Probabilities are quantized to 11 bits ({@value #PROB_SCALE} entries = 8 KiB decode table,
 * resident in L1 cache) with lower state bound {@code 1 << 15}: every state stays strictly inside
 * non-negative signed 32-bit {@code int}, so renormalization is a single check per lane with zero
 * loops or overflow. Streams with more than 80% zeros automatically apply bijective base-2 zero-run
 * coding before rANS, constant streams store a single byte, and tiny or incompressible streams fall
 * back to raw bytes.
 */
final class TileRans {
    private static final int PROB_BITS = 11;
    private static final int PROB_SCALE = 1 << PROB_BITS;
    private static final int PROB_MASK = PROB_SCALE - 1;
    private static final int RANS_L = 1 << 15;
    private static final int MAX_RETAINED = 1 << 20;
    private static final int MIN_SCRATCH = 1 << 16;
    // Shorter streams are stored raw: a frequency table would take more than it saves.
    private static final int MIN_CODED = 32;

    private static final int MODE_CONST = 0;
    private static final int MODE_RANS = 1;
    private static final int MODE_RAW = 2;
    private static final int MODE_RLE0 = 3;

    private static final VarHandle SHORT_LE =
            MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT_LE =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    private static final class Scratch {
        final int[] counts = new int[256];
        final int[] freq = new int[256];
        final int[] start = new int[256];
        final long[] rcp = new long[256];
        final int[] shift = new int[256];
        final int[] decTable = new int[PROB_SCALE];
        // Made on first use: only writing needs the first, and few streams the second.
        byte[] rev = new byte[0];
        byte[] rleTmp = new byte[0];
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private TileRans() {}

    /** Encodes {@code src[0..len)} into {@code out} with its uncompressed length prefix. */
    static void encode(byte[] src, int len, MapBytes.Sink out) {
        out.writeVarInt(len);
        if (len == 0) return;
        Scratch sc = SCRATCH.get();
        int[] counts = sc.counts;
        count(src, len, counts);
        // Bijective base-2 zero-run transform when zeros exceed 80% and byte 255 is unused
        // (constant and tiny streams are stored as they are).
        if (len >= MIN_CODED
                && counts[0] != len
                && (long) counts[0] * 5 > (long) len * 4
                && counts[255] == 0) {
            byte[] rle = sc.rleTmp;
            if (rle.length < len) {
                rle = new byte[Math.max(Math.max(rle.length * 2, len), MIN_SCRATCH)];
                if (rle.length <= MAX_RETAINED) sc.rleTmp = rle;
            }
            int rLen = 0;
            int zeros = 0;
            for (int i = 0; i < len; i++) {
                int b = src[i] & 0xFF;
                if (b == 0) {
                    zeros++;
                } else {
                    while (zeros > 0) {
                        int m = zeros - 1;
                        rle[rLen++] = (byte) (m & 1);
                        zeros = m >>> 1;
                    }
                    rle[rLen++] = (byte) (b + 1);
                }
            }
            while (zeros > 0) {
                int m = zeros - 1;
                rle[rLen++] = (byte) (m & 1);
                zeros = m >>> 1;
            }
            if ((long) rLen * 4 < (long) len * 3) {
                out.writeByte(MODE_RLE0);
                count(rle, rLen, counts);
                encodeCore(rle, rLen, out, sc, true);
                return;
            }
        }
        encodeCore(src, len, out, sc, false);
    }

    private static void count(byte[] src, int len, int[] counts) {
        Arrays.fill(counts, 0);
        for (int i = 0; i < len; i++) counts[src[i] & 0xFF]++;
    }

    /**
     * Encodes a stream whose byte counts are in {@code sc.counts}: as a constant, raw or rANS, with
     * its length when {@code nested} inside a zero-run stream (the caller wrote it otherwise).
     */
    private static void encodeCore(
            byte[] src, int len, MapBytes.Sink out, Scratch sc, boolean nested) {
        int[] counts = sc.counts;
        int nonZero = 0;
        int singleSym = 0;
        int maxSym = 0;
        for (int s = 0; s < 256; s++) {
            int c = counts[s];
            if (c > 0) {
                nonZero++;
                singleSym = s;
                if (c > counts[maxSym]) maxSym = s;
            }
        }
        if (nonZero == 1) {
            out.writeByte(MODE_CONST);
            if (nested) out.writeVarInt(len);
            out.writeByte(singleSym);
            return;
        }
        if (len < MIN_CODED) {
            out.writeByte(MODE_RAW);
            if (nested) out.writeVarInt(len);
            out.writeBytes(src, 0, len);
            return;
        }
        int[] freq = sc.freq;
        int[] start = sc.start;
        int[] shift = sc.shift;
        long[] rcp = sc.rcp;
        int sum = 0;
        for (int s = 0; s < 256; s++) {
            int c = counts[s];
            if (c == 0) {
                freq[s] = 0;
                continue;
            }
            int f = (int) (((long) c * PROB_SCALE) / len);
            if (f == 0) f = 1;
            freq[s] = f;
            sum += f;
        }
        while (sum > PROB_SCALE) {
            int best = -1;
            for (int s = 0; s < 256; s++) {
                if (freq[s] > 1 && (best < 0 || freq[s] > freq[best])) best = s;
            }
            int diff = Math.min(sum - PROB_SCALE, freq[best] - 1);
            freq[best] -= diff;
            sum -= diff;
        }
        if (sum < PROB_SCALE) freq[maxSym] += PROB_SCALE - sum;
        int cum = 0;
        for (int s = 0; s < 256; s++) {
            int f = freq[s];
            start[s] = cum;
            cum += f;
            if (f == 0) continue;
            if (f == 1) {
                rcp[s] = 1L << 32;
                shift[s] = 32;
            } else {
                int sh = 31 - Integer.numberOfLeadingZeros(f - 1);
                shift[s] = sh + 32;
                rcp[s] = ((1L << (sh + 32)) + f - 1) / f;
            }
        }
        byte[] rev = sc.rev;
        int need = len * 2 + 32;
        if (rev.length < need) {
            rev = new byte[Math.max(Math.max(rev.length * 2, need), MIN_SCRATCH)];
            if (rev.length <= MAX_RETAINED) sc.rev = rev;
        }
        int pos = rev.length;
        // Four independent states, each coding every fourth byte, from the last byte backwards.
        int[] lanes = {RANS_L, RANS_L, RANS_L, RANS_L};
        for (int i = len - 1; i >= 0; i--) {
            int sym = src[i] & 0xFF;
            int f = freq[sym];
            int st = lanes[i & 3];
            if (st >= (f << 20)) {
                pos -= 2;
                SHORT_LE.set(rev, pos, (short) st);
                st >>>= 16;
            }
            int q = (int) ((st * rcp[sym]) >>> shift[sym]);
            lanes[i & 3] = (q << PROB_BITS) + st - q * f + start[sym];
        }
        int dataLen = rev.length - pos;
        if (dataLen + nonZero * 2 + 18 >= len) {
            out.writeByte(MODE_RAW);
            if (nested) out.writeVarInt(len);
            out.writeBytes(src, 0, len);
            return;
        }
        out.writeByte(MODE_RANS);
        if (nested) out.writeVarInt(len);
        out.writeByte(nonZero - 1);
        for (int s = 0; s < 256; s++) {
            if (freq[s] > 0) {
                out.writeByte(s);
                out.writeVarInt(freq[s] - 1);
            }
        }
        out.writeVarInt(dataLen);
        for (int lane = 0; lane < 4; lane++) out.writeInt(lanes[lane]);
        out.writeBytes(rev, pos, dataLen);
    }

    /**
     * Decodes one stream encoded by {@link #encode} into {@code dstHolder[0]} (growing it when
     * needed), checking that its uncompressed length does not exceed {@code maxLen}.
     *
     * @return the decoded byte length
     */
    static int decode(MapBytes in, byte[][] dstHolder, int maxLen) throws IOException {
        int outLen = in.readVarInt();
        if (outLen < 0 || outLen > maxLen) {
            throw new IOException("Invalid stream length: " + outLen);
        }
        if (outLen == 0) return 0;
        byte[] out = dstHolder[0];
        if (out.length < outLen) {
            out = new byte[Math.max(out.length * 2, outLen)];
            dstHolder[0] = out;
        }
        int mode = in.readUnsignedByte();
        if (mode == MODE_CONST) {
            Arrays.fill(out, 0, outLen, in.readByte());
            return outLen;
        }
        if (mode == MODE_RAW) {
            in.readFully(out, 0, outLen);
            return outLen;
        }
        Scratch sc = SCRATCH.get();
        if (mode == MODE_RLE0) {
            byte[][] tmpHolder = new byte[][] {sc.rleTmp};
            int rLen = decodeCore(in, tmpHolder, outLen, sc);
            byte[] rle = tmpHolder[0];
            if (rle.length <= MAX_RETAINED) sc.rleTmp = rle;
            int oPos = 0;
            int rPos = 0;
            while (rPos < rLen) {
                int b = rle[rPos++] & 0xFF;
                if (b <= 1) {
                    int run = b + 1;
                    int bit = 2;
                    while (rPos < rLen) {
                        int nb = rle[rPos] & 0xFF;
                        if (nb > 1) break;
                        rPos++;
                        if (bit > outLen - oPos) throw new IOException("RLE0 run overflow");
                        run += (nb + 1) * bit;
                        if (run > outLen - oPos) throw new IOException("RLE0 run overflow");
                        bit <<= 1;
                    }
                    if (run > outLen - oPos) throw new IOException("RLE0 run overflow");
                    if (run <= 4) {
                        out[oPos] = 0;
                        if (run > 1) out[oPos + 1] = 0;
                        if (run > 2) out[oPos + 2] = 0;
                        if (run > 3) out[oPos + 3] = 0;
                    } else {
                        Arrays.fill(out, oPos, oPos + run, (byte) 0);
                    }
                    oPos += run;
                } else {
                    if (oPos >= outLen) throw new IOException("RLE0 output overflow");
                    out[oPos++] = (byte) (b - 1);
                }
            }
            if (oPos != outLen) throw new IOException("RLE0 length mismatch");
            return outLen;
        }
        if (mode == MODE_RANS) {
            decodeRansBody(in, out, outLen, sc.decTable);
            return outLen;
        }
        throw new IOException("Invalid stream mode: " + mode);
    }

    private static int decodeCore(MapBytes in, byte[][] dstHolder, int maxLen, Scratch sc)
            throws IOException {
        int mode = in.readUnsignedByte();
        int len = in.readVarInt();
        if (len < 0 || len > maxLen) throw new IOException("Invalid nested stream length: " + len);
        byte[] out = dstHolder[0];
        if (out.length < len) {
            out = new byte[Math.max(Math.max(out.length * 2, len), MIN_SCRATCH)];
            dstHolder[0] = out;
        }
        if (mode == MODE_CONST) {
            Arrays.fill(out, 0, len, in.readByte());
            return len;
        }
        if (mode == MODE_RAW) {
            in.readFully(out, 0, len);
            return len;
        }
        if (mode != MODE_RANS) throw new IOException("Invalid nested stream mode: " + mode);
        decodeRansBody(in, out, len, sc.decTable);
        return len;
    }

    private static void decodeRansBody(MapBytes in, byte[] out, int outLen, int[] table)
            throws IOException {
        int nonZero = in.readUnsignedByte() + 1;
        int cum = 0;
        int prevSym = -1;
        for (int k = 0; k < nonZero; k++) {
            int sym = in.readUnsignedByte();
            if (sym <= prevSym) throw new IOException("Unsorted rANS symbols");
            prevSym = sym;
            int f = in.readVarInt() + 1;
            // A lone symbol at full scale would spill its frequency into the offset bits below;
            // the encoder stores such a stream as a constant instead.
            if (f <= 0 || f >= PROB_SCALE || f > PROB_SCALE - cum) {
                throw new IOException("Invalid rANS frequency");
            }
            int base = sym | (f << 8);
            for (int j = 0; j < f; j++) table[cum + j] = base | (j << 19);
            cum += f;
        }
        if (cum != PROB_SCALE) throw new IOException("rANS frequency sum mismatch");
        int dataLen = in.readVarInt();
        if (dataLen < 0 || (dataLen & 1) != 0) throw new IOException("Invalid rANS payload length");
        int s0 = in.readInt();
        int s1 = in.readInt();
        int s2 = in.readInt();
        int s3 = in.readInt();
        if (s0 < RANS_L || s1 < RANS_L || s2 < RANS_L || s3 < RANS_L) {
            throw new IOException("Invalid rANS initial state");
        }
        byte[] payload = in.array();
        int pos = in.position();
        in.slice(dataLen);
        int end = pos + dataLen;
        // Four bytes at a time, one per lane, while the payload has the eight bytes left that
        // the four lanes can take at most: reading a tile spends about a quarter of its time here.
        int safeEnd = end - 8;
        int i = 0;
        int limit = outLen & ~3;
        while (i < limit && pos <= safeEnd) {
            int t0 = table[s0 & PROB_MASK];
            int t1 = table[s1 & PROB_MASK];
            int t2 = table[s2 & PROB_MASK];
            int t3 = table[s3 & PROB_MASK];
            INT_LE.set(
                    out,
                    i,
                    (t0 & 0xFF) | ((t1 & 0xFF) << 8) | ((t2 & 0xFF) << 16) | ((t3 & 0xFF) << 24));
            s0 = ((t0 >>> 8) & 0x7FF) * (s0 >>> PROB_BITS) + (t0 >>> 19);
            s1 = ((t1 >>> 8) & 0x7FF) * (s1 >>> PROB_BITS) + (t1 >>> 19);
            s2 = ((t2 >>> 8) & 0x7FF) * (s2 >>> PROB_BITS) + (t2 >>> 19);
            s3 = ((t3 >>> 8) & 0x7FF) * (s3 >>> PROB_BITS) + (t3 >>> 19);
            if (s0 < RANS_L) {
                s0 = (s0 << 16) | ((short) SHORT_LE.get(payload, pos) & 0xFFFF);
                pos += 2;
            }
            if (s1 < RANS_L) {
                s1 = (s1 << 16) | ((short) SHORT_LE.get(payload, pos) & 0xFFFF);
                pos += 2;
            }
            if (s2 < RANS_L) {
                s2 = (s2 << 16) | ((short) SHORT_LE.get(payload, pos) & 0xFFFF);
                pos += 2;
            }
            if (s3 < RANS_L) {
                s3 = (s3 << 16) | ((short) SHORT_LE.get(payload, pos) & 0xFFFF);
                pos += 2;
            }
            i += 4;
        }
        // The rest, a byte at a time, checking that the payload does not run out.
        int[] lanes = {s0, s1, s2, s3};
        for (; i < outLen; i++) {
            int st = lanes[i & 3];
            int t = table[st & PROB_MASK];
            out[i] = (byte) t;
            st = ((t >>> 8) & 0x7FF) * (st >>> PROB_BITS) + (t >>> 19);
            if (st < RANS_L) {
                if (pos + 2 > end) throw new EOFException("Truncated rANS payload");
                st = (st << 16) | ((short) SHORT_LE.get(payload, pos) & 0xFFFF);
                pos += 2;
            }
            lanes[i & 3] = st;
        }
        if (pos != end
                || lanes[0] != RANS_L
                || lanes[1] != RANS_L
                || lanes[2] != RANS_L
                || lanes[3] != RANS_L) {
            throw new IOException("Corrupt rANS trailer");
        }
    }
}
