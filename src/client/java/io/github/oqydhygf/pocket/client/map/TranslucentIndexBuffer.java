package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * The index buffer that draws a chunk's see-through quads back to front (see {@link
 * TranslucentQuads}), sorted again on the GPU only when the camera's view of them changes.
 */
public final class TranslucentIndexBuffer implements AutoCloseable {
    private final TranslucentQuads quads;
    private final GpuBuffer buffer;
    private final IndexType type;
    private long sortedFor = TranslucentQuads.NO_VIEW;

    private TranslucentIndexBuffer(TranslucentQuads quads, GpuBuffer buffer, IndexType type) {
        this.quads = quads;
        this.buffer = buffer;
        this.type = type;
    }

    /** Allocates an (unsorted) index buffer for {@code quads}, or returns {@code null} for none. */
    public static @Nullable TranslucentIndexBuffer create(@Nullable TranslucentQuads quads) {
        if (quads == null) return null;
        IndexType type = IndexType.least(quads.count() * 4);
        GpuBuffer buffer =
                RenderSystem.getDevice()
                        .createBuffer(
                                () -> "pocket map 3d translucent order",
                                GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
                                (long) quads.count() * 6 * type.bytes);
        return new TranslucentIndexBuffer(quads, buffer, type);
    }

    /** Bytes held: the indices on the GPU and what sorts them. */
    public int bytes() {
        return (int) buffer.size() + quads.bytes();
    }

    /**
     * Sorts the quads back to front for a camera at chunk-local {@code (x, z)} and world {@code y},
     * unless they already are for its view.
     */
    public void sortFor(double x, double y, double z) {
        if (buffer.isClosed()) return;
        long view = quads.viewKey(x, y, z);
        if (view == sortedFor) return;
        int[] order = quads.backToFront(view);
        ByteBuffer data = MemoryUtil.memAlloc((int) buffer.size());
        try {
            for (int quad : order) {
                int first = quad * 4;
                // As the game's sequential quad indices: two triangles, 0-1-2 and 2-3-0.
                put(data, first);
                put(data, first + 1);
                put(data, first + 2);
                put(data, first + 2);
                put(data, first + 3);
                put(data, first);
            }
            data.flip();
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), data);
            sortedFor = view;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void put(ByteBuffer data, int index) {
        if (type == IndexType.SHORT) {
            data.putShort((short) index);
        } else {
            data.putInt(index);
        }
    }

    /** Whether the buffer holds an order to draw with. */
    public boolean sorted() {
        return sortedFor != TranslucentQuads.NO_VIEW && !buffer.isClosed();
    }

    public GpuBuffer buffer() {
        return buffer;
    }

    public IndexType type() {
        return type;
    }

    public boolean isClosed() {
        return buffer.isClosed();
    }

    @Override
    public void close() {
        if (!buffer.isClosed()) buffer.close();
    }
}
