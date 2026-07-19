package sparkid;

import java.util.Arrays;
import java.util.Date;
import java.util.Objects;

/**
 * An immutable, time-sortable, 21-character Base58 unique ID.
 *
 * <p>This is the primary value type. Create IDs via the factory methods:
 * <ul>
 *   <li>{@link #generate()} — thread-safe, uses per-thread generator
 *   <li>{@link #generateAt(Date)} — deterministic timestamp
 *   <li>{@link #fromString(String)} — parse a validated string
 *   <li>{@link #fromBytes(byte[])} — unpack from binary
 * </ul>
 *
 * <p>Equivalent to {@code SparkId} in the Rust crate and
 * the string returned by {@code generateId()} in JS/Python.
 */
public final class SparkId implements Comparable<SparkId> {

    private final String value;

    // Tables shared by extractTimestamp, toBytes, fromBytes
    private static final byte[] DECODE = new byte[128];
    private static final char[] ENCODE = new char[64];

    private static final int BINARY_LENGTH = 16;
    private static final int INDEX_MASK = 0x3F;
    private static final int ASCII_MASK = 0x7F;
    private static final int PADDING_MASK = 0x03;
    private static final int TAIL_SHIFT = 2;
    private static final byte INVALID_INDEX = (byte) 0xFF;

    static {
        Arrays.fill(DECODE, INVALID_INDEX);
        for (int i = 0; i < Constants.BASE; i++) {
            DECODE[Constants.ALPHABET.charAt(i)] = (byte) i;
        }
        for (int i = 0; i < Constants.BASE; i++) {
            ENCODE[i] = Constants.ALPHABET.charAt(i);
        }
    }

    // Thread-local generator for thread-safe static API
    private static final ThreadLocal<IdGenerator> THREAD_GENERATOR =
        ThreadLocal.withInitial(IdGenerator::new);

    // ---- Construction ----

    private SparkId(String value) {
        this.value = value;
    }

    /** Generate a new SparkId at the current system time (thread-safe). */
    public static SparkId generate() {
        return new SparkId(THREAD_GENERATOR.get().next());
    }

    /**
     * Generate a new SparkId at a specific timestamp (thread-safe).
     *
     * @param timestamp the desired creation time
     * @return a new SparkId
     * @throws NullPointerException if timestamp is null
     * @throws IllegalArgumentException if the Date is invalid (NaN)
     */
    public static SparkId generateAt(Date timestamp) {
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        long ms = timestamp.getTime();
        if (Double.isNaN(ms)) {
            throw new IllegalArgumentException("invalid Date (getTime() returned NaN)");
        }
        return new SparkId(THREAD_GENERATOR.get().nextAt(ms));
    }

    /**
     * Parse a 21-character Base58 string into a SparkId.
     *
     * @param s a 21-character Base58 SparkId string
     * @return the parsed SparkId
     * @throws SparkIdFormatException if the string is not a valid SparkId
     */
    public static SparkId fromString(String s) {
        validateSparkIdString(s);
        return new SparkId(s);
    }

    /**
     * Unpack a 16-byte binary representation into a SparkId.
     *
     * @param bytes a 16-byte array containing a packed SparkId
     * @return the unpacked SparkId
     * @throws SparkIdFormatException if the binary data is invalid
     */
    public static SparkId fromBytes(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        return new SparkId(bytesToId(bytes));
    }

    // ---- Instance methods ----

    /** The 21-character Base58 string representation. */
    public String value() {
        return value;
    }

    /** Extract the embedded timestamp as milliseconds since Unix epoch. */
    public long timestampMs() {
        return decodeTimestampPrefix(value);
    }

    /** Extract the embedded timestamp as a {@link Date}. */
    public Date timestamp() {
        return new Date(timestampMs());
    }

    /**
     * Pack this SparkId into a 16-byte binary representation.
     *
     * <p>Sort order is preserved: byte-wise comparison gives the same
     * ordering as string comparison.
     */
    public byte[] toBytes() {
        return idToBytes(value);
    }

    // ---- Object overrides ----

    @Override
    public String toString() {
        return value;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof SparkId that && this.value.equals(that.value));
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public int compareTo(SparkId other) {
        return this.value.compareTo(other.value);
    }

    // ---- Static convenience API (string-based, like JS/Python) ----

    /**
     * Thread-safe convenience: generate a 21-char Base58 ID string
     * at the current system time.
     */
    public static String generateId() {
        return THREAD_GENERATOR.get().next();
    }

    /**
     * Thread-safe convenience: generate an ID string at a specific timestamp.
     *
     * @param timestamp a Date instance
     * @return a 21-character Base58 SparkId string
     * @throws NullPointerException if timestamp is null
     * @throws IllegalArgumentException for invalid Date (NaN)
     */
    public static String generateIdAt(Date timestamp) {
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        long ms = timestamp.getTime();
        if (Double.isNaN(ms)) {
            throw new IllegalArgumentException("invalid Date (getTime() returned NaN)");
        }
        return THREAD_GENERATOR.get().nextAt(ms);
    }

    /**
     * Extract the embedded timestamp from a SparkId string.
     *
     * @param id a 21-character Base58 SparkId string
     * @return the embedded timestamp as a Date
     * @throws SparkIdFormatException if the string is not a valid SparkId
     */
    public static Date extractTimestamp(String id) {
        return new Date(extractTimestampMs(id));
    }

    /**
     * Pack a 21-character SparkId string into a 16-byte binary representation.
     *
     * @param id a 21-character Base58 SparkId string
     * @return a 16-byte array
     * @throws SparkIdFormatException if the string is not a valid SparkId
     */
    public static byte[] toBytes(String id) {
        validateSparkIdString(id);
        return idToBytes(id);
    }

    // ---- Internal helpers ----

    static long extractTimestampMs(String id) {
        validateSparkIdString(id);
        return decodeTimestampPrefix(id);
    }

    static void validateSparkIdString(String s) {
        Objects.requireNonNull(s, "SparkId string must not be null");
        if (s.length() != Constants.ID_LENGTH) {
            throw new SparkIdFormatException(
                "expected " + Constants.ID_LENGTH + "-character string, got " + s.length());
        }
        for (int i = 0; i < Constants.ID_LENGTH; i++) {
            char c = s.charAt(i);
            if (c >= 128 || DECODE[c] == INVALID_INDEX) {
                throw new SparkIdFormatException(
                    "invalid Base58 character '" + c + "' at position " + i);
            }
        }
    }

    static long decodeTimestampPrefix(String s) {
        long ms = 0;
        for (int i = 0; i < Constants.TIMESTAMP_CHAR_COUNT; i++) {
            int idx = DECODE[s.charAt(i)] & 0xFF;
            ms = ms * Constants.BASE + idx;
        }
        return ms;
    }

    static byte[] idToBytes(String id) {
        byte[] out = new byte[BINARY_LENGTH];

        int i0 = DECODE[id.charAt(0)] & 0xFF;
        int i1 = DECODE[id.charAt(1)] & 0xFF;
        int i2 = DECODE[id.charAt(2)] & 0xFF;
        int i3 = DECODE[id.charAt(3)] & 0xFF;
        int i4 = DECODE[id.charAt(4)] & 0xFF;
        int i5 = DECODE[id.charAt(5)] & 0xFF;
        int i6 = DECODE[id.charAt(6)] & 0xFF;
        int i7 = DECODE[id.charAt(7)] & 0xFF;
        int i8 = DECODE[id.charAt(8)] & 0xFF;
        int i9 = DECODE[id.charAt(9)] & 0xFF;
        int i10 = DECODE[id.charAt(10)] & 0xFF;
        int i11 = DECODE[id.charAt(11)] & 0xFF;
        int i12 = DECODE[id.charAt(12)] & 0xFF;
        int i13 = DECODE[id.charAt(13)] & 0xFF;
        int i14 = DECODE[id.charAt(14)] & 0xFF;
        int i15 = DECODE[id.charAt(15)] & 0xFF;
        int i16 = DECODE[id.charAt(16)] & 0xFF;
        int i17 = DECODE[id.charAt(17)] & 0xFF;
        int i18 = DECODE[id.charAt(18)] & 0xFF;
        int i19 = DECODE[id.charAt(19)] & 0xFF;
        int i20 = DECODE[id.charAt(20)] & 0xFF;

        // Pack 4 indices per 3 bytes, MSB-first
        out[0] = (byte) ((i0 << 2) | (i1 >>> 4));
        out[1] = (byte) (((i1 & 0xF) << 4) | (i2 >>> 2));
        out[2] = (byte) (((i2 & 0x3) << 6) | i3);
        out[3] = (byte) ((i4 << 2) | (i5 >>> 4));
        out[4] = (byte) (((i5 & 0xF) << 4) | (i6 >>> 2));
        out[5] = (byte) (((i6 & 0x3) << 6) | i7);
        out[6] = (byte) ((i8 << 2) | (i9 >>> 4));
        out[7] = (byte) (((i9 & 0xF) << 4) | (i10 >>> 2));
        out[8] = (byte) (((i10 & 0x3) << 6) | i11);
        out[9] = (byte) ((i12 << 2) | (i13 >>> 4));
        out[10] = (byte) (((i13 & 0xF) << 4) | (i14 >>> 2));
        out[11] = (byte) (((i14 & 0x3) << 6) | i15);
        out[12] = (byte) ((i16 << 2) | (i17 >>> 4));
        out[13] = (byte) (((i17 & 0xF) << 4) | (i18 >>> 2));
        out[14] = (byte) (((i18 & 0x3) << 6) | i19);
        out[15] = (byte) (i20 << TAIL_SHIFT);
        return out;
    }

    static String bytesToId(byte[] bytes) {
        if (bytes.length != BINARY_LENGTH) {
            throw new SparkIdFormatException(
                "expected " + BINARY_LENGTH + " bytes, got " + bytes.length);
        }

        if ((bytes[15] & PADDING_MASK) != 0) {
            throw new SparkIdFormatException("non-zero padding bits in binary SparkId");
        }

        // Convert to unsigned ints to avoid sign extension in bit ops
        int[] b = new int[BINARY_LENGTH];
        for (int i = 0; i < BINARY_LENGTH; i++) {
            b[i] = bytes[i] & 0xFF;
        }

        // Unpack 6-bit indices
        int i0 = (b[0] >>> 2) & INDEX_MASK;
        int i1 = ((b[0] & 0x3) << 4) | (b[1] >>> 4);
        int i2 = ((b[1] & 0xF) << 2) | (b[2] >>> 6);
        int i3 = b[2] & INDEX_MASK;
        int i4 = (b[3] >>> 2) & INDEX_MASK;
        int i5 = ((b[3] & 0x3) << 4) | (b[4] >>> 4);
        int i6 = ((b[4] & 0xF) << 2) | (b[5] >>> 6);
        int i7 = b[5] & INDEX_MASK;
        int i8 = (b[6] >>> 2) & INDEX_MASK;
        int i9 = ((b[6] & 0x3) << 4) | (b[7] >>> 4);
        int i10 = ((b[7] & 0xF) << 2) | (b[8] >>> 6);
        int i11 = b[8] & INDEX_MASK;
        int i12 = (b[9] >>> 2) & INDEX_MASK;
        int i13 = ((b[9] & 0x3) << 4) | (b[10] >>> 4);
        int i14 = ((b[10] & 0xF) << 2) | (b[11] >>> 6);
        int i15 = b[11] & INDEX_MASK;
        int i16 = (b[12] >>> 2) & INDEX_MASK;
        int i17 = ((b[12] & 0x3) << 4) | (b[13] >>> 4);
        int i18 = ((b[13] & 0xF) << 2) | (b[14] >>> 6);
        int i19 = b[14] & INDEX_MASK;
        int i20 = (b[15] >>> TAIL_SHIFT) & INDEX_MASK;

        // Validate and encode
        char[] chars = new char[Constants.ID_LENGTH];
        int[] indices = {i0, i1, i2, i3, i4, i5, i6, i7, i8, i9, i10,
            i11, i12, i13, i14, i15, i16, i17, i18, i19, i20};
        for (int i = 0; i < Constants.ID_LENGTH; i++) {
            if (indices[i] >= Constants.BASE) {
                throw new SparkIdFormatException(
                    "invalid 6-bit index in binary SparkId: " + indices[i]);
            }
            chars[i] = ENCODE[indices[i]];
        }
        return new String(chars);
    }
}
