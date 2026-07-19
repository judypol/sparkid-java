package sparkid;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive test suite for SparkId.
 * Ported from {@code js/tests/test_sparkid.ts} and {@code rust/tests/test_sparkid.rs}.
 */
class SparkIdTest {

    private static final String ALPHABET = Constants.ALPHABET;
    private static final int BASE = Constants.BASE;
    private static final Set<Character> VALID_CHARS =
            ALPHABET.chars().mapToObj(c -> (char) c).collect(Collectors.toSet());

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    static long decodeTimestamp(String encoded) {
        long val = 0;
        for (int i = 0; i < 8; i++) {
            val = val * BASE + ALPHABET.indexOf(encoded.charAt(i));
        }
        return val;
    }

    // -----------------------------------------------------------------------
    // ID format
    // -----------------------------------------------------------------------

    @Test
    void idIsAlways21Characters() {
        IdGenerator gen = new IdGenerator();
        for (int i = 0; i < 1000; i++) {
            var id = gen.next();
            System.out.println(id);
            assertEquals(21, id.length());
        }
    }

    @Test
    void usesOnlyBase58Characters() {
        Set<Character> forbidden = Set.of('0', 'O', 'I', 'l');
        IdGenerator gen = new IdGenerator();
        for (int i = 0; i < 1000; i++) {
            String id = gen.next();
            for (char c : id.toCharArray()) {
                assertTrue(VALID_CHARS.contains(c), "invalid char '" + c + "' in " + id);
                assertFalse(forbidden.contains(c), "ambiguous char '" + c + "' in " + id);
            }
        }
    }

    @Test
    void usesOnlyUrlSafeCharacters() {
        IdGenerator gen = new IdGenerator();
        for (int i = 0; i < 1000; i++) {
            String id = gen.next();
            assertTrue(id.matches("^[a-zA-Z0-9]+$"), "non-alphanumeric chars in " + id);
        }
    }

    @Test
    void idHasCorrectSegmentStructure() {
        String id = new IdGenerator().next();
        String ts = id.substring(0, 8);
        String counter = id.substring(8, 14);
        String random = id.substring(14, 21);
        assertEquals(8, ts.length());
        assertEquals(6, counter.length());
        assertEquals(7, random.length());
        for (String part : new String[]{ts, counter, random}) {
            for (char c : part.toCharArray()) {
                assertTrue(VALID_CHARS.contains(c));
            }
        }
    }

    // -----------------------------------------------------------------------
    // Timestamp encoding
    // -----------------------------------------------------------------------

    @Test
    void timestampPrefixEncodesCurrentMillisecond() {
        long before = System.currentTimeMillis();
        String id = new IdGenerator().next();
        long after = System.currentTimeMillis();
        long decoded = decodeTimestamp(id.substring(0, 8));
        assertTrue(decoded >= before && decoded <= after,
                "decoded " + decoded + " not in [" + before + ", " + after + "]");
    }

    @Test
    void timestampPrefixIncreasesAcrossMillisecondBoundaries() throws Exception {
        IdGenerator gen = new IdGenerator();
        String idA = gen.next();
        Thread.sleep(30);
        String idB = gen.next();
        assertTrue(idB.substring(0, 8).compareTo(idA.substring(0, 8)) > 0);
    }

    @Test
    void timestampPrefixIsLexicographicallySortable() {
        IdGenerator gen = new IdGenerator();
        List<String> prefixes = new ArrayList<>();
        List<Long> decoded = new ArrayList<>();
        for (int round = 0; round < 20; round++) {
            String id = gen.next();
            prefixes.add(id.substring(0, 8));
            decoded.add(decodeTimestamp(id.substring(0, 8)));
            long start = System.currentTimeMillis();
            while (System.currentTimeMillis() == start) { /* spin */ }
        }
        for (int i = 1; i < prefixes.size(); i++) {
            if (decoded.get(i) > decoded.get(i - 1)) {
                assertTrue(prefixes.get(i).compareTo(prefixes.get(i - 1)) > 0,
                        "prefix order doesn't match numeric order at " + i);
            }
        }
    }

    @Test
    void timestampPrefixRoundTrips() {
        long ts = System.currentTimeMillis();
        String id = new IdGenerator().next();
        long decoded = decodeTimestamp(id.substring(0, 8));
        assertTrue(Math.abs(decoded - ts) < 100);
    }

    // -----------------------------------------------------------------------
    // Counter monotonicity
    // -----------------------------------------------------------------------

    @Test
    void burstOf50000IsStrictlyIncreasing() {
        IdGenerator gen = new IdGenerator();
        String prev = gen.next();
        for (int i = 1; i < 50_000; i++) {
            String curr = gen.next();
            assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
            prev = curr;
        }
    }

    @Test
    void counterPortionIncrementsWithinSameMillisecond() {
        IdGenerator gen = new IdGenerator();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(gen.next());
        }
        Map<String, List<String>> groups = new HashMap<>();
        for (String id : ids) {
            String ts = id.substring(0, 8);
            groups.computeIfAbsent(ts, k -> new ArrayList<>()).add(id);
        }
        List<String> largest = groups.values().stream()
                .max(Comparator.comparingInt(List::size))
                .orElseThrow();
        assertTrue(largest.size() > 1, "need multiple IDs in same ms for this test");
        for (int i = 1; i < largest.size(); i++) {
            assertTrue(
                    largest.get(i).substring(8, 14).compareTo(largest.get(i - 1).substring(8, 14)) > 0,
                    "counter not increasing at " + i);
        }
    }

    @Test
    void sortOrderMatchesGenerationOrder() {
        IdGenerator gen = new IdGenerator();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(gen.next());
        }
        List<String> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        assertEquals(ids, sorted);
    }

    @Test
    void counterIsRandomlySeededEachMillisecond() throws Exception {
        List<String> seeds = new ArrayList<>();
        for (int round = 0; round < 10; round++) {
            seeds.add(new IdGenerator().next().substring(8, 14));
            Thread.sleep(5);
        }
        long unique = seeds.stream().distinct().count();
        assertTrue(unique > 1, "counter seeds should vary across milliseconds");
    }

    // -----------------------------------------------------------------------
    // Counter carry
    // -----------------------------------------------------------------------

    @Test
    void maintainsMonotonicityWhenCounterTailWraps() {
        IdGenerator gen = new IdGenerator();
        String prev = gen.next();
        for (int i = 1; i < 200; i++) {
            String curr = gen.next();
            assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
            prev = curr;
        }
    }

    @Test
    void counterStringIncreasesAcrossCarry() {
        IdGenerator gen = new IdGenerator();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            ids.add(gen.next());
        }
        String firstTs = ids.getFirst().substring(0, 8);
        List<String> sameTs = ids.stream()
                .filter(id -> id.substring(0, 8).equals(firstTs))
                .toList();
        for (int i = 1; i < sameTs.size(); i++) {
            assertTrue(
                    sameTs.get(i).substring(8, 14).compareTo(sameTs.get(i - 1).substring(8, 14)) > 0);
        }
    }

    // -----------------------------------------------------------------------
    // Uniqueness
    // -----------------------------------------------------------------------

    @Test
    void noDuplicatesIn100k() {
        Set<String> ids = new HashSet<>();
        var idGenerator = new IdGenerator();
        for (int i = 0; i < 1_000_000; i++) {
            ids.add(idGenerator.next());
        }
        assertEquals(1_000_000, ids.size());
    }

    @Test
    void noDuplicatesIn100kAcrossMultipleGenerators() {
        IdGenerator gen1 = new IdGenerator();
        IdGenerator gen2 = new IdGenerator();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 50_000; i++) {
            ids.add(gen1.next());
            ids.add(gen2.next());
        }
        assertEquals(100_000, ids.size());
    }

    // -----------------------------------------------------------------------
    // Cross-millisecond sortability
    // -----------------------------------------------------------------------

    @Test
    void laterBatchSortsEntirelyAfterEarlierBatch() throws Exception {
        IdGenerator gen = new IdGenerator();
        List<String> batchA = new ArrayList<>();
        for (int i = 0; i < 50; i++) batchA.add(gen.next());
        Thread.sleep(30);
        List<String> batchB = new ArrayList<>();
        for (int i = 0; i < 50; i++) batchB.add(gen.next());
        Collections.sort(batchA);
        Collections.sort(batchB);
        assertTrue(batchA.getLast().compareTo(batchB.getFirst()) < 0);
    }

    // -----------------------------------------------------------------------
    // Clock regression (backward clock)
    // -----------------------------------------------------------------------

    @Test
    void monotonicityPreservedAcrossRapidGeneration() {
        IdGenerator gen = new IdGenerator();
        String prev = gen.next();
        for (int i = 1; i < 100_000; i++) {
            String curr = gen.next();
            assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
            prev = curr;
        }
    }

    // -----------------------------------------------------------------------
    // Random tail properties
    // -----------------------------------------------------------------------

    @Test
    void randomTailIsUniformlyDistributed() {
        IdGenerator gen = new IdGenerator();
        int n = 100_000;
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < n; i++) {
            String id = gen.next();
            for (int j = 14; j < 21; j++) {
                counts.merge(id.charAt(j), 1, Integer::sum);
            }
        }
        assertEquals(58, counts.size(), "all 58 Base58 chars should appear");
        double total = counts.values().stream().mapToInt(Integer::intValue).sum();
        double expected = total / 58;
        double chiSq = counts.values().stream()
                .mapToDouble(c -> Math.pow(c - expected, 2) / expected)
                .sum();
        assertTrue(chiSq < 120, "chi^2=" + String.format("%.1f", chiSq) + " suggests non-uniform");
    }

    @Test
    void randomTailsDistinctWithinSameMillisecond() {
        IdGenerator gen = new IdGenerator();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            ids.add(gen.next());
        }
        List<String> tails = ids.stream().map(id -> id.substring(14)).toList();
        assertEquals(tails.size(), new HashSet<>(tails).size());
    }

    @Test
    void noModuloBias() {
        IdGenerator gen = new IdGenerator();
        int n = 200_000;
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < n; i++) {
            String id = gen.next();
            for (int j = 14; j < 21; j++) {
                counts.merge(id.charAt(j), 1, Integer::sum);
            }
        }
        IntSummaryStatistics stats = counts.values().stream()
                .mapToInt(Integer::intValue)
                .summaryStatistics();
        double ratio = (double) stats.getMax() / stats.getMin();
        assertTrue(ratio < 1.05,
                "max/min ratio " + String.format("%.4f", ratio) + " suggests bias");
    }

    // -----------------------------------------------------------------------
    // Stress test
    // -----------------------------------------------------------------------

    @Test
    void stress2MillionIds() {
        IdGenerator gen = new IdGenerator();
        int n = 2_000_000;
        String prev = gen.next();
        int lengthBugs = 0, monoBugs = 0;
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < n; i++) {
            String id = gen.next();
            if (id.length() != 21) lengthBugs++;
            if (id.compareTo(prev) <= 0) monoBugs++;
            if (i < 500_000) seen.add(id);
            prev = id;
        }
        assertEquals(0, lengthBugs, "all IDs should be 21 chars");
        assertEquals(0, monoBugs, "all IDs should be strictly increasing");
        assertEquals(500_000 - 1, seen.size(), "unexpected duplicates in first 500k");
    }

    // -----------------------------------------------------------------------
    // Binary encoding (toBytes / fromBytes)
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("toBytes / fromBytes")
    class BinaryCodecTest {

        @Test
        void roundTrips() {
            IdGenerator gen = new IdGenerator();
            for (int i = 0; i < 10_000; i++) {
                String id = gen.next();
                byte[] bin = SparkId.toBytes(id);
                assertEquals(id, SparkId.fromBytes(bin).value());
            }
        }

        @Test
        void producesExactly16Bytes() {
            for (int i = 0; i < 100; i++) {
                assertEquals(16, SparkId.toBytes(new IdGenerator().next()).length);
            }
        }

        @Test
        void paddingBitsAlwaysZero() {
            for (int i = 0; i < 1000; i++) {
                byte[] bin = SparkId.toBytes(new IdGenerator().next());
                assertEquals(0, bin[15] & 0x03, "last 2 bits must be zero padding");
            }
        }

        @Test
        void sortOrderPreserved() {
            IdGenerator gen = new IdGenerator();
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                ids.add(gen.next());
            }
            for (int i = 1; i < ids.size(); i++) {
                byte[] binA = SparkId.toBytes(ids.get(i - 1));
                byte[] binB = SparkId.toBytes(ids.get(i));
                // Use unsigned comparison (Arrays.compare is signed, which breaks sort
                // order when byte values cross the 127/-128 boundary)
                int cmp = Arrays.compareUnsigned(binA, binB);
                assertTrue(cmp < 0, "binary sort mismatch at index " + i + ": " + cmp);
            }
        }

        @Test
        void sortOrderPreservedAcrossMsBoundaries() throws Exception {
            IdGenerator gen = new IdGenerator();
            List<String> batchA = new ArrayList<>();
            for (int i = 0; i < 50; i++) batchA.add(gen.next());
            Thread.sleep(30);
            List<String> batchB = new ArrayList<>();
            for (int i = 0; i < 50; i++) batchB.add(gen.next());
            Collections.sort(batchA);
            Collections.sort(batchB);
            byte[] maxA = SparkId.toBytes(batchA.getLast());
            byte[] minB = SparkId.toBytes(batchB.getFirst());
            assertTrue(Arrays.compareUnsigned(maxA, minB) < 0, "binary sort mismatch across ms");
        }

        @Test
        void all58CharsEncodeAndDecode() {
            for (int i = 0; i < 58; i++) {
                String id = ALPHABET.charAt(i) + "1".repeat(20);
                byte[] bin = SparkId.toBytes(id);
                assertEquals(id, SparkId.fromBytes(bin).value());
            }
        }

        @Test
        void deterministicSameInputSameBinary() {
            IdGenerator gen = new IdGenerator();
            String id = gen.next();
            assertArrayEquals(SparkId.toBytes(id), SparkId.toBytes(id));
        }

        @Test
        void fromBytesRoundTripsThroughSparkIdValue() {
            IdGenerator gen = new IdGenerator();
            for (int i = 0; i < 1000; i++) {
                SparkId id = SparkId.generate();
                SparkId restored = SparkId.fromBytes(id.toBytes());
                assertEquals(id, restored);
                assertEquals(id.value(), restored.value());
            }
        }
    }

    // -----------------------------------------------------------------------
    // toBytes validation
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("toBytes validation")
    class ToBytesValidationTest {

        @Test
        void throwsForWrongLength() {
            assertThrows(SparkIdFormatException.class, () -> SparkId.toBytes("abc"));
            assertThrows(SparkIdFormatException.class, () -> SparkId.toBytes("1".repeat(20)));
            assertThrows(SparkIdFormatException.class, () -> SparkId.toBytes("1".repeat(22)));
            assertThrows(SparkIdFormatException.class, () -> SparkId.toBytes(""));
        }

        @ParameterizedTest
        @ValueSource(strings = {"0", "O", "I", "l", "!", " ", "~", "{", "|", "€"})
        void throwsForInvalidCharacters(String prefix) {
            assertThrows(SparkIdFormatException.class,
                    () -> SparkId.toBytes(prefix + "1".repeat(20)));
        }
    }

    // -----------------------------------------------------------------------
    // fromBytes validation
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("fromBytes validation")
    class FromBytesValidationTest {

        @Test
        void throwsForWrongLength() {
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromBytes(new byte[15]));
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromBytes(new byte[17]));
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromBytes(new byte[0]));
        }

        @Test
        void throwsForOutOfRangeIndices() {
            byte[] bad = new byte[16];
            bad[0] = (byte) 0xFF;
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromBytes(bad));
        }

        @Test
        void throwsForNonZeroPadding() {
            String id = "1".repeat(21);
            byte[] bin = SparkId.toBytes(id);
            bin[15] |= 0x01;
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromBytes(bin));
        }
    }

    // -----------------------------------------------------------------------
    // Public API
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("Public API")
    class PublicApiTest {

        @Test
        void generateIdReturnsString() {
            assertEquals(21, SparkId.generateId().length());
        }

        @Test
        void generateReturnsSparkId() {
            SparkId id = SparkId.generate();
            assertNotNull(id);
            assertEquals(21, id.value().length());
        }

        @Test
        void generateAtReturnsCorrectTimestamp() {
            // Use a timestamp past any other static-API test to avoid clock regression
            long tsMs = 3_000_000_000_000L;
            IdGenerator gen = new IdGenerator();
            SparkId id = SparkId.fromString(gen.nextAt(tsMs));
            assertEquals(tsMs, id.timestampMs());
        }

        @Test
        void generateIdAtRoundTrips() {
            long tsMs = 3_000_000_000_000L;
            IdGenerator gen = new IdGenerator();
            String idStr = gen.nextAt(tsMs);
            Date decoded = SparkId.extractTimestamp(idStr);
            assertEquals(new Date(tsMs), decoded);
        }

        @Test
        void fromStringParsesGeneratedId() {
            String generated = SparkId.generateId();
            SparkId parsed = SparkId.fromString(generated);
            assertEquals(generated, parsed.value());
        }

        @Test
        void fromStringThrowsForInvalidInput() {
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromString("0" + "1".repeat(20)));
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromString("short"));
            assertThrows(SparkIdFormatException.class, () -> SparkId.fromString(""));
            assertThrows(NullPointerException.class, () -> SparkId.fromString(null));
        }

        @Test
        void sparkIdValueEquality() {
            SparkId a = SparkId.generate();
            SparkId b = SparkId.fromString(a.value());
            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
        }

        @Test
        void sparkIdCompareTo() {
            SparkId a = SparkId.generate();
            SparkId b = SparkId.generate();
            assertTrue(a.compareTo(b) < 0);
            assertTrue(b.compareTo(a) > 0);
            assertEquals(0, a.compareTo(a));
        }
    }

    // -----------------------------------------------------------------------
    // extractTimestamp
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("extractTimestamp")
    class ExtractTimestampTest {

        @Test
        void roundTripsWithin5ms() {
            long before = System.currentTimeMillis();
            String id = new IdGenerator().next();
            long after = System.currentTimeMillis();
            Date extracted = SparkId.extractTimestamp(id);
            var time = SparkId.extractTimestampMs(id);
            System.out.println(time);
            System.out.println(String.format("before:%d,id:%s,after:%d,extracted:%s", before, id, after, extracted));
            assertTrue(extracted.getTime() >= before - 5
                            && extracted.getTime() <= after + 5,
                    "extracted " + extracted.getTime() + " not in ["
                            + (before - 5) + ", " + (after + 5) + "]");
        }

        @Test
        void decodesKnownTimestamp() {
            long knownMs = 1700000000000L;
            // Build a valid ID with known timestamp prefix
            String encoded = encodeKnownTimestamp(knownMs);
            String id = encoded + "1".repeat(13);
            assertEquals(knownMs, SparkId.extractTimestamp(id).getTime());
        }

        @Test
        void throwsForWrongLength() {
            assertThrows(SparkIdFormatException.class, () -> SparkId.extractTimestamp("abc"));
            assertThrows(SparkIdFormatException.class, () -> SparkId.extractTimestamp("1".repeat(20)));
            assertThrows(SparkIdFormatException.class, () -> SparkId.extractTimestamp("1".repeat(22)));
        }

        @ParameterizedTest
        @ValueSource(strings = {"0", "O", "I", "l", "~", "{", "|", "€"})
        void throwsForInvalidCharacters(String prefix) {
            assertThrows(SparkIdFormatException.class,
                    () -> SparkId.extractTimestamp(prefix + "1".repeat(20)));
        }

        @Test
        void throwsForNonStringInput() {
            assertThrows(NullPointerException.class, () -> SparkId.extractTimestamp(null));
        }

        private String encodeKnownTimestamp(long ms) {
            char[] chars = new char[8];
            long t = ms;
            for (int i = 7; i >= 0; i--) {
                chars[i] = ALPHABET.charAt((int) (t % BASE));
                t /= BASE;
            }
            return new String(chars);
        }
    }

    // -----------------------------------------------------------------------
    // generateIdAt
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("generateIdAt")
    class GenerateIdAtTest {

        @Test
        void boundaryValuesEpochZero() {
            IdGenerator gen = new IdGenerator();
            String id = gen.nextAt(0);
            assertEquals(21, id.length());
            long ts = decodeTimestamp(id.substring(0, 8));
            assertEquals(0, ts);
        }

        @Test
        void boundaryValuesMaxTimestamp() {
            IdGenerator gen = new IdGenerator();
            String id = gen.nextAt(Constants.MAX_TIMESTAMP);
            assertEquals(21, id.length());
            long ts = decodeTimestamp(id.substring(0, 8));
            assertEquals(Constants.MAX_TIMESTAMP, ts);
        }

        @Test
        void producesValidBase58Ids() {
            IdGenerator gen = new IdGenerator();
            long ts = System.currentTimeMillis();
            for (int i = 0; i < 100; i++) {
                String id = gen.nextAt(ts);
                assertEquals(21, id.length());
                for (char c : id.toCharArray()) {
                    assertTrue(VALID_CHARS.contains(c), "invalid char '" + c + "' in " + id);
                }
            }
        }

        @Test
        void encodesProvidedTimestamp() {
            IdGenerator gen = new IdGenerator();
            long knownMs = 2100000000000L;
            String id = gen.nextAt(knownMs);
            assertEquals(knownMs, decodeTimestamp(id.substring(0, 8)));
        }

        @Test
        void monotonicityWithinSameMs() {
            IdGenerator gen = new IdGenerator();
            long ts = 2300000000000L;
            String prev = gen.nextAt(ts);
            for (int i = 1; i < 100; i++) {
                String curr = gen.nextAt(ts);
                assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
                prev = curr;
            }
        }

        @Test
        void monotonicityAcrossIncreasingTimestamps() {
            IdGenerator gen = new IdGenerator();
            long baseMs = 2400000000000L;
            String prev = gen.nextAt(baseMs);
            for (int i = 1; i < 50; i++) {
                String curr = gen.nextAt(baseMs + i * 10);
                assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
                prev = curr;
            }
        }

        @Test
        void clockRegressionStillIncreases() {
            IdGenerator gen = new IdGenerator();
            String idA = gen.nextAt(2600000000000L);
            String idB = gen.nextAt(2500000000000L);
            assertTrue(idB.compareTo(idA) > 0,
                    "expected " + idB + " > " + idA + " despite backward timestamp");
        }

        @Test
        void negativeTimestampTreatedAsClockRegression() {
            IdGenerator gen = new IdGenerator();
            String before = gen.nextAt(1_000_000);
            String result = gen.nextAt(-1);
            assertEquals(21, result.length());
            assertTrue(result.compareTo(before) > 0,
                    "monotonicity preserved despite negative timestamp");
        }

        @Test
        void throwsForTimestampOutOfRange() {
            IdGenerator gen = new IdGenerator();
            assertThrows(IllegalArgumentException.class,
                    () -> gen.nextAt(Constants.MAX_TIMESTAMP + 1));
        }

        @Test
        void throwsForNegativeTimestampOnFirstCall() {
            IdGenerator gen = new IdGenerator();
            assertThrows(IllegalArgumentException.class,
                    () -> gen.nextAt(-1));
        }

        @Test
        void interactionGenerateIdAtThenGenerateId() {
            IdGenerator gen = new IdGenerator();
            String idA = gen.nextAt(new Date().getTime());
            String idB = gen.next();
            assertTrue(idB.compareTo(idA) > 0,
                    "expected next() > nextAt()");
        }

        @Test
        void interactionGenerateIdThenGenerateIdAt() {
            IdGenerator gen = new IdGenerator();
            String idA = gen.next();
            String idB = gen.nextAt(System.currentTimeMillis());
            assertTrue(idB.compareTo(idA) > 0,
                    "expected nextAt() > next()");
        }

        @Test
        void staticGenerateIdAtThenGenerateId() {
            Date recent = new Date();
            String idA = SparkId.generateIdAt(recent);
            String idB = SparkId.generateId();
            assertTrue(idB.compareTo(idA) > 0,
                    "expected generateId() > generateIdAt()");
        }

        @Test
        void staticGenerateIdThenGenerateIdAt() {
            String idA = SparkId.generateId();
            String idB = SparkId.generateIdAt(new Date());
            assertTrue(idB.compareTo(idA) > 0,
                    "expected generateIdAt() > generateId()");
        }

        @Test
        void sparkIdGenerateAtReturnsCorrectTimestamp() {
            Date d = new Date(2700000000000L);
            SparkId id = SparkId.generateAt(d);
            assertEquals(d.getTime(), id.timestampMs());
        }

        @Test
        void sparkIdGenerateAtRejectsNull() {
            assertThrows(NullPointerException.class, () -> SparkId.generateAt(null));
        }
    }

    // -----------------------------------------------------------------------
    // Thread safety
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("Thread safety")
    class ThreadSafetyTest {

        @Test
        void concurrentGenerationProducesUniqueIds() throws Exception {
            int threads = 8;
            int idsPerThread = 10_000;
            ExecutorService executor = Executors.newFixedThreadPool(threads);
            List<Future<Set<String>>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    Set<String> ids = new HashSet<>();
                    for (int i = 0; i < idsPerThread; i++) {
                        ids.add(SparkId.generateId());
                    }
                    return ids;
                }));
            }
            Set<String> all = new HashSet<>();
            for (Future<Set<String>> future : futures) {
                all.addAll(future.get());
            }
            executor.shutdown();
            assertEquals(threads * idsPerThread, all.size(),
                    "duplicate IDs across threads");
        }

        @Test
        void concurrentGeneratorsDoNotInterfere() throws Exception {
            int threads = 100;
            int idsPerThread = 500_000;
            ExecutorService executor = Executors.newFixedThreadPool(threads);
            List<Future<Set<String>>> futures = new ArrayList<>();
            Set<String> ids = Collections.synchronizedSet(new HashSet<>());
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    IdGenerator gen = new IdGenerator();
//                    Set<String> ids = new HashSet<>();
                    for (int i = 0; i < idsPerThread; i++) {
                        ids.add(gen.next());
                    }
//                    assertEquals(idsPerThread, ids.size(),
//                            "duplicates within a single generator");
                    return ids;
                }));
            }
            for (Future<Set<String>> future : futures) {
                future.get();
            }
            assertEquals(idsPerThread * threads, ids.size(),
                    "duplicates within a single generator");
            executor.shutdown();
            System.out.println(ids.size());
            System.out.println("done");
        }
    }

    // -----------------------------------------------------------------------
    // SparkId value type
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("SparkId value type")
    class SparkIdValueTest {

        @Test
        void comparableAndHashable() {
            Set<SparkId> set = new HashSet<>();
            List<SparkId> list = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                SparkId id = SparkId.generate();
                set.add(id);
                list.add(id);
            }
            assertEquals(1000, set.size());
            List<SparkId> sorted = new ArrayList<>(list);
            Collections.sort(sorted);
            assertEquals(list, sorted);
        }

        @Test
        void timestampMsReturnsValidValue() {
            SparkId id = SparkId.generate();
            long ms = id.timestampMs();
            long now = System.currentTimeMillis();
            assertTrue(Math.abs(ms - now) < 5000,
                    "timestamp " + ms + " too far from " + now);
        }

        @Test
        void timestampReturnsDate() {
            SparkId id = SparkId.generate();
            Date ts = id.timestamp();
            assertNotNull(ts);
            assertTrue(ts.getTime() > 0);
        }

        @Test
        void toStringReturnsValue() {
            SparkId id = SparkId.generate();
            assertEquals(id.value(), id.toString());
        }
    }

    // -----------------------------------------------------------------------
    // Edge cases
    // -----------------------------------------------------------------------

    @Nested
    @DisplayName("Edge cases")
    class EdgeCaseTest {

        @Test
        void resetGeneratorProducesFreshSequence() {
            IdGenerator gen = new IdGenerator();
            String first = gen.next();
            // Advance the generator
            for (int i = 0; i < 100; i++) gen.next();
            gen.reset();
            String afterReset = gen.next();
            // After reset, timestamp should be near current time
            long ts = decodeTimestamp(afterReset.substring(0, 8));
            long now = System.currentTimeMillis();
            assertTrue(Math.abs(ts - now) < 1000,
                    "reset should produce current-timestamp ID");
        }

        @Test
        void consecutiveGenerateAtWithSameTimeIsMonotonic() {
            IdGenerator gen = new IdGenerator();
            long ts = System.currentTimeMillis();
            String prev = gen.nextAt(ts);
            for (int i = 0; i < 500; i++) {
                String curr = gen.nextAt(ts);
                assertTrue(curr.compareTo(prev) > 0, "not monotonic at " + i);
                prev = curr;
            }
        }

        @Test
        void maxTimestampEncodesCorrectly() {
            String id = new IdGenerator().nextAt(Constants.MAX_TIMESTAMP);
            assertEquals(Constants.MAX_TIMESTAMP, decodeTimestamp(id.substring(0, 8)));
            assertEquals(21, id.length());
        }
    }
}
