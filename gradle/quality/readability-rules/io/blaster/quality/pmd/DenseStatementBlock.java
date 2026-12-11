package io.blaster.quality.pmd;

import java.util.List;

import net.sourceforge.pmd.lang.java.ast.ASTBlock;
import net.sourceforge.pmd.lang.java.ast.ASTCompilationUnit;
import net.sourceforge.pmd.lang.java.ast.ASTStatement;
import net.sourceforge.pmd.lang.java.ast.JavaComment;
import net.sourceforge.pmd.lang.java.rule.AbstractJavaRule;
import net.sourceforge.pmd.lang.rule.RuleTargetSelector;

public final class DenseStatementBlock extends AbstractJavaRule {
    private static final int LIMIT = 8;

    @Override
    protected RuleTargetSelector buildTargetSelector() {
        return RuleTargetSelector.forTypes(ASTBlock.class);
    }

    @Override
    public Object visit(ASTBlock block, Object data) {
        if (hasDenseRun(block)) {
            asCtx(data).addViolation(block);
        }
        return data;
    }

    private static boolean hasDenseRun(ASTBlock block) {
        List<ASTStatement> statements = block.toList();
        if (statements.size() <= LIMIT) {
            return false;
        }
        ASTCompilationUnit root = (ASTCompilationUnit) block.getRoot();
        String[] lines = block.getTextDocument().getText().toString().split("\r\n|[\r\n]", -1);
        List<JavaComment> comments = root.getComments();
        int run = 1;
        for (int i = 1; i < statements.size(); i++) {
            ASTStatement previous = statements.get(i - 1);
            ASTStatement current = statements.get(i);
            if (hasBlankLine(previous.getEndLine(), current.getBeginLine(), lines, comments)) {
                run = 1;
            } else {
                run++;
                if (run > LIMIT) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasBlankLine(int previousEnd, int currentStart, String[] lines,
            List<JavaComment> comments) {
        for (int line = previousEnd + 1; line < currentStart; line++) {
            if (line > lines.length || !lines[line - 1].isBlank()) {
                continue;
            }
            boolean insideComment = false;
            for (JavaComment comment : comments) {
                var location = comment.getReportLocation();
                if (location.getStartLine() <= line && line <= location.getEndLine()) {
                    insideComment = true;
                    break;
                }
            }
            if (!insideComment) {
                return true;
            }
        }
        return false;
    }
}
