import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import java.util.ArrayList;
import java.util.List;

/** Compile and execute using only the same candidate Common and MVC library JARs. */
public final class UnifiedExceptionClient {
    public static void main(String[] ignored) {
        Throwable cause = new IllegalArgumentException("client cause");
        Object[] arguments = {"original"};
        ReturnCode conflict = CommonReturnCode.CONFLICT;
        ApiResponse<Void> empty = ApiResponse.ok();
        ApiResponse<String> success = ApiResponse.success("done");
        ApiResponse<String> rejected = ApiResponse.failure(conflict);
        ApiResponse<String> invalid = ApiResponse.failure(CommonReturnCode.INVALID_ARGUMENT, "Invalid",
                List.of(new ApiError.FieldViolation("name", "required")));
        if (empty.code() != 10000 || success.code() != 10000 || invalid.code() != 10003
                || !empty.success() || empty.data() != null || !"done".equals(success.data())
                || rejected.success() || rejected.error().code() != conflict.code()
                || invalid.error().violations().size() != 1) {
            throw new IllegalStateException("Response factory contract failed");
        }
        SummerException literal = SummerException.withMessage(conflict,
                "literal {0}", cause, arguments);
        arguments[0] = "mutated";
        Object[] returned = literal.messageArguments();
        returned[0] = "mutated again";
        List<SummerException.Violation> violations = new ArrayList<>();
        violations.add(new SummerException.Violation("name", "is required"));
        FieldValidationException field = new FieldValidationException(CommonReturnCode.INVALID_ARGUMENT,
                violations, "field failure", cause);
        violations.clear();
        int code = literal.returnCode().code();
        if (code != 30001 || !"SUMMER_CONFLICT".equals(conflict.messageKey())
                || literal.returnCode() != conflict || field.returnCode() != CommonReturnCode.INVALID_ARGUMENT
                || !"literal {0}".equals(literal.getMessage()) || literal.getCause() != cause
                || !"original".equals(literal.messageArguments()[0])
                || !"".equals(SummerException.withMessage(CommonReturnCode.CONFLICT, "").explicitMessage())
                || SummerException.withMessage(CommonReturnCode.CONFLICT, null).explicitMessage() != null
                || field.getCause() != cause || field.violations().size() != 1
                || !(field instanceof SummerException)) {
            throw new IllegalStateException("Candidate unified exception client contract failed");
        }
    }
}
