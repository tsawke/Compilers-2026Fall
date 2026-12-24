import framework.project2.ConstExprResult;
import generated.SplcBaseVisitor;
import generated.SplcParser;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ConstExprVisitor extends SplcBaseVisitor<Integer> {

    private final List<ConstExprResult> results = new ArrayList<>();

    public final List<ConstExprResult> getResults() {
        return Collections.unmodifiableList(results);
    }

    protected final void addResult(String expression, int value) {
        results.add(new ConstExprResult(expression, value));
    }

    @Override
    public Integer visitLocalVarDef(SplcParser.LocalVarDefContext ctx) {
        SplcParser.ExpressionContext initializer = ctx.expression();
        if (initializer != null) {
            Integer value = visit(initializer);
            if (value != null) {
                addResult(initializer.getText(), value);
            }
        }
        return null;
    }

    @Override
    public Integer visitExpression(SplcParser.ExpressionContext ctx) {
        if (ctx.getChildCount() == 1 && ctx.Number() != null) {
            return Integer.parseInt(ctx.Number().getText());
        }

        List<SplcParser.ExpressionContext> operands = ctx.expression();
        if (operands.size() == 1) {
            if (ctx.getChildCount() == 3 && ctx.LPAREN() != null) {
                return visit(operands.get(0));
            }
            if (ctx.getChildCount() == 2 && (ctx.PLUS() != null || ctx.MINUS() != null)) {
                Integer value = visit(operands.get(0));
                return value == null ? null : (ctx.MINUS() != null ? -value : value);
            }
            return null;
        }

        if (operands.size() != 2 || ctx.getChildCount() != 3
                || !(ctx.getChild(1) instanceof TerminalNode)) {
            return null;
        }

        int operator = ((TerminalNode) ctx.getChild(1)).getSymbol().getType();
        // Other binary operators are outside the project's constexpr definition.
        if (operator != SplcParser.PLUS && operator != SplcParser.MINUS
                && operator != SplcParser.STAR && operator != SplcParser.DIV
                && operator != SplcParser.MOD) {
            return null;
        }

        Integer left = visit(operands.get(0));
        Integer right = visit(operands.get(1));
        if (left == null || right == null) {
            return null;
        }

        switch (operator) {
            case SplcParser.PLUS:
                return left + right;
            case SplcParser.MINUS:
                return left - right;
            case SplcParser.STAR:
                return left * right;
            case SplcParser.DIV:
                return left / right;
            case SplcParser.MOD:
                return left % right;
            default:
                return null;
        }
    }
}
