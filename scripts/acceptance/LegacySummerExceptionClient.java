import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import java.util.List;

/** Recompile the three existing constructor calls against the Common JAR that provides ReturnCode. */
public final class LegacySummerExceptionClient {
    public static void main(String[] ignored) {
        Throwable cause = new IllegalArgumentException("client cause");
        SummerException arguments = new SummerException(CommonReturnCode.CONFLICT, new Object[]{"client argument"});
        SummerException caused = new SummerException(CommonReturnCode.CONFLICT, cause, new Object[]{"client argument"});
        SummerException fields = new SummerException(CommonReturnCode.INVALID_ARGUMENT,
                List.of(new SummerException.Violation("name", "is required")));
        if (arguments.returnCode() != CommonReturnCode.CONFLICT
                || !"client argument".equals(arguments.messageArguments()[0])
                || caused.getCause() != cause || fields.violations().size() != 1) {
            throw new IllegalStateException("Legacy Common constructor contract failed");
        }
    }
}
