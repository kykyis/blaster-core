import java.util.List;

class DenseFixtures {
    void eight() {
        int a = 1;
        int b = 2;
        int c = 3;
        int d = 4;
        int e = 5;
        int f = 6;
        int g = 7;
        int h = 8;
    }

    void nine() {
        int a = 1;
        int b = 2;
        int c = 3;
        int d = 4;
        int e = 5;
        int f = 6;
        int g = 7;
        int h = 8;
        int i = 9;
    }

    void blankBreaks() {
        int a = 1;
        int b = 2;
        int c = 3;
        int d = 4;
        int e = 5;

        int f = 6;
        int g = 7;
        int h = 8;
        int i = 9;
    }

    void commentDoesNotBreak() {
        int a = 1;
        int b = 2;
        int c = 3;
        int d = 4;
        // comment-only line must not break the run
        int e = 5;
        int f = 6;
        int g = 7;
        int h = 8;
        int i = 9;
    }

    void multilineCallIsOne() {
        consume(List.of(
                "one",
                "two"));
        consume("a");
        consume("b");
        consume("c");
        consume("d");
        consume("e");
        consume("f");
        consume("g");
        consume("h");
    }

    void nestedBlocksAreIndependent() {
        if (true) {
            int a = 1;
            int b = 2;
            int c = 3;
            int d = 4;
            int e = 5;
                int f = 6;
            int g = 7;
            int h = 8;
            int i = 9;
        }
    }

    private void consume(Object value) {
    }
}
