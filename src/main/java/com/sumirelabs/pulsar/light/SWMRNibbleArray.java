/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import net.minecraft.world.chunk.NibbleArray;

/**
 * Single Writer Multi Reader nibble array. Port of Starlight's design,
 * inherited from SuperNova (1.7.10) and adapted to 1.12.2 vanilla
 * {@link NibbleArray} (which uses {@link NibbleArray#getData()} instead of a
 * public {@code data} field).
 *
 * <p>State diagram:
 * <ul>
 *     <li>{@code NULL}: section does not exist, reads as 0, never written.</li>
 *     <li>{@code UNINIT}: section exists conceptually, all-zero, backing array
 *         not allocated.</li>
 *     <li>{@code INIT}: section has light data.</li>
 *     <li>{@code HIDDEN}: initialised but {@link #toVanillaNibble()} should
 *         appear null (used to keep persisted RGB-style data hidden from
 *         vanilla code paths). Pulsar's scalar release does not currently use
 *         this state but it is preserved for forward compatibility with future
 *         RGB modes.</li>
 * </ul>
 */
public final class SWMRNibbleArray {

    public static final int INIT_STATE_NULL = 0;
    public static final int INIT_STATE_UNINIT = 1;
    public static final int INIT_STATE_INIT = 2;
    public static final int INIT_STATE_HIDDEN = 3;

    public static final int ARRAY_SIZE = 16 * 16 * 16 / 2; // 2048 bytes

    // Reuse up to 4 MiB during a burst, but retain only 128 KiB per idle worker
    // across GC. The weak overflow owns only detached scratch buffers.
    static final int MAX_POOLED_WORKING_BYTES = 2048;
    private static final byte[] FULL_BYTES = new byte[ARRAY_SIZE];
    static {
        Arrays.fill(FULL_BYTES, (byte) 0xFF);
    }

    static final ThreadLocal<WorkingBytesPool> WORKING_BYTES_POOL = ThreadLocal
        .withInitial(() -> new WorkingBytesPool(MAX_POOLED_WORKING_BYTES));
    private int stateUpdating;
    private volatile int stateVisible;
    private byte[] storageUpdating;
    private boolean updatingDirty;
    // Owned, non-uniform working bytes: scalar writes need just this one guard.
    private boolean updatingWritable;
    private volatile byte[] storageVisible;
    // A section which has already needed private storage can cycle through
    // full light without allocating another visible array on every edit.
    // Untouched full sections keep this null. This array is never pooled.
    private byte[] reusableVisible;
    // Public byte-array constructors may wrap vanilla's live client storage.
    // Such arrays must keep their identity when a full section is published.
    private final boolean retainVisibleStorage;
    // Borrowed immutable RGB publication; detach before any visible byte reuse.
    private boolean visibleShared;
    // Fast section state flags
    private boolean fullFlag;
    private boolean zeroFlag;
    // Visible-side copies -- published by updateVisible(), read by render thread
    private volatile boolean fullFlagVisible;

    // NOTE: dirty byte range tracking removed in dev.7 — the fields were
    // never consumed outside SWMRNibbleArray (ChunkLightHelper.sync* always
    // does a full System.arraycopy). Saves 8 bytes/object × 36 nibbles/chunk.
    // Restore if a partial-sync optimisation is implemented later.
    private volatile boolean zeroFlagVisible;
    public SWMRNibbleArray() {
        this(null, false);
    }

    public SWMRNibbleArray(final byte[] bytes) {
        this(bytes, false);
    }
    public SWMRNibbleArray(final byte[] bytes, final boolean isNullNibble) {
        this(bytes, bytes == null
            ? (isNullNibble ? INIT_STATE_NULL : INIT_STATE_UNINIT)
            : INIT_STATE_INIT, bytes != null);
    }

    public SWMRNibbleArray(final byte[] bytes, final int state) {
        this(bytes, state, bytes != null);
    }

    /** Internal copy-on-write view. The caller must own an immutable array and
     * never modify it; use ordinary constructors for vanilla's mutable storage. */
    public static SWMRNibbleArray fromImmutable(final byte[] bytes) {
        SWMRNibbleArray result = new SWMRNibbleArray(bytes,
            bytes == null ? INIT_STATE_UNINIT : INIT_STATE_INIT, false);
        result.visibleShared = bytes != null;
        return result;
    }

    /** Transfer exclusive ownership of bytes, as opposed to wrapping vanilla storage. */
    public static SWMRNibbleArray fromOwned(final byte[] bytes, final int state) {
        return new SWMRNibbleArray(bytes, state, false);
    }
    public boolean canShareVisibleData() {
        return !this.retainVisibleStorage;
    }
    /** Freeze engine-owned visible bytes for readers; subsequent writes detach.
     * Call only while holding the lighting reservation for this section. */
    public synchronized byte[] shareVisibleData() {
        if (this.retainVisibleStorage)
            throw new IllegalStateException("Cannot freeze externally owned vanilla storage");
        this.visibleShared = this.storageVisible != null;
        if (this.storageUpdating == this.storageVisible)
            this.updatingWritable = false;
        return this.storageVisible;
    }

    /** Adopt an equal immutable publication without touching unpublished working
     * changes. Caller owns the lighting reservation and must never mutate bytes. */
    public synchronized void adoptImmutableVisibleData(final byte[] bytes) {
        if (this.retainVisibleStorage || bytes == null || this.storageVisible == null)
            return;
        if (!Arrays.equals(bytes, this.storageVisible))
            throw new IllegalArgumentException("Different visible light");
        if (this.storageUpdating == this.storageVisible && !this.updatingDirty) {
            this.storageUpdating = bytes;
            this.updatingWritable = false;
        }
        this.storageVisible = bytes;
        this.visibleShared = true;
        this.reusableVisible = null;
    }

    private SWMRNibbleArray(final byte[] bytes, final int state, final boolean retainVisibleStorage) {
        if (state < INIT_STATE_NULL || state > INIT_STATE_HIDDEN) {
            throw new IllegalArgumentException("Invalid light nibble state: " + state);
        }
        if (bytes != null && bytes.length != ARRAY_SIZE) {
            throw new IllegalArgumentException("Data of wrong length: " + bytes.length);
        }
        if (bytes == null && (state == INIT_STATE_INIT || state == INIT_STATE_HIDDEN)) {
            throw new IllegalArgumentException("Data cannot be null and have state be initialised");
        }
        this.stateUpdating = this.stateVisible = state;
        this.retainVisibleStorage = retainVisibleStorage;
        this.storageUpdating = this.storageVisible = bytes;
        this.zeroFlag = bytes == null && state == INIT_STATE_UNINIT;
        this.fullFlagVisible = this.fullFlag;
        this.zeroFlagVisible = this.zeroFlag;
    }

    private static byte[] allocateBytes() {
        final byte[] inPool = WORKING_BYTES_POOL.get().pollFirst();
        if (inPool != null) {
            return inPool;
        }
        return new byte[ARRAY_SIZE];
    }

    private static void freeBytes(final byte[] bytes) {
        if (bytes == FULL_BYTES)
            return;
        WORKING_BYTES_POOL.get().addFirst(bytes);
    }

    public static SWMRNibbleArray fromVanilla(final NibbleArray nibble) {
        if (nibble == null) {
            return new SWMRNibbleArray(null, true);
        }
        final byte[] data = nibble.getData();
        if (data == null) {
            return new SWMRNibbleArray();
        }
        // This clone is engine-owned, unlike the public client wrappers.
        return new SWMRNibbleArray(data.clone(), INIT_STATE_INIT, false);
    }

    /** Eight bytes at a time in native order. A buffer view, as Java 8 has no array view handles. */
    private static ByteBuffer words(final byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
    }

    private static boolean isAllZero(final byte[] data) {
        // Nibble storage is exactly 2048 bytes, so every read is a complete word.
        final ByteBuffer words = words(data);
        for (int offset = 0; offset < ARRAY_SIZE; offset += Long.BYTES) {
            if (words.getLong(offset) != 0L)
                return false;
        }
        return true;
    }

    public SaveState getSaveState() {
        synchronized (this) {
            final int state = this.stateVisible;
            final byte[] data = this.storageVisible;
            if (state == INIT_STATE_NULL) {
                return null;
            }
            if (state == INIT_STATE_UNINIT) {
                return new SaveState(null, state);
            }
            final boolean zero = isAllZero(data);
            if (zero) {
                return state == INIT_STATE_INIT ? new SaveState(null, INIT_STATE_UNINIT) : null;
            } else {
                return new SaveState(data.clone(), state);
            }
        }
    }

    public void extrudeLower(final SWMRNibbleArray other) {
        if (other.stateUpdating == INIT_STATE_NULL) {
            throw new IllegalArgumentException();
        }
        if (other.storageUpdating == null) {
            this.setUninitialised();
            return;
        }
        if (other.fullFlag && !this.retainVisibleStorage) {
            this.setFull();
            return;
        }

        final byte[] src = other.storageUpdating;
        final byte[] into;
        if (!this.updatingDirty || this.storageUpdating == FULL_BYTES) {
            if (this.storageUpdating != null) {
                into = this.storageUpdating = allocateBytes();
            } else {
                this.storageUpdating = into = allocateBytes();
                this.stateUpdating = INIT_STATE_INIT;
            }
            this.updatingDirty = true;
        } else {
            into = this.storageUpdating;
        }

        final int start = 0;
        final int end = (15 | (15 << 4)) >>> 1;

        /* x | (z << 4) | (y << 8) */
        for (int y = 0; y <= 15; ++y) {
            System.arraycopy(src, start, into, y << (8 - 1), end - start + 1);
        }
        this.fullFlag = other.fullFlag;
        this.zeroFlag = other.zeroFlag;
        this.updatingWritable = !this.fullFlag && !this.zeroFlag;
    }

    public void setFull() {
        this.updatingWritable = false;
        if (this.stateUpdating != INIT_STATE_HIDDEN) {
            this.stateUpdating = INIT_STATE_INIT;
        }
        if (!this.retainVisibleStorage) {
            if (this.updatingDirty && this.storageUpdating != null)
                freeBytes(this.storageUpdating);
            this.storageUpdating = FULL_BYTES;
        } else {
            Arrays.fill(this.storageUpdating == null || !this.updatingDirty
                ? this.storageUpdating = allocateBytes()
                : this.storageUpdating, (byte) -1);
        }
        this.updatingDirty = true;
        this.fullFlag = true;
        this.zeroFlag = false;
    }

    public void setZero() {
        this.updatingWritable = false;
        if (this.stateUpdating != INIT_STATE_HIDDEN) {
            this.stateUpdating = INIT_STATE_INIT;
        }
        Arrays.fill(this.storageUpdating == null || !this.updatingDirty || this.storageUpdating == FULL_BYTES
            ? this.storageUpdating = allocateBytes()
            : this.storageUpdating, (byte) 0);
        this.updatingDirty = true;
        this.fullFlag = false;
        this.zeroFlag = true;
    }

    public void setNonNull() {
        if (this.stateUpdating == INIT_STATE_HIDDEN) {
            this.stateUpdating = INIT_STATE_INIT;
            return;
        }
        if (this.stateUpdating != INIT_STATE_NULL) {
            return;
        }
        this.stateUpdating = INIT_STATE_UNINIT;
    }

    public void setNull() {
        this.updatingWritable = false;
        this.stateUpdating = INIT_STATE_NULL;
        if (this.updatingDirty && this.storageUpdating != null) {
            freeBytes(this.storageUpdating);
        }
        this.storageUpdating = null;
        this.updatingDirty = false;
        this.fullFlag = false;
        this.zeroFlag = false;
    }

    public void setUninitialised() {
        this.updatingWritable = false;
        this.stateUpdating = INIT_STATE_UNINIT;
        if (this.storageUpdating != null && this.updatingDirty) {
            freeBytes(this.storageUpdating);
        }
        this.storageUpdating = null;
        this.updatingDirty = false;
        this.fullFlag = false;
        this.zeroFlag = true;
    }

    public void setHidden() {
        if (this.stateUpdating == INIT_STATE_HIDDEN) {
            return;
        }
        if (this.stateUpdating != INIT_STATE_INIT) {
            this.setNull();
        } else {
            this.stateUpdating = INIT_STATE_HIDDEN;
        }
    }

    public boolean isDirty() {
        return this.stateUpdating != this.stateVisible || this.updatingDirty;
    }

    /** Bounds of the values that will change on publication, or -1 for identical light. */
    public long changedRenderBounds() {
        final byte[] before = this.storageVisible;
        final byte[] after = this.storageUpdating;
        if (Arrays.equals(before, after))
            return -1L;

        int minX = 15, minY = 15, minZ = 15;
        int maxX = -1, maxY = -1, maxZ = -1;
        final ByteBuffer oldWords = before == null ? null : words(before);
        final ByteBuffer newWords = after == null ? null : words(after);
        for (int offset = 0; offset < ARRAY_SIZE; offset += Long.BYTES) {
            final long oldRow = oldWords == null ? 0L : oldWords.getLong(offset);
            final long newRow = newWords == null ? 0L : newWords.getLong(offset);
            long different = oldRow ^ newRow;
            if (different == 0L)
                continue;
            if (ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN)
                different = Long.reverseBytes(different);
            final int y = offset >> 7;
            final int z = (offset >> 3) & 15;
            minX = Math.min(minX, Long.numberOfTrailingZeros(different) >> 2);
            maxX = Math.max(maxX, 15 - (Long.numberOfLeadingZeros(different) >> 2));
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        return maxX < 0 ? -1L : RenderBounds.pack(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public boolean isNullNibbleUpdating() {
        return this.stateUpdating == INIT_STATE_NULL;
    }

    public boolean isNullNibbleVisible() {
        return this.stateVisible == INIT_STATE_NULL;
    }

    public boolean isUninitialisedUpdating() {
        return this.stateUpdating == INIT_STATE_UNINIT;
    }

    public boolean isUninitialisedVisible() {
        return this.stateVisible == INIT_STATE_UNINIT;
    }

    public boolean isInitialisedUpdating() {
        return this.stateUpdating == INIT_STATE_INIT;
    }

    public boolean isInitialisedVisible() {
        return this.stateVisible == INIT_STATE_INIT;
    }

    public boolean isHiddenUpdating() {
        return this.stateUpdating == INIT_STATE_HIDDEN;
    }

    public boolean isHiddenVisible() {
        return this.stateVisible == INIT_STATE_HIDDEN;
    }

    public boolean isFullUpdating() {
        return this.fullFlag;
    }

    public boolean isZeroUpdating() {
        return this.zeroFlag;
    }

    public boolean hasUpdatingLight() {
        return this.storageUpdating != null && !this.zeroFlag
            && (this.fullFlag || !isAllZero(this.storageUpdating));
    }

    public boolean isFullVisible() {
        return this.fullFlagVisible;
    }

    public boolean isZeroVisible() {
        return this.zeroFlagVisible;
    }

    private void swapUpdatingAndMarkDirty() {
        if (this.updatingDirty && this.storageUpdating != FULL_BYTES) {
            return;
        }
        if (this.storageUpdating == null) {
            this.storageUpdating = allocateBytes();
            Arrays.fill(this.storageUpdating, (byte) 0);
        } else {
            System.arraycopy(this.storageUpdating, 0,
                this.storageUpdating = allocateBytes(), 0, ARRAY_SIZE);
        }
        if (this.stateUpdating != INIT_STATE_HIDDEN) {
            this.stateUpdating = INIT_STATE_INIT;
        }
        this.updatingDirty = true;
        this.fullFlag = false;
        this.zeroFlag = false;
    }

    public boolean updateVisible() {
        if (!this.isDirty()) {
            return false;
        }
        synchronized (this) {
            if (this.stateUpdating == INIT_STATE_NULL || this.stateUpdating == INIT_STATE_UNINIT) {
                this.storageVisible = null;
                this.reusableVisible = null;
            } else if (this.fullFlag && !this.retainVisibleStorage) {
                // The old visible array is never pooled: concurrent readers
                // may still hold it. Only unpublished working bytes are reusable.
                if (this.updatingDirty && this.storageUpdating != null)
                    freeBytes(this.storageUpdating);
                if (!this.visibleShared && this.storageVisible != null && this.storageVisible != FULL_BYTES) {
                    this.reusableVisible = this.storageVisible;
                }
                this.storageUpdating = this.storageVisible = FULL_BYTES;
            } else if (this.visibleShared && this.updatingDirty) {
                // The detached working buffer is exclusively ours. Transfer its
                // ownership to visible storage instead of cloning it again. It
                // is now published and must never be returned to the scratch pool.
                this.storageVisible = this.storageUpdating;
            } else {
                if (this.storageVisible == null || this.storageVisible == FULL_BYTES) {
                    if (this.reusableVisible != null) {
                        System.arraycopy(this.storageUpdating, 0, this.reusableVisible, 0, ARRAY_SIZE);
                        this.storageVisible = this.reusableVisible;
                        this.reusableVisible = null;
                    } else {
                        this.storageVisible = this.storageUpdating.clone();
                    }
                } else {
                    if (this.storageUpdating != this.storageVisible) {
                        System.arraycopy(this.storageUpdating, 0, this.storageVisible, 0, ARRAY_SIZE);
                    }
                }
                if (this.storageUpdating != this.storageVisible) {
                    freeBytes(this.storageUpdating);
                }
                this.storageUpdating = this.storageVisible;
            }
            if (this.updatingDirty || this.stateUpdating == INIT_STATE_NULL || this.stateUpdating == INIT_STATE_UNINIT)
                this.visibleShared = false;
            this.updatingDirty = false;
            this.updatingWritable = false;
            this.stateVisible = this.stateUpdating;
            this.fullFlagVisible = this.fullFlag;
            this.zeroFlagVisible = this.zeroFlag;
        }
        return true;
    }

    /**
     * Convert the visible state into a fresh vanilla {@link NibbleArray}.
     * Used for tooling / debug paths only — Pulsar's normal sync path writes
     * directly into the existing {@code ExtendedBlockStorage} nibbles.
     */
    public NibbleArray toVanillaNibble() {
        synchronized (this) {
            switch (this.stateVisible) {
                case INIT_STATE_HIDDEN :
                case INIT_STATE_NULL :
                    return null;
                case INIT_STATE_UNINIT :
                    return new NibbleArray();
                case INIT_STATE_INIT :
                    return new NibbleArray(this.storageVisible.clone());
                default :
                    throw new IllegalStateException();
            }
        }
    }

    /**
     * @return the raw backing byte array for the visible state, or {@code null}
     * if the state is null or uninitialised. The caller must not
     * mutate the returned array.
     */
    /** Read-only view; may be shared with immutable snapshots or constant planes. */
    public byte[] getVisibleData() {
        return this.storageVisible;
    }

    public int getUpdating(final int x, final int y, final int z) {
        return this.getUpdating((x & 15) | ((z & 15) << 4) | ((y & 15) << 8));
    }

    public int getUpdating(final int index) {
        final byte[] bytes = this.storageUpdating;
        if (bytes == null) {
            return 0;
        }
        final byte value = bytes[index >>> 1];
        return ((value >>> ((index & 1) << 2)) & 0xF);
    }

    public int getVisible(final int x, final int y, final int z) {
        return this.getVisible((x & 15) | ((z & 15) << 4) | ((y & 15) << 8));
    }

    public int getVisible(final int index) {
        final byte[] visibleBytes = this.storageVisible;
        if (visibleBytes == null) {
            return 0;
        }
        final byte value = visibleBytes[index >>> 1];
        return ((value >>> ((index & 1) << 2)) & 0xF);
    }

    public void set(final int x, final int y, final int z, final int value) {
        this.set((x & 15) | ((z & 15) << 4) | ((y & 15) << 8), value);
    }

    public byte[] getUpdatingStorage() {
        // A caller may write directly into this array; never expose the constant.
        if (this.storageUpdating == FULL_BYTES || this.visibleShared && this.storageUpdating == this.storageVisible)
            this.swapUpdatingAndMarkDirty();
        return this.storageUpdating;
    }

    /** Internal read-only view for packing; unlike getUpdatingStorage, this
     * must not detach a shared immutable plane or mark it dirty. */
    public byte[] getUpdatingData() {
        return this.storageUpdating;
    }

    public void set(final int index, final int value) {
        if (!this.updatingWritable)
            this.prepareScalarWrite();
        final int shift = (index & 1) << 2;
        final int i = index >>> 1;
        this.storageUpdating[i] = (byte) ((this.storageUpdating[i] & (0xF0 >>> shift)) | (value << shift));
    }

    private void prepareScalarWrite() {
        if (!this.updatingDirty || this.storageUpdating == FULL_BYTES)
            this.swapUpdatingAndMarkDirty();
        this.fullFlag = false;
        this.zeroFlag = false;
        this.updatingWritable = true;
    }

    /**
     * Replace the entire backing array in storageUpdating with data from src.
     * Marks dirty, clears full/zero flags. Caller is responsible for correct
     * nibble packing.
     */
    public void bulkWriteAll(final byte[] src) {
        if (!this.updatingDirty || this.storageUpdating == FULL_BYTES) {
            this.swapUpdatingAndMarkDirty();
        }
        System.arraycopy(src, 0, this.storageUpdating, 0, ARRAY_SIZE);
        this.fullFlag = false;
        this.zeroFlag = false;
        this.updatingWritable = true;
    }

    /**
     * Prepare for a full bulk write by returning a writable {@code byte[]}
     * without copying existing data. The caller will overwrite every byte.
     * Avoids the allocation + copy overhead of {@link #bulkWriteAll}.
     */
    public byte[] prepareForBulkWrite() {
        if (!this.updatingDirty || this.storageUpdating == FULL_BYTES) {
            this.storageUpdating = allocateBytes();
            if (this.stateUpdating != INIT_STATE_HIDDEN) {
                this.stateUpdating = INIT_STATE_INIT;
            }
            this.updatingDirty = true;
        }
        this.fullFlag = false;
        this.zeroFlag = false;
        this.updatingWritable = true;
        return this.storageUpdating;
    }

    /**
     * Mark the entire section dirty without writing data. Used after external
     * code has written directly to the array returned by
     * {@link #getUpdatingStorage()}.
     */
    public void markDirtyAll() {
        if (!this.updatingDirty || this.storageUpdating == FULL_BYTES) {
            this.swapUpdatingAndMarkDirty();
        }
        this.fullFlag = false;
        this.zeroFlag = false;
    }

    public static final class SaveState {

        public final byte[] data;
        public final int state;

        public SaveState(final byte[] data, final int state) {
            this.data = data;
            this.state = state;
        }

    }

}
