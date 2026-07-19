package sparkid;

/** Thrown when a SparkId string or binary representation is malformed. */
public class SparkIdFormatException extends IllegalArgumentException {
    public SparkIdFormatException(String message) {
        super(message);
    }
}
