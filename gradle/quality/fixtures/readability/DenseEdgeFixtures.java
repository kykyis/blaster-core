class DenseEdgeFixtures {
    DenseEdgeFixtures() {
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

    void annotatedDeclarations() {
        @SuppressWarnings("unused")
        int a = 1;
        @SuppressWarnings("unused")
        int b = 2;
        @SuppressWarnings("unused")
        int c = 3;
        @SuppressWarnings("unused")
        int d = 4;
        @SuppressWarnings("unused")
        int e = 5;
        @SuppressWarnings("unused")
        int f = 6;
        @SuppressWarnings("unused")
        int g = 7;
        @SuppressWarnings("unused")
        int h = 8;
        @SuppressWarnings("unused")
        int i = 9;
    }

    void textBlockIsOneStatement() {
        String text = """
                first line
                second line
                third line
                """;
        int a = 1;
        int b = 2;
        int c = 3;
        int d = 4;
        int e = 5;
        int f = 6;
        int g = 7;
        int h = 8;
    }

    void multilineCallExactlyEight() {
        consume(java.util.List.of(
                "one",
                "two"));
        consume("a");
        consume("b");
        consume("c");
        consume("d");
        consume("e");
        consume("f");
        consume("g");
    }

    private void consume(Object value) {
    }
}
