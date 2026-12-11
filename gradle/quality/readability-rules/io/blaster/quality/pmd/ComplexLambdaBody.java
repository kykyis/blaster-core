package io.blaster.quality.pmd;

import net.sourceforge.pmd.lang.ast.Node;
import net.sourceforge.pmd.lang.java.ast.ASTBlock;
import net.sourceforge.pmd.lang.java.ast.ASTDoStatement;
import net.sourceforge.pmd.lang.java.ast.ASTForStatement;
import net.sourceforge.pmd.lang.java.ast.ASTForeachStatement;
import net.sourceforge.pmd.lang.java.ast.ASTIfStatement;
import net.sourceforge.pmd.lang.java.ast.ASTLambdaExpression;
import net.sourceforge.pmd.lang.java.ast.ASTSwitchExpression;
import net.sourceforge.pmd.lang.java.ast.ASTSwitchStatement;
import net.sourceforge.pmd.lang.java.ast.ASTSynchronizedStatement;
import net.sourceforge.pmd.lang.java.ast.ASTTryStatement;
import net.sourceforge.pmd.lang.java.ast.ASTTypeDeclaration;
import net.sourceforge.pmd.lang.java.ast.ASTWhileStatement;
import net.sourceforge.pmd.lang.java.rule.AbstractJavaRule;
import net.sourceforge.pmd.lang.rule.RuleTargetSelector;

public final class ComplexLambdaBody extends AbstractJavaRule {
    private static final int STATEMENT_LIMIT = 5;

    @Override
    protected RuleTargetSelector buildTargetSelector() {
        return RuleTargetSelector.forTypes(ASTLambdaExpression.class);
    }

    @Override
    public Object visit(ASTLambdaExpression lambda, Object data) {
        ASTBlock body = lambda.getBlockBody();
        if (body != null && (body.size() > STATEMENT_LIMIT || countControls(body, 2) >= 2)) {
            asCtx(data).addViolation(lambda);
        }
        return data;
    }

    private static int countControls(Node node, int limit) {
        int count = isControl(node) ? 1 : 0;
        for (int i = 0; i < node.getNumChildren() && count < limit; i++) {
            Node child = node.getChild(i);
            if (!(child instanceof ASTLambdaExpression || child instanceof ASTTypeDeclaration)) {
                count += countControls(child, limit - count);
            }
        }
        return count;
    }

    private static boolean isControl(Node node) {
        return node instanceof ASTIfStatement || node instanceof ASTForStatement
                || node instanceof ASTForeachStatement || node instanceof ASTWhileStatement
                || node instanceof ASTDoStatement || node instanceof ASTTryStatement
                || node instanceof ASTSwitchStatement || node instanceof ASTSwitchExpression
                || node instanceof ASTSynchronizedStatement;
    }
}
