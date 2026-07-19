package sparkid;

/**
 * Algorithm constants for the SparkId ID generator.
 *
 * <p>Mirrors {@code js/src/constants.ts} from the sparkid monorepo.
 */
public final class Constants {
    private Constants() {}

    /** Base58 alphabet — excludes visually ambiguous characters (0, O, I, l). */
    public static final String ALPHABET =
        "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    /** Number of characters in the Base58 alphabet. */
    public static final int BASE = 58;

    // ID structure: [8-char timestamp][6-char counter][7-char random] = 21 chars
    public static final int TIMESTAMP_CHAR_COUNT = 8;
    public static final int COUNTER_CHAR_COUNT = 6;
    public static final int RANDOM_CHAR_COUNT = 7;
    public static final int ID_LENGTH =
        TIMESTAMP_CHAR_COUNT + COUNTER_CHAR_COUNT + RANDOM_CHAR_COUNT;

    /** Maximum encodable timestamp: 58^8 - 1 = 128_063_081_718_015. */
    public static final long MAX_TIMESTAMP = 128_063_081_718_015L;

    /** How many random bytes to fetch per batch. */
    public static final int RANDOM_BATCH_SIZE = 16384;
}
