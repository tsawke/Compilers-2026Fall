package impl;
import framework.project3.ErrorReporter;
import generated.Splc;
import generated.SplcBaseVisitor;
import impl.symbol.*;
import impl.type.*;
import org.antlr.v4.runtime.Token;
import java.util.List;

// Student's main semantic-analysis implementation.
public final class NameResolver extends SplcBaseVisitor<Void> {
    private final GlobalScope globalScope = new GlobalScope();
    private Scope currentScope = globalScope;
    private final ErrorReporter reporter;
    public NameResolver(ErrorReporter reporter) { this.reporter = reporter; }
    public GlobalScope getGlobalScope() { return globalScope; }

    public void analyze(Splc.ProgramContext program) {
        visit(program);
    }
    private Type resolveType(Splc.TypeContext ctx) {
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
        Type type = resolveType(ctx.type());
        if (type == null) {
            return null;
        }
        List<Splc.ArrayDimensionContext> dimensions = ctx.arrayDimension();
        for (int i = dimensions.size() - 1; i >= 0; i--) {
            int length = Integer.parseInt(dimensions.get(i).Number().getText());
            type = new ArrayType(type, length);
        }
        return type;
    }
    private void enterScope() { currentScope = new Scope(currentScope); }
    private void exitScope() { currentScope = currentScope.getParent(); }

    @Override public Void visitStructDef(Splc.StructDefContext ctx) {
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
    @Override public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        Type type = resolveDeclaredType(declaration);
        if (type != null && !globalScope.define(new VariableSymbol(
                declaration.Identifier().getText(), type))) {
            reporter.redefinedSymbol(declaration.Identifier().getSymbol());
        }
        return null;
    }
    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        Type returnType = resolveType(ctx.type());
        FunctionSymbol function = new FunctionSymbol(
                ctx.Identifier().getText(), returnType, globalScope);
        if (returnType != null && !globalScope.define(function)) {
            reporter.redefinedSymbol(ctx.Identifier().getSymbol());
        }
        Scope previous = currentScope;
        currentScope = function;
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
            currentScope = previous;
        }
        return null;
    }
    @Override public Void visitBlock(Splc.BlockContext ctx) {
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
    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        Type type = resolveDeclaredType(declaration);
        if (type != null && !currentScope.define(new VariableSymbol(
                declaration.Identifier().getText(), type))) {
            reporter.redefinedSymbol(declaration.Identifier().getSymbol());
        }
        if (ctx.expression() != null) {
            visit(ctx.expression());
        }
        return null;
    }
    @Override public Void visitExpression(Splc.ExpressionContext ctx) {
        if (ctx.Identifier() != null && ctx.DOT() == null
                && currentScope.resolve(ctx.Identifier().getText()) == null) {
            reporter.undeclaredIdentifier(ctx.Identifier().getSymbol());
        }
        return visitChildren(ctx);
    }
}
