package impl;

import framework.project4.ErrorReporter;
import generated.Splc;
import generated.SplcBaseVisitor;
import impl.symbol.*;
import impl.type.*;
import java.util.List;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

// Project 3 name-resolution implementation, extended with Project 4 type checking.
public final class SemanticAnalyzer extends SplcBaseVisitor<Void> {
    private final GlobalScope globalScope = new GlobalScope();
    private Scope currentScope = globalScope;
    private final ErrorReporter reporter;
    private Type currentReturnType;
    private record ExpressionInfo(Type type, boolean variable) {}
    private static final ExpressionInfo ERROR = new ExpressionInfo(null, false);

    public SemanticAnalyzer(ErrorReporter reporter) { this.reporter = reporter; }
    public GlobalScope getGlobalScope() { return globalScope; }

    public void analyze(Splc.ProgramContext program) {
        // TODO: visit global definitions in source order.
        visit(program);
    }

    private Type resolveType(Splc.TypeContext ctx) {
        // Project 3: INT -> PrimitiveType.INT; STRUCT -> previously completed
        // canonical StructType from GlobalScope.
        if (ctx.INT() != null) {
            return PrimitiveType.INT;
        }
        Token name = ctx.Identifier().getSymbol();
        StructType type = globalScope.resolveStruct(name.getText());
        if (type == null) {
            reporter.undefinedStruct(name);
        }
        return type;
    }

    private Type resolveDeclaredType(Splc.VariableDeclContext ctx) {
        // Project 3: resolve the base type and wrap array dimensions right-to-left.
        Type type = resolveType(ctx.type());
        if (type == null) {
            return null;
        }
        List<Splc.ArrayDimensionContext> dimensions = ctx.arrayDimension();
        for (int i = dimensions.size() - 1; i >= 0; i--) {
            type = new ArrayType(type, Integer.parseInt(dimensions.get(i).Number().getText()));
        }
        return type;
    }

    private void enterScope() { currentScope = new Scope(currentScope); }
    private void exitScope() { currentScope = currentScope.getParent(); }

    @Override
    public Void visitStructDef(Splc.StructDefContext ctx) {
        // Project 3: build members in declaration order; register only a
        // complete, internally valid StructType.
        Token name = ctx.Identifier().getSymbol();
        if (globalScope.resolveStruct(name.getText()) != null) {
            reporter.redefinedStruct(name);
            return null;
        }
        StructType type = new StructType(name.getText());
        boolean valid = true;
        for (Splc.FieldDefContext field : ctx.fieldDef()) {
            Splc.VariableDeclContext declaration = field.variableDecl();
            Type fieldType = resolveDeclaredType(declaration);
            if (fieldType == null) {
                valid = false;
            } else if (!type.defineMember(new VariableSymbol(
                    declaration.Identifier().getText(), fieldType))) {
                reporter.duplicateMember(declaration.Identifier().getSymbol());
                valid = false;
            }
        }
        if (valid) {
            globalScope.defineStruct(type);
        }
        return null;
    }

    @Override
    public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        // Project 3: resolve the declared type and define the global variable.
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        Type type = resolveDeclaredType(declaration);
        if (type != null && !globalScope.define(new VariableSymbol(
                declaration.Identifier().getText(), type))) {
            reporter.redefinedSymbol(declaration.Identifier().getSymbol());
        }
        return null;
    }

    @Override
    public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        // Project 3: register the function before its body (direct recursion).
        // Use FunctionSymbol as the function scope; the outermost body shares it.
        Type returnType = resolveType(ctx.type());
        FunctionSymbol function = new FunctionSymbol(
                ctx.Identifier().getText(), returnType, globalScope);
        if (returnType != null && !globalScope.define(function)) {
            reporter.redefinedSymbol(ctx.Identifier().getSymbol());
        }
        Scope previousScope = currentScope;
        Type previousReturnType = currentReturnType;
        currentScope = function;
        currentReturnType = returnType;
        try {
            if (ctx.parameterList() != null) {
                for (Splc.ParameterContext parameter : ctx.parameterList().parameter()) {
                    Splc.VariableDeclContext declaration = parameter.variableDecl();
                    Type type = resolveDeclaredType(declaration);
                    if (type != null && !function.addParameter(new VariableSymbol(
                            declaration.Identifier().getText(), type))) {
                        reporter.redefinedSymbol(declaration.Identifier().getSymbol());
                    }
                }
            }
            for (Splc.StatementContext statement : ctx.block().statement()) {
                visit(statement);
            }
        } finally {
            currentScope = previousScope;
            currentReturnType = previousReturnType;
        }
        return null;
    }

    @Override
    public Void visitBlock(Splc.BlockContext ctx) {
        // Project 3: nested blocks create a child scope and restore it on exit.
        enterScope();
        try {
            for (Splc.StatementContext statement : ctx.statement()) {
                visit(statement);
            }
        } finally {
            exitScope();
        }
        return null;
    }

    @Override
    public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        // Project 3: define the variable before visiting its initializer.
        // Project 4: check initializer compatibility; array initialization is not supported.
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        Type type = resolveDeclaredType(declaration);
        if (type != null && !currentScope.define(new VariableSymbol(
                declaration.Identifier().getText(), type))) {
            reporter.redefinedSymbol(declaration.Identifier().getSymbol());
        }
        if (ctx.expression() != null) {
            ExpressionInfo initializer = checkExpression(ctx.expression());
            if (type instanceof ArrayType) {
                reporter.arrayInitializerNotSupported(declaration.Identifier().getSymbol());
            } else if (type != null && initializer.type() != null
                    && !sameType(type, initializer.type())) {
                reporter.typeMismatch(ctx.ASSIGN().getSymbol());
            }
        }
        return null;
    }

    @Override
    public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        // TODO: check the expression against the current function return type.
        ExpressionInfo expression = checkExpression(ctx.expression());
        if (currentReturnType != null && expression.type() != null
                && !sameType(currentReturnType, expression.type())) {
            reporter.typeMismatch(ctx.RETURN().getSymbol());
        }
        return null;
    }

    @Override
    public Void visitIfStatement(Splc.IfStatementContext ctx) {
        // TODO: check the condition type; visit both blocks.
        ExpressionInfo condition = checkExpression(ctx.expression());
        if (condition.type() != null && condition.type() != PrimitiveType.INT) {
            reporter.badConditionType(ctx.IF().getSymbol());
        }
        for (Splc.BlockContext block : ctx.block()) {
            visit(block);
        }
        return null;
    }

    @Override
    public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        // TODO: check the condition type; visit the loop block.
        ExpressionInfo condition = checkExpression(ctx.expression());
        if (condition.type() != null && condition.type() != PrimitiveType.INT) {
            reporter.badConditionType(ctx.WHILE().getSymbol());
        }
        visit(ctx.block());
        return null;
    }

    @Override
    public Void visitExpression(Splc.ExpressionContext ctx) {
        // TODO: retain Project 3 name resolution and add Project 4 type checking.
        // You may choose any suitable internal implementation.
        checkExpression(ctx);
        return null;
    }

    private boolean sameType(Type left, Type right) {
        if (left == null || right == null) {
            return false;
        }
        if (left == right) {
            return true;
        }
        if (left instanceof ArrayType a && right instanceof ArrayType b) {
            return a.getLength() == b.getLength() && sameType(a.getElementType(), b.getElementType());
        }
        return false;
    }

    private ExpressionInfo checkCall(Splc.ExpressionContext ctx, Symbol symbol) {
        FunctionSymbol function = null;
        if (symbol == null) {
            reporter.undeclaredIdentifier(ctx.Identifier().getSymbol());
        } else if (symbol instanceof FunctionSymbol f) {
            function = f;
        } else {
            reporter.notFunction(ctx.Identifier().getSymbol());
        }
        List<Splc.ExpressionContext> arguments = ctx.argumentList() == null
                ? List.of() : ctx.argumentList().expression();
        boolean countMatches = function != null && arguments.size() == function.getParameters().size();
        boolean valid = function != null && countMatches;
        if (function != null && !countMatches) {
            reporter.badArgumentCount(ctx.Identifier().getSymbol());
        }
        for (int i = 0; i < arguments.size(); i++) {
            ExpressionInfo argument = checkExpression(arguments.get(i));
            if (argument.type() == null) {
                valid = false;
            } else if (countMatches && !sameType(argument.type(), function.getParameters().get(i).getType())) {
                reporter.badArgumentType(arguments.get(i).getStart());
                valid = false;
            }
        }
        return valid ? new ExpressionInfo(function.getType(), false) : ERROR;
    }

    private ExpressionInfo checkExpression(Splc.ExpressionContext ctx) {
        if (ctx.Number() != null) {
            return new ExpressionInfo(PrimitiveType.INT, false);
        }
        if (ctx.Identifier() != null && ctx.DOT() == null) {
            Symbol symbol = currentScope.resolve(ctx.Identifier().getText());
            if (ctx.LPAREN() != null) {
                return checkCall(ctx, symbol);
            }
            if (symbol == null) {
                reporter.undeclaredIdentifier(ctx.Identifier().getSymbol());
            } else if (symbol instanceof VariableSymbol variable) {
                return new ExpressionInfo(variable.getType(), true);
            } else {
                reporter.notVariable(ctx.Identifier().getSymbol());
            }
            return ERROR;
        }
        if (ctx.LPAREN() != null) {
            return checkExpression(ctx.expression(0));
        }
        if (ctx.DOT() != null) {
            ExpressionInfo base = checkExpression(ctx.expression(0));
            if (base.type() == null) {
                return ERROR;
            }
            if (!(base.type() instanceof StructType structure)) {
                reporter.expectedStruct(ctx.DOT().getSymbol());
                return ERROR;
            }
            VariableSymbol member = structure.resolveMember(ctx.Identifier().getText());
            if (member == null) {
                reporter.unknownMember(ctx.Identifier().getSymbol());
                return ERROR;
            }
            return new ExpressionInfo(member.getType(), base.variable());
        }
        if (ctx.LBRACK() != null) {
            ExpressionInfo base = checkExpression(ctx.expression(0));
            ExpressionInfo index = checkExpression(ctx.expression(1));
            boolean valid = true;
            if (base.type() != null && !(base.type() instanceof ArrayType)) {
                reporter.expectedArray(ctx.LBRACK().getSymbol());
                valid = false;
            }
            if (index.type() != null && index.type() != PrimitiveType.INT) {
                reporter.badIndexType(ctx.LBRACK().getSymbol());
                valid = false;
            }
            if (!valid || base.type() == null || index.type() == null) {
                return ERROR;
            }
            return new ExpressionInfo(((ArrayType) base.type()).getElementType(), base.variable());
        }
        if (ctx.expression().size() == 1) {
            ExpressionInfo operand = checkExpression(ctx.expression(0));
            if (operand.type() == null) {
                return ERROR;
            }
            if (operand.type() != PrimitiveType.INT) {
                reporter.badUnaryOperand(ctx.getStart());
                return ERROR;
            }
            return new ExpressionInfo(PrimitiveType.INT, false);
        }
        ExpressionInfo left = checkExpression(ctx.expression(0));
        ExpressionInfo right = checkExpression(ctx.expression(1));
        if (ctx.ASSIGN() != null) {
            if (left.type() == null) {
                return ERROR;
            }
            if (!left.variable() || left.type() instanceof ArrayType) {
                reporter.invalidAssignmentTarget(ctx.ASSIGN().getSymbol());
                return ERROR;
            }
            if (right.type() == null) {
                return ERROR;
            }
            if (!sameType(left.type(), right.type())) {
                reporter.typeMismatch(ctx.ASSIGN().getSymbol());
                return ERROR;
            }
            return new ExpressionInfo(left.type(), false);
        }
        if ((left.type() != null && left.type() != PrimitiveType.INT)
                || (right.type() != null && right.type() != PrimitiveType.INT)) {
            reporter.badBinaryOperand(((TerminalNode) ctx.getChild(1)).getSymbol());
            return ERROR;
        }
        if (left.type() == null || right.type() == null) {
            return ERROR;
        }
        return new ExpressionInfo(PrimitiveType.INT, false);
    }
}
