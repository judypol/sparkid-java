# sparkid-java

Fast, time-sortable, 21-char Base58 unique ID generator.

## Build & Test

```sh
# compile
mvn compile

# run all tests (~6s, includes 2M+ ID stress tests)
mvn test

# run a single test class or nested group
mvn test -Dtest="SparkIdTest"
mvn test -Dtest="SparkIdTest$BinaryCodecTest"
mvn test -Dtest="SparkIdTest$ThreadSafetyTest"

# skip expensive tests during development
mvn test -DexcludedGroups="stress"
# (no JUnit tag groups configured yet - stress tests are in stress2MillionIds)
mvn test -Dtest="SparkIdTest" -DfailIfNoTests=false

# package into jar (no shading, no dependencies)
mvn package
```

**Only dependency**: JUnit Jupiter 5.11.4 (test scope). Zero runtime dependencies.

## Project Structure

```
pom.xml                    # Maven build, Java 21, jar packaging
src/main/java/sparkid/
  Constants.java           # Algorithm constants (alphabet, ID layout, batch size)
  IdGenerator.java         # Stateful, non-thread-safe generator (port of JS src)
  SparkId.java             # Primary value type + static thread-safe API
  SparkIdFormatException.java  # extends IllegalArgumentException
src/test/java/sparkid/
  SparkIdTest.java         # 951 lines, comprehensive suite
```

Package is flat (`sparkid`). No sub-packages, no modules.

## Architecture

**Two API layers:**

1. **Static methods on `SparkId`** (thread-safe via `ThreadLocal<IdGenerator>`):
   - `SparkId.generate()` → `SparkId`
   - `SparkId.generateId()` → `String` (JS/Python-compatible convenience API)
   - `SparkId.generateAt(Date)`, `SparkId.generateIdAt(Date)`
   - `SparkId.fromString(String)`, `SparkId.fromBytes(byte[])`
   - `SparkId.extractTimestamp(String)`, `SparkId.extractTimestampMs(String)`
   - `SparkId.toBytes(String)`

2. **`IdGenerator` instances** (non-thread-safe, stateful):
   - `new IdGenerator().next()` / `nextAt(long)`
   - Preserves internal state (timestamp cache, counter, random buffer)
   - `reset()` for testing

**ID layout**: `[8-char timestamp][6-char counter][7-char random]` = 21 chars
- Base58 alphabet: `123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz` (no 0/O/I/l)
- Binary encoding: 21 chars → 16 bytes (4 indices per 3 bytes, MSB-first)
- Max timestamp: `58^8 - 1 = 128_063_081_718_015`
- Random batch size: 16384 bytes (`SecureRandom`)
- No modulo bias: random bytes masked to 6 bits, values ≥ 58 rejected

## Key Conventions

- **Immutability**: `SparkId` is a `final` value type with `Comparable<SparkId>`
- **Exceptions**: `SparkIdFormatException` extends `IllegalArgumentException` (unchecked)
- **Null validation**: `Objects.requireNonNull()` with explicit message
- **No `as any` suppression pattern** (Java, not applicable)
- **No logging, no configuration, no reflection**

## Testing Patterns

Test class uses `@Nested` + `@DisplayName` for organization. Helper methods at top level:
```java
static long decodeTimestamp(String encoded) {
    long val = 0;
    for (int i = 0; i < 8; i++) {
        val = val * BASE + ALPHABET.indexOf(encoded.charAt(i));
    }
    return val;
}
```

Key test areas: format validation, timestamp encoding, counter monotonicity, uniqueness (up to 1M), binary round-trip, thread safety (8 threads × 10K IDs), stress (2M consecutive), random distribution (chi-squared).

**Watch out for**: `stress2MillionIds` test is expensive (runs every `mvn test`). `concurrentGeneratorsDoNotInterfere` spawns 100 threads × 500K IDs (50M total). These are not optional.

## Edge Cases Covered

- Clock regression (backward timestamp) → counter increment, still monotonic
- Counter carry → propagates through head chars, bumps timestamp +1ms on full overflow
- Negative timestamp on first call → throws `IllegalArgumentException`
- Binary padding bits must be zero (last 2 bits of byte 15)
- `Date` with NaN getTime() → throws `IllegalArgumentException`
- Max timestamp boundary → encodes correctly, no overflow

## What's NOT Present

- No `.gitignore`, no README, no CI/CD config
- No shading/assembly plugin (published as plain jar)
- No `module-info.java`
- No license file
- No JUnit tags or test groups for filtering expensive tests
