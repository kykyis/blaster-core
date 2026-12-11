import java.util.List;
import java.util.function.IntUnaryOperator;

final class LambdaFixture {
    IntUnaryOperator shortMapper = value -> value + 1;
    IntUnaryOperator methodReference = Math::abs;
    IntUnaryOperator fiveStatements = value -> {
        value++;
        value++;
        value++;
        value++;
        return value;
    };
    IntUnaryOperator sixStatements = value -> {
        value++;
        value++;
        value++;
        value++;
        value++;
        return value;
    };
    IntUnaryOperator nestedSimple = value -> {
        return List.of(value).stream().map(item -> item + 1).findFirst().orElse(0);
    };
    IntUnaryOperator nestedComplex = value -> {
        return List.of(value).stream().map(child -> {
            if (child > 0) {
                return child;
            }
            if (child < -10) {
                return 0;
            }

            return -child;
        }).findFirst().orElse(0);
    };
    IntUnaryOperator singleControl = value -> {
        if (value > 0) {
            value++;
        }
        return value;
    };
    IntUnaryOperator twoControls = value -> {
        if (value > 0) {
            value++;
        }
        if (value < 3) {
            value++;
        }

        return value;
    };
}
