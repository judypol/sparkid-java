package sparkid;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Stateful, non-thread-safe SparkId generator.
 *
 * <p>Each instance maintains internal state (timestamp cache, random buffer, counter).
 * For thread-safe usage, use {@link SparkId#generate()} which wraps an
 * {@code IdGenerator} in a {@link ThreadLocal}, or synchronize externally.
 *
 * <p>Port of {@code js/src/index.ts} from the sparkid monorepo.
 */
public class IdGenerator {

    // ---- Lookup tables (class-level, shared across all instances) ----

    private static final char[] ALPHABET = Constants.ALPHABET.toCharArray();

    // derived layout constants
    private static final int COUNTER_HEAD_CHAR_COUNT = Constants.COUNTER_CHAR_COUNT - 1; // 5
    private static final int COUNTER_HEAD_LAST_INDEX =
        Constants.TIMESTAMP_CHAR_COUNT + COUNTER_HEAD_CHAR_COUNT - 1; // 12

    // Timestamp encoding: remainder (0-57) -> single char
    private static final char[] TIMESTAMP_LOOKUP;

    // Random encoding: for each byte 0-255, mask to 6 bits (0-63).
    // Values < 58 map to their alphabet char; values >= 58 are rejected (0).
    // No modulo bias.
    private static final char[] RANDOM_CHARCODE_LOOKUP = new char[256];

    // Successor table: char code -> next Base58 char code, or 0 if carry needed.
    private static final int[] SUCCESSOR_CC;

    // Successor table (char version) for carry propagation in string prefix
    private static final char[] SUCCESSOR;

    // Reverse lookup: char code -> Base58 index (0-57), or -1 if invalid
    private static final int[] BASE58_INDEX;

    private static final char FIRST_CHAR = Constants.ALPHABET.charAt(0); // '1'
    private static final int FIRST_CHAR_CODE = FIRST_CHAR; // promoted to int: 49

    static {
        TIMESTAMP_LOOKUP = new char[Constants.BASE];
        for (int i = 0; i < Constants.BASE; i++) {
            TIMESTAMP_LOOKUP[i] = ALPHABET[i];
        }

        for (int b = 0; b < 256; b++) {
            int value = b & 0x3F;
            RANDOM_CHARCODE_LOOKUP[b] = (char) (value < Constants.BASE ? ALPHABET[value] : 0);
        }

        int lastCharCode = ALPHABET[Constants.BASE - 1]; // 'z' = 122
        int tableSize = lastCharCode + 1; // 123
        SUCCESSOR_CC = new int[tableSize];
        SUCCESSOR = new char[tableSize];
        for (int i = 0; i < Constants.BASE - 1; i++) {
            int code = ALPHABET[i];
            SUCCESSOR_CC[code] = ALPHABET[i + 1];
            SUCCESSOR[code] = (char) ALPHABET[i + 1];
        }
        // Last char ('z') stays 0 (carry)

        BASE58_INDEX = new int[tableSize];
        Arrays.fill(BASE58_INDEX, -1);
        for (int i = 0; i < Constants.BASE; i++) {
            BASE58_INDEX[ALPHABET[i]] = i;
        }
    }

    // ---- Instance state ----

    private long timestampCacheMs = Long.MIN_VALUE;
    private final char[] timestampBuf = new char[Constants.TIMESTAMP_CHAR_COUNT];  // 8 chars
    private final char[] prefixBuf = new char[Constants.TIMESTAMP_CHAR_COUNT + COUNTER_HEAD_CHAR_COUNT];  // 13 chars
    private int counterTailCharCode = FIRST_CHAR_CODE;

    // Random buffers — lazily allocated on first refill
    private byte[] randomRaw;
    private char[] randomCharCodes;
    private int randomCharCount;
    private int randomCharPosition;

    private final SecureRandom secureRandom = new SecureRandom();

    /** Creates a new IdGenerator with independent internal state. */
    public IdGenerator() {}

    /**
     * Generate the next SparkId at the current system time.
     *
     * @return a 21-character Base58 SparkId string
     */
    public String next() {
        return nextAt(System.currentTimeMillis());
    }

    /**
     * Generate the next SparkId at a specific millisecond timestamp.
     *
     * @param timestampMs milliseconds since Unix epoch
     * @return a 21-character Base58 SparkId string
     * @throws IllegalArgumentException if timestampMs is out of valid range
     *                                  (negative or exceeds MAX_TIMESTAMP) and a full
     *                                  re-encode is required
     */
    public String nextAt(long timestampMs) {
        if (timestampCacheMs == Long.MIN_VALUE) {
            // First call: full encode
            encodeTimestamp(timestampMs);
            seedCounter();
        } else if (timestampMs > timestampCacheMs) {
            long delta = timestampMs - timestampCacheMs;
            if (delta <= Constants.BASE) {
                timestampCacheMs = timestampMs;
                incrementEncodedTimestamp((int) delta);
            } else {
                encodeTimestamp(timestampMs);
            }
            seedCounter();
        } else {
            // Same millisecond or clock went backward: increment counter tail
            int nxt = SUCCESSOR_CC[counterTailCharCode];
            if (nxt != 0) {
                counterTailCharCode = nxt;
            } else {
                incrementCarry();
            }
        }

        // Ensure random buffer has enough chars for the tail
        while (randomCharPosition + Constants.RANDOM_CHAR_COUNT > randomCharCount) {
            refillRandom();
        }

        return buildId();
    }

    // ---- Private helpers ----

    private void encodeTimestamp(long timestamp) {
        if (timestamp < 0 || timestamp > Constants.MAX_TIMESTAMP) {
            throw new IllegalArgumentException(
                "Timestamp out of range: " + timestamp
                    + " (valid range: 0 to " + Constants.MAX_TIMESTAMP + ")");
        }
        timestampCacheMs = timestamp;
        long t = timestamp;
        for (int i = Constants.TIMESTAMP_CHAR_COUNT - 1; i >= 0; i--) {
            timestampBuf[i] = TIMESTAMP_LOOKUP[(int) (t % Constants.BASE)];
            t /= Constants.BASE;
        }
    }

    /**
     * Increment the cached timestamp prefix by delta (1..58).
     *
     * <p>Decodes the last character, adds delta, and replaces the character.
     * If the result carries, falls back to full re-encode propagation.
     */
    private void incrementEncodedTimestamp(int delta) {
        int lastIdx = BASE58_INDEX[timestampBuf[Constants.TIMESTAMP_CHAR_COUNT - 1]];
        int newIndex = lastIdx + delta;
        if (newIndex < Constants.BASE) {
            timestampBuf[Constants.TIMESTAMP_CHAR_COUNT - 1] = TIMESTAMP_LOOKUP[newIndex];
            return;
        }
        int carryPosition = -1;
        for (int i = Constants.TIMESTAMP_CHAR_COUNT - 2; i >= 0; i--) {
            if (SUCCESSOR[timestampBuf[i]] != 0) {
                carryPosition = i;
                break;
            }
        }
        if (carryPosition < 0) {
            throw new IllegalArgumentException(
                "Timestamp out of range: " + timestampCacheMs
                    + " (valid range: 0 to " + Constants.MAX_TIMESTAMP + ")");
        }
        timestampBuf[carryPosition] = SUCCESSOR[timestampBuf[carryPosition]];
        Arrays.fill(timestampBuf, carryPosition + 1, Constants.TIMESTAMP_CHAR_COUNT - 1, FIRST_CHAR);
        timestampBuf[Constants.TIMESTAMP_CHAR_COUNT - 1] = TIMESTAMP_LOOKUP[newIndex - Constants.BASE];
    }

    private void refillRandom() {
        if (randomRaw == null) {
            randomRaw = new byte[Constants.RANDOM_BATCH_SIZE];
            randomCharCodes = new char[Constants.RANDOM_BATCH_SIZE];
        }
        secureRandom.nextBytes(randomRaw);
        int count = 0;
        for (int i = 0; i < Constants.RANDOM_BATCH_SIZE; i++) {
            char cc = RANDOM_CHARCODE_LOOKUP[randomRaw[i] & 0xFF];
            if (cc != 0) {
                randomCharCodes[count++] = cc;
            }
        }
        randomCharCount = count;
        randomCharPosition = 0;
    }

    /**
     * Seed the counter from the random buffer.
     *
     * <p>Consumes 6 random chars: first 5 become the counter head (appended to
     * the timestamp prefix), 6th becomes the counter tail char code.
     */
    private void seedCounter() {
        while (randomCharPosition + Constants.COUNTER_CHAR_COUNT > randomCharCount) {
            refillRandom();
        }
        int pos = randomCharPosition;
        randomCharPosition = pos + Constants.COUNTER_CHAR_COUNT;
        System.arraycopy(timestampBuf, 0, prefixBuf, 0, Constants.TIMESTAMP_CHAR_COUNT);
        System.arraycopy(randomCharCodes, pos, prefixBuf, Constants.TIMESTAMP_CHAR_COUNT, COUNTER_HEAD_CHAR_COUNT);
        counterTailCharCode = randomCharCodes[pos + 5];
    }

    /**
     * Handle carry propagation through the counter head.
     *
     * <p>Called when the counter tail char overflows. Walks backward through
     * the counter head chars (positions 12 down to 8). On full overflow
     * (all 6 counter chars maxed), bumps the timestamp forward by 1 ms
     * and reseeds.
     */
    private void incrementCarry() {
        for (int i = COUNTER_HEAD_LAST_INDEX; i >= Constants.TIMESTAMP_CHAR_COUNT; i--) {
            char next = SUCCESSOR[prefixBuf[i]];
            if (next != 0) {
                prefixBuf[i] = next;
                Arrays.fill(prefixBuf, i + 1, COUNTER_HEAD_LAST_INDEX + 1, FIRST_CHAR);
                counterTailCharCode = FIRST_CHAR_CODE;
                return;
            }
        }
        encodeTimestamp(timestampCacheMs + 1);
        seedCounter();
    }

    private String buildId() {
        char[] chars = new char[Constants.ID_LENGTH];
        System.arraycopy(prefixBuf, 0, chars, 0, 13);
        chars[13] = (char) counterTailCharCode;
        System.arraycopy(randomCharCodes, randomCharPosition, chars, 14, Constants.RANDOM_CHAR_COUNT);
        randomCharPosition += Constants.RANDOM_CHAR_COUNT;
        return new String(chars);
    }

    void reset() {
        timestampCacheMs = Long.MIN_VALUE;
        counterTailCharCode = FIRST_CHAR_CODE;
        randomCharCount = 0;
        randomCharPosition = 0;
    }
}
