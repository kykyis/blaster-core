import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/** Emits source spans and line-independent identities for Java declaration/expression anchors. */
public final class DiagnosticIdentity {
    private static final String HEADER =
            "path\tstartLine\tstartColumn\tendLine\tendColumn\towner\tsignature\tkind";

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: java DiagnosticIdentity.java <utf8-path-list>");
        }
        List<Path> paths = readPaths(Path.of(args[0]));
        System.out.println(HEADER);
        if (!paths.isEmpty()) {
            analyze(paths);
        }
    }

    private static List<Path> readPaths(Path listFile) throws IOException {
        return Files.readAllLines(listFile, StandardCharsets.UTF_8).stream().map(Path::of).toList();
    }

    private static void analyze(List<Path> paths) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("A full JDK is required");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Map<URI, String> displayPaths = new HashMap<>();
        for (Path path : paths) {
            displayPaths.put(path.toAbsolutePath().normalize().toUri(), path.toString());
        }
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT,
                StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> files = manager.getJavaFileObjectsFromPaths(paths);
            JavacTask task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none", "-source", "25"), null, files);
            Iterable<? extends CompilationUnitTree> units = task.parse();
            long errors = diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).count();
            if (errors > 0) {
                throw new IllegalStateException("JDK parser reported " + errors + " parse error(s)");
            }

            SourcePositions positions = Trees.instance(task).getSourcePositions();
            for (CompilationUnitTree unit : units) {
                String path = displayPaths.get(unit.getSourceFile().toUri());
                new AnchorScanner(unit, positions, path).scan(unit, null);
            }
        }
    }

    private static final class AnchorScanner extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final SourcePositions positions;
        private final String path;
        private final Deque<String> owners = new ArrayDeque<>();
        private final Deque<String> declarations = new ArrayDeque<>();

        AnchorScanner(CompilationUnitTree unit, SourcePositions positions, String path) {
            this.unit = unit;
            this.positions = positions;
            this.path = path;
            String packageName = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
            owners.push(packageName);
        }

        @Override
        public Void visitClass(ClassTree node, Void unused) {
            String name = node.getSimpleName().toString();
            if (name.isEmpty()) {
                name = "<anonymous>#" + digest(node);
            } else if (!declarations.isEmpty()) {
                name = "<local:" + declarations.peek() + ">." + name;
            }
            String parent = owners.peek();
            String owner = parent.isEmpty() ? name : parent + "." + name;
            owners.push(owner);
            emit(node, owner, "type:" + node.getKind().name().toLowerCase(Locale.ROOT), "type");
            try {
                return super.visitClass(node, unused);
            } finally {
                owners.pop();
            }
        }

        @Override
        public Void visitMethod(MethodTree node, Void unused) {
            boolean constructor = node.getReturnType() == null;
            String name = constructor ? "<init>" : node.getName().toString();
            String params = node.getParameters().stream().map(this::parameterType)
                    .collect(Collectors.joining(","));
            String signature = name + "(" + params + ")";
            String kind = constructor ? "constructor" : "method";
            emit(node, owners.peek(), signature, kind);
            declarations.push(signature);
            try {
                return super.visitMethod(node, unused);
            } finally {
                declarations.pop();
            }
        }

        @Override
        public Void visitBlock(BlockTree node, Void unused) {
            String context = declarations.isEmpty() ? "<type-init>" : declarations.peek();
            emit(node, owners.peek(), context + "/block#" + digest(node), "block");
            return super.visitBlock(node, unused);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
            String context = declarations.isEmpty() ? "<field-init>" : declarations.peek();
            String params = node.getParameters().stream().map(this::parameterType)
                    .collect(Collectors.joining(","));
            emit(node, owners.peek(), context + "/lambda(" + params + ")#" + digest(node), "lambda");
            return super.visitLambdaExpression(node, unused);
        }

        private String parameterType(VariableTree parameter) {
            var type = parameter.getType();
            return type == null ? "<inferred>" : type.toString().replaceAll("\\s+", "");
        }

        private void emit(Tree tree, String owner, String signature, String kind) {
            long start = positions.getStartPosition(unit, tree);
            long end = positions.getEndPosition(unit, tree);
            var lines = unit.getLineMap();
            if (start >= 0 && end > start) {
                System.out.printf(Locale.ROOT, "%s\t%d\t%d\t%d\t%d\t%s\t%s\t%s%n",
                        path, lines.getLineNumber(start), lines.getColumnNumber(start),
                        lines.getLineNumber(end), lines.getColumnNumber(end), owner, signature, kind);
            }
        }

        private String digest(Tree tree) {
            try {
                byte[] bytes = MessageDigest.getInstance("SHA-256")
                        .digest(tree.toString().getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(bytes);
            } catch (NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }
}
