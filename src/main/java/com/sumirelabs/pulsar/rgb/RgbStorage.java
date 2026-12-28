/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import com.sumirelabs.pulsar.light.SWMRNibbleArray;
import com.sumirelabs.pulsar.util.ByteArrays;

/** Mutable engine storage, written only inside its lighting-lane reservation. */
public final class RgbStorage {

    public static final int NO_FILTER = Integer.MIN_VALUE;
    private static final byte[] FULL_SKY = RgbSnapshot.saturatedPlane();
    /** Word-at-a-time scan for any nonzero nibble. */
    private static boolean hasLight(byte[] bytes) {
        return !ByteArrays.isAllZero(bytes);
    }
    public final SWMRNibbleArray[][] channels = new SWMRNibbleArray[3][];
    public final boolean[][] empty = new boolean[3][];
    public final int minSection;
    /** Position of a block in the chunk that colors sky light, such as stained glass: y << 8 | z << 4 | x. */
    public int filter = NO_FILTER;
    public RgbStorage(int minSection, int count) {
        this(minSection, count, true);
    }
    private RgbStorage(int minSection, int count, boolean initialize) {
        this.minSection = minSection;
        for (int c = 0; c < 3; c++) {
            channels[c] = new SWMRNibbleArray[count];
            if (initialize)
                for (int s = 0; s < count; s++)
                    channels[c][s] = new SWMRNibbleArray(null, true);
        }
    }
    public RgbSnapshot snapshot(long revision) {
        return snapshot(revision, null);
    }
    public RgbSnapshot maximumSnapshot(long revision, boolean sky, RgbSnapshot previous) {
        byte[][][] data = new byte[3][channels[0].length][];
        boolean compatible = previous != null && previous.minSection == minSection
            && previous.sectionCount() == data[0].length;
        for (int c = 0; c < 3; c++) {
            if (sky)
                data[c] = resolveSky(channels[c], true);
            else
                for (int s = 0; s < data[c].length; s++) {
                    SWMRNibbleArray nibble = channels[c][s];
                    byte[] bytes = immutableVisible(nibble);
                    // An unchanged section still shows the plane the previous snapshot handed back,
                    // which is known to hold light; only new bytes need the scan.
                    if (bytes != null && (compatible && bytes == previous.ownedSection(c, s) || hasLight(bytes)))
                        data[c][s] = bytes;
                }
        }
        RgbSnapshot snapshot = RgbSnapshot.captureFrozenMax(minSection, revision, data, previous);
        for (int c = 0; c < 3; c++)
            for (int s = 0; s < channels[c].length; s++) {
                SWMRNibbleArray nibble = channels[c][s];
                if (nibble != null && !nibble.isNullNibbleVisible() && !nibble.isFullVisible())
                    nibble.adoptImmutableVisibleData(snapshot.ownedSection(c, s));
            }
        return snapshot;
    }
    /** Sky sections where every channel is NULL, so each extrudes from above; null when there are none. */
    public boolean[] lazySkySections() {
        boolean[] lazy = null;
        for (int s = 0; s < channels[0].length; s++) {
            boolean all = true;
            for (int c = 0; c < 3 && all; c++)
                all = channels[c][s] == null || channels[c][s].isNullNibbleVisible();
            if (all) {
                if (lazy == null)
                    lazy = new boolean[channels[0].length];
                lazy[s] = true;
            }
        }
        return lazy;
    }
    private static byte[] immutableVisible(SWMRNibbleArray nibble) {
        if (nibble == null)
            return null;
        if (nibble.canShareVisibleData())
            return nibble.shareVisibleData();
        byte[] bytes = nibble.getVisibleData();
        return bytes == null ? null : bytes.clone();
    }
    public static RgbSnapshot whiteSkySnapshot(int minSection, long revision, SWMRNibbleArray[] canonical,
        RgbSnapshot previous) {
        byte[][] scalar = resolveSky(canonical);
        return RgbSnapshot.capture(minSection, revision, new byte[][][]{scalar, scalar, scalar}, scalar, previous);
    }
    public static RgbStorage fromSky(com.sumirelabs.pulsar.util.WorldHeightContext height,
        SWMRNibbleArray[] canonical, boolean[] empty) {
        RgbStorage result = new RgbStorage(height.getMinLightSection(), height.getTotalLightSections(), false);
        for (int c = 0; c < 3; c++) {
            result.empty[c] = empty == null ? null : empty.clone();
        }
        for (int s = 0; s < result.channels[0].length; s++) {
            SWMRNibbleArray source = canonical[s];
            // Freeze only engine-owned storage. Vanilla wrappers must retain
            // their writable array identity and keep the independent-copy path.
            boolean share = source != null && source.canShareVisibleData();
            byte[] bytes = source == null || source.isNullNibbleVisible() || source.isFullVisible()
                ? null
                : share ? source.shareVisibleData() : source.getVisibleData();
            for (int c = 0; c < 3; c++) {
                SWMRNibbleArray copy;
                if (source == null || source.isNullNibbleVisible())
                    copy = new SWMRNibbleArray(null, true);
                else if (source.isFullVisible()) {
                    copy = new SWMRNibbleArray();
                    copy.setFull();
                    copy.updateVisible();
                } else {
                    copy = share
                        ? SWMRNibbleArray.fromImmutable(bytes)
                        : SWMRNibbleArray.fromOwned(bytes == null ? null : bytes.clone(),
                            bytes == null ? SWMRNibbleArray.INIT_STATE_UNINIT : SWMRNibbleArray.INIT_STATE_INIT);
                }
                result.channels[c][s] = copy;
            }
        }
        return result;
    }
    public RgbSnapshot skySnapshot(com.sumirelabs.pulsar.util.WorldHeightContext height, long revision,
        SWMRNibbleArray[] canonical, RgbSnapshot previous) {
        byte[][][] data = new byte[3][][];
        for (int c = 0; c < 3; c++)
            data[c] = resolveSky(channels[c]);
        return RgbSnapshot.capture(minSection, revision, data, resolveSky(canonical), previous);
    }
    private static byte[][] resolveSky(SWMRNibbleArray[] sky) {
        return resolveSky(sky, false);
    }
    private static byte[][] resolveSky(SWMRNibbleArray[] sky, boolean freeze) {
        byte[][] result = new byte[sky.length][];
        SWMRNibbleArray above = null;
        byte[] extrusion = null;
        boolean resolved = false;
        // All 256 columns use the same first non-null section above. Resolve
        // that section once, then reuse its bottom-row extrusion across holes.
        for (int s = result.length - 1; s >= 0; s--) {
            SWMRNibbleArray nibble = sky[s];
            if (nibble != null && !nibble.isNullNibbleVisible()) {
                above = nibble;
                resolved = false;
                if (nibble.isFullVisible())
                    result[s] = FULL_SKY;
                else {
                    byte[] bytes = freeze ? immutableVisible(nibble) : nibble.getVisibleData();
                    if (bytes != null && hasLight(bytes))
                        result[s] = bytes;
                }
            } else {
                if (!resolved) {
                    extrusion = extrudeBottom(above);
                    resolved = true;
                }
                result[s] = extrusion;
            }
        }
        return result;
    }
    static byte[][] snapshotSky(SWMRNibbleArray[] sky) {
        return snapshotSky(sky, null);
    }
    static byte[][] snapshotSky(SWMRNibbleArray[] sky, byte[][] previous) {
        byte[][] result = new byte[sky.length][];
        boolean reuse = previous != null && previous.length == sky.length;
        SWMRNibbleArray above = null;
        byte[] extrusion = null;
        boolean resolved = false;
        for (int s = result.length - 1; s >= 0; s--) {
            SWMRNibbleArray nibble = sky[s];
            if (nibble != null && !nibble.isNullNibbleVisible()) {
                above = nibble;
                resolved = false;
                result[s] = nibble.isFullVisible()
                    ? FULL_SKY
                    : RgbSnapshot.copyPlane(nibble.getVisibleData(), reuse ? previous[s] : null);
            } else {
                // extrudeBottom returns fresh owned bytes or the shared full
                // constant; capture once for every contiguous run of holes.
                if (!resolved) {
                    extrusion = extrudeBottom(above);
                    resolved = true;
                    if (reuse && java.util.Arrays.equals(extrusion, previous[s]))
                        extrusion = previous[s];
                }
                result[s] = extrusion;
            }
        }
        return result;
    }
    private static byte[] extrudeBottom(SWMRNibbleArray above) {
        if (above == null || above.isFullVisible())
            return FULL_SKY;
        byte[] bytes = above.getVisibleData();
        if (bytes == null)
            return null;
        boolean nonzero = false, full = true;
        for (int i = 0; i < 128; i++) {
            nonzero |= bytes[i] != 0;
            full &= bytes[i] == (byte) 0xFF;
        }
        if (!nonzero)
            return null;
        if (full)
            return FULL_SKY;
        byte[] extrusion = new byte[2048];
        for (int row = 0; row < 16; row++)
            System.arraycopy(bytes, 0, extrusion, row * 128, 128);
        return extrusion;
    }
    public RgbSnapshot snapshot(long revision, SWMRNibbleArray[] canonical) {
        return snapshot(revision, canonical, null);
    }
    public RgbSnapshot snapshot(long revision, SWMRNibbleArray[] canonical, RgbSnapshot previous) {
        byte[][][] data = new byte[3][channels[0].length][];
        for (int c = 0; c < 3; c++)
            for (int s = 0; s < data[c].length; s++) {
                SWMRNibbleArray n = channels[c][s];
                byte[] bytes = n == null ? null : n.getVisibleData();
                if (bytes != null && hasLight(bytes))
                    data[c][s] = bytes;
            }
        if (canonical == null)
            return new RgbSnapshot(minSection, revision, data);
        byte[][] scalar = new byte[channels[0].length][];
        for (int i = 0; i < scalar.length; i++)
            if (i < canonical.length && canonical[i] != null) {
                byte[] bytes = canonical[i].getVisibleData();
                if (bytes != null && hasLight(bytes))
                    scalar[i] = bytes;
            }
        return RgbSnapshot.capture(minSection, revision, data, scalar, previous);
    }

}
