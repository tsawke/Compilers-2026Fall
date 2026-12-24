package impl;
import generated.Splc;
import generated.SplcBaseVisitor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** Student-controlled implementation. The Visitor and StringBuilder are optional. */
public class IRGenerator extends SplcBaseVisitor<Void> {
    // OPTIONAL: you may remove, replace, or split this buffer.
    private final StringBuilder ir = new StringBuilder();
    // Deferred stack allocations for the function entry block.
    private final StringBuilder allocations = new StringBuilder();

    // LLVM type spelling and aggregate metadata for indexing.
    private record Type(String llvm, Type element, Map<String, Field> fields) {}
    // Field type and zero-based position in declaration order.
    private record Field(Type type, int index) {}
    // Typed storage location used for loads, stores, and indexing.
    private record Address(Type type, String pointer) {}
    // Typed operand produced by an expression.
    private record Value(Type type, String operand) {
        // Format a typed LLVM operand, such as i32 %v0.
        String typed() { return type.llvm() + " " + operand; }
    }
    // LLVM symbol, return type, and ordered source parameter types.
    private record Function(String name, Type result, List<Type> parameters) {}

    private static final Type INT = new Type("i32", null, Map.of());
    private final Map<String, Type> structs = new HashMap<>();
    private final Map<String, Function> functions = new HashMap<>();
    // Lexical scope stack with the innermost scope on top.
    private final Deque<Map<String, Address>> scopes = new ArrayDeque<>();
    // Function-local counters for temporary values and block labels.
    private int nextValue;
    private int nextLabel;
    // Active block and terminator state for branch emission.
    private String currentBlock;
    private boolean terminated;

    // Append one line to the module text.
    protected void emit(String line) { ir.append(line).append('\n'); }

    /** The ONLY required interface for the fixed framework. */
    // Translate a parsed SPL program into a complete LLVM module.
    public String generate(Splc.ProgramContext tree) {
        // Reset module state and create the global scope.
        ir.setLength(0);
        structs.clear();
        functions.clear();
        scopes.clear();
        scopes.push(new HashMap<>());
        visit(tree);
        return ir.toString();
    }
    // Emit runtime declarations, global definitions, and function bodies.
    @Override public Void visitProgram(Splc.ProgramContext ctx) {
        // TODO: register symbols and types; translate global declarations, then functions.
        // You can add # labeled alternatives in your own Splc.g4 to customize visitXXX.
        // Register runtime signatures for call generation.
        functions.put("read", new Function("@read", INT, List.of()));
        functions.put("write", new Function("@write", INT, List.of(INT)));
        functions.put("__spl_pow", new Function("@__spl_pow", INT, List.of(INT, INT)));
        // Declare the symbols supplied by the linked runtime.
        emit("declare i32 @read()");
        emit("declare i32 @write(i32)");
        emit("declare i32 @__spl_pow(i32, i32)");
        // Build structure layouts and global storage before emitting bodies.
        for (Splc.GlobalDefContext global : ctx.globalDef()) {
            if (global.structDef() != null) {
                visit(global.structDef());
            } else if (global.globalVarDef() != null) {
                visit(global.globalVarDef());
            }
        }
        // Emit function bodies in source order.
        for (Splc.GlobalDefContext global : ctx.globalDef()) {
            if (global.functionDef() != null) {
                visit(global.functionDef());
            }
        }
        return null;
    }

    // Resolve int or a named structure type.
    private Type typeOf(Splc.TypeContext ctx) {
        return ctx.INT() != null ? INT : structs.get(ctx.Identifier().getText());
    }

    // Build the complete type of a variable declaration.
    private Type declaredType(Splc.VariableDeclContext ctx) {
        Type type = typeOf(ctx.type());
        List<Splc.ArrayDimensionContext> dimensions = ctx.arrayDimension();
        // Wrap dimensions from the innermost outward, so a[2][3] becomes [2 x [3 x i32]].
        for (int i = dimensions.size() - 1; i >= 0; i--) {
            String length = dimensions.get(i).Number().getText();
            type = new Type("[" + length + " x " + type.llvm() + "]", type, Map.of());
        }
        return type;
    }

    // Register a named structure and emit its LLVM layout.
    @Override public Void visitStructDef(Splc.StructDefContext ctx) {
        String name = ctx.Identifier().getText();
        Map<String, Field> fields = new LinkedHashMap<>();
        StringJoiner layout = new StringJoiner(", ", "{ ", " }");
        // Preserve field declaration order for layout and field indices.
        for (Splc.FieldDefContext field : ctx.fieldDef()) {
            Splc.VariableDeclContext declaration = field.variableDecl();
            Type type = declaredType(declaration);
            fields.put(declaration.Identifier().getText(), new Field(type, fields.size()));
            layout.add(type.llvm());
        }
        Type type = new Type("%struct." + name, null, fields);
        structs.put(name, type);
        emit(type.llvm() + " = type " + layout);
        return null;
    }

    // Bind a global name and emit its zero-initialized storage.
    @Override public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        String name = declaration.Identifier().getText();
        Type type = declaredType(declaration);
        // Prefix user symbols to avoid runtime name collisions.
        String pointer = "@spl." + name;
        scopes.peek().put(name, new Address(type, pointer));
        emit(pointer + " = global " + type.llvm() + " zeroinitializer");
        return null;
    }

    // Emit the function signature, parameter bindings, and body.
    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        // TODO: LLVM IR function signature, parameters, blocks and terminators.
        String name = ctx.Identifier().getText();
        // Keep main0 visible under the name expected by the runtime.
        String symbol = name.equals("main0") ? "@main0" : "@spl." + name;
        Type result = typeOf(ctx.type());
        List<Splc.ParameterContext> parameters = ctx.parameterList() == null
                ? List.of() : ctx.parameterList().parameter();
        List<Type> types = new ArrayList<>();
        StringJoiner signature = new StringJoiner(", ");
        // Retain full array types in the signature table while emitting ptr parameters.
        for (int i = 0; i < parameters.size(); i++) {
            Type type = declaredType(parameters.get(i).variableDecl());
            types.add(type);
            signature.add((type.element() == null ? type.llvm() : "ptr") + " %arg" + i);
        }
        // Register the signature before the body so recursive calls can resolve it.
        functions.put(name, new Function(symbol, result, types));

        // Reset function-local names and pending stack allocations.
        nextValue = 0;
        nextLabel = 0;
        allocations.setLength(0);
        emit("");
        emit("define " + result.llvm() + " " + symbol + "(" + signature + ") {");
        startBlock("entry");
        // Remember where to insert the entry-block allocations.
        int entry = ir.length();
        // Share one scope between parameters and the outermost body.
        scopes.push(new HashMap<>());
        for (int i = 0; i < parameters.size(); i++) {
            Type type = types.get(i);
            String argument = "%arg" + i;
            Address storage;
            // Bind array parameters directly to caller storage.
            if (type.element() != null) {
                storage = new Address(type, argument);
            } else {
                // Store scalar and structure arguments in private parameter slots.
                storage = allocate(type);
                store(storage, new Value(type, argument));
            }
            scopes.peek().put(parameters.get(i).variableDecl().Identifier().getText(), storage);
        }
        // Emit the outermost body in the existing function scope.
        emitStatements(ctx.block());
        // Close a fallthrough path with a typed zero return.
        if (!terminated) {
            terminate("ret " + result.llvm() + " zeroinitializer");
        }
        scopes.pop();
        // Hoist allocations to entry while keeping stores at their original points.
        ir.insert(entry, allocations);
        emit("}");
        return null;
    }

    // Emit an indented instruction inside a basic block.
    private void instruction(String text) {
        emit("  " + text);
    }

    // Name an instruction result and return its operand.
    private String temporary(String expression) {
        String name = "%v" + nextValue++;
        instruction(name + " = " + expression);
        return name;
    }

    // Reserve a typed stack slot for insertion at function entry.
    private Address allocate(Type type) {
        String name = "%v" + nextValue++;
        allocations.append("  ").append(name).append(" = alloca ").append(type.llvm()).append('\n');
        return new Address(type, name);
    }

    // Write a typed value to the destination address.
    private void store(Address address, Value value) {
        instruction("store " + value.typed() + ", ptr " + address.pointer());
    }

    // Create a function-local label with a descriptive prefix.
    private String label(String prefix) {
        return prefix + "." + nextLabel++;
    }

    // Start a new block and reset its terminator state.
    private void startBlock(String block) {
        emit(block + ":");
        currentBlock = block;
        terminated = false;
    }

    // Emit the final instruction and mark the block as terminated.
    private void terminate(String text) {
        instruction(text);
        terminated = true;
    }

    // End the current block with an unconditional branch.
    private void jump(String block) {
        terminate("br label %" + block);
    }

    // Branch to the selected block using an i1 condition.
    private void branch(String condition, String whenTrue, String whenFalse) {
        terminate("br i1 " + condition + ", label %" + whenTrue + ", label %" + whenFalse);
    }

    // Convert an SPL integer to an i1 by testing for nonzero.
    private String truth(Value value) {
        return temporary("icmp ne " + value.typed() + ", 0");
    }

    // Emit statements in source order until the current path terminates.
    private void emitStatements(Splc.BlockContext ctx) {
        for (Splc.StatementContext statement : ctx.statement()) {
            if (terminated) {
                break;
            }
            visit(statement);
        }
    }

    // Give a nested block its own lexical scope.
    @Override public Void visitBlock(Splc.BlockContext ctx) {
        scopes.push(new HashMap<>());
        emitStatements(ctx);
        scopes.pop();
        return null;
    }

    // Allocate and bind a local variable, then emit its initializer if present.
    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        Address address = allocate(declaredType(declaration));
        // Make the new binding visible before evaluating the initializer.
        scopes.peek().put(declaration.Identifier().getText(), address);
        // Evaluate and store the initializer at the declaration site.
        if (ctx.expression() != null) {
            store(address, emitValue(ctx.expression()));
        }
        return null;
    }

    // Evaluate the return expression before terminating the block.
    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        terminate("ret " + emitValue(ctx.expression()).typed());
        return null;
    }

    // Emit the then path, the optional else path, and the merge when needed.
    @Override public Void visitIfStatement(Splc.IfStatementContext ctx) {
        String condition = truth(emitValue(ctx.expression()));
        String thenBlock = label("if.then");
        String end = label("if.end");
        boolean hasElse = ctx.ELSE() != null;
        // Route a false condition directly to the merge when there is no else block.
        String elseBlock = hasElse ? label("if.else") : end;
        branch(condition, thenBlock, elseBlock);
        startBlock(thenBlock);
        visit(ctx.block(0));
        boolean thenFallsThrough = !terminated;
        // Connect the then path to the merge only if it can continue.
        if (thenFallsThrough) {
            jump(end);
        }
        // Emit the else path and connect it to the merge if it can continue.
        if (hasElse) {
            startBlock(elseBlock);
            visit(ctx.block(1));
            boolean elseFallsThrough = !terminated;
            if (elseFallsThrough) {
                jump(end);
            }
            // Omit the merge when both branches terminate.
            if (!thenFallsThrough && !elseFallsThrough) {
                return null;
            }
        }
        startBlock(end);
        return null;
    }

    // Emit separate condition, body, and exit blocks.
    @Override public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        String condition = label("while.cond");
        String body = label("while.body");
        String end = label("while.end");
        jump(condition);
        startBlock(condition);
        // Re-evaluate the condition whenever control reaches this block.
        branch(truth(emitValue(ctx.expression())), body, end);
        startBlock(body);
        visit(ctx.block());
        // Branch back to the condition only if the body can continue.
        if (!terminated) {
            jump(condition);
        }
        startBlock(end);
        return null;
    }

    // Evaluate the expression for its side effects and discard the result.
    @Override public Void visitExpressionStatement(Splc.ExpressionStatementContext ctx) {
        emitValue(ctx.expression());
        return null;
    }

    // Search from the innermost scope outward so shadowing works.
    private Address lookup(String name) {
        for (Map<String, Address> scope : scopes) {
            Address address = scope.get(name);
            if (address != null) {
                return address;
            }
        }
        throw new IllegalArgumentException("Unknown variable: " + name);
    }

    // Find or materialize storage for an expression.
    private Address emitAddress(Splc.ExpressionContext ctx) {
        if (ctx.DOT() != null || ctx.LBRACK() != null) {
            // Resolve the aggregate base before selecting a field or element.
            Address base = emitAddress(ctx.expression(0));
            Type type;
            String index;
            // Use the field type and constant index from the structure layout.
            if (ctx.DOT() != null) {
                Field field = base.type().fields().get(ctx.Identifier().getText());
                type = field.type();
                index = Integer.toString(field.index());
            } else {
                // Keep the element type and evaluate the index once.
                type = base.type().element();
                index = emitValue(ctx.expression(1)).operand();
            }
            // Use zero to keep the base object, then select the field or element.
            String pointer = temporary("getelementptr " + base.type().llvm() + ", ptr "
                    + base.pointer() + ", i32 0, i32 " + index);
            return new Address(type, pointer);
        }
        // Use the storage bound to the variable name.
        if (ctx.Identifier() != null && ctx.LPAREN() == null) {
            return lookup(ctx.Identifier().getText());
        }
        // Preserve the enclosed expression's address through parentheses.
        if (ctx.LPAREN() != null && ctx.Identifier() == null) {
            return emitAddress(ctx.expression(0));
        }
        // Store an aggregate value in a temporary slot before accessing its contents.
        Value value = emitValue(ctx);
        Address address = allocate(value.type());
        store(address, value);
        return address;
    }

    // Use the registered signature to emit a typed call.
    private Value emitCall(Splc.ExpressionContext ctx) {
        Function function = functions.get(ctx.Identifier().getText());
        List<Splc.ExpressionContext> arguments = ctx.argumentList() == null
                ? List.of() : ctx.argumentList().expression();
        StringJoiner operands = new StringJoiner(", ");
        // Evaluate arguments from left to right.
        for (int i = 0; i < arguments.size(); i++) {
            Splc.ExpressionContext argument = arguments.get(i);
            // Pass arrays and subarrays by address, and other arguments by value.
            if (function.parameters().get(i).element() != null) {
                operands.add("ptr " + emitAddress(argument).pointer());
            } else {
                operands.add(emitValue(argument).typed());
            }
        }
        // Return the call result with its declared type.
        return new Value(function.result(), temporary("call " + function.result().llvm() + " "
                + function.name() + "(" + operands + ")"));
    }

    // Emit short-circuit control flow and return an SPL integer result.
    private Value emitLogical(Splc.ExpressionContext ctx) {
        boolean and = ctx.AND() != null;
        String left = truth(emitValue(ctx.expression(0)));
        // Record the actual left predecessor after evaluating the left expression.
        String leftBlock = currentBlock;
        String rightBlock = label("logic.rhs");
        String end = label("logic.end");
        // Skip the right operand on false for && and on true for ||.
        branch(left, and ? rightBlock : end, and ? end : rightBlock);
        startBlock(rightBlock);
        String right = truth(emitValue(ctx.expression(1)));
        // Nested short-circuit expressions can end in a different block from the right entry.
        String rightEnd = currentBlock;
        jump(end);
        startBlock(end);
        // Select the short-circuit constant or the right result by predecessor.
        String result = temporary("phi i1 [ " + (and ? "false" : "true") + ", %" + leftBlock
                + " ], [ " + right + ", %" + rightEnd + " ]");
        // Convert the merged i1 result to the SPL integer 0 or 1.
        return new Value(INT, temporary("zext i1 " + result + " to i32"));
    }

    // Evaluate an expression and return its typed LLVM operand.
    private Value emitValue(Splc.ExpressionContext ctx) {
        // Use integer literals directly as i32 operands.
        if (ctx.Number() != null) {
            return new Value(INT, ctx.Number().getText());
        }
        // Resolve the storage address, then load its value.
        if (ctx.DOT() != null || ctx.LBRACK() != null
                || (ctx.Identifier() != null && ctx.LPAREN() == null)) {
            Address address = emitAddress(ctx);
            return new Value(address.type(), temporary("load " + address.type().llvm()
                    + ", ptr " + address.pointer()));
        }
        // Dispatch calls and preserve the value of parenthesized expressions.
        if (ctx.LPAREN() != null) {
            return ctx.Identifier() != null ? emitCall(ctx) : emitValue(ctx.expression(0));
        }
        // Evaluate the destination address first, then compute and store the right-hand value.
        if (ctx.ASSIGN() != null) {
            Address target = emitAddress(ctx.expression(0));
            Value value = emitValue(ctx.expression(1));
            store(target, value);
            // Return the stored value to support chained assignments.
            return value;
        }
        // Route && and || through short-circuit control flow.
        if (ctx.AND() != null || ctx.OR() != null) {
            return emitLogical(ctx);
        }
        Value left = emitValue(ctx.expression(0));
        // Implement unary plus as identity, unary minus as subtraction from zero, and ! as a zero test.
        if (ctx.expression().size() == 1) {
            if (ctx.PLUS() != null) {
                return left;
            }
            if (ctx.MINUS() != null) {
                return new Value(INT, temporary("sub i32 0, " + left.operand()));
            }
            String result = temporary("icmp eq " + left.typed() + ", 0");
            return new Value(INT, temporary("zext i1 " + result + " to i32"));
        }
        // Evaluate the right operand after the left operand.
        Value right = emitValue(ctx.expression(1));
        String operator = ctx.getChild(1).getText();
        // Lower exponentiation to the runtime power helper.
        if (operator.equals("^")) {
            return new Value(INT, temporary("call i32 @__spl_pow(" + left.typed()
                    + ", " + right.typed() + ")"));
        }
        // Use signed division, remainder, and ordered comparisons for SPL integers.
        String opcode = switch (operator) {
            case "+" -> "add";
            case "-" -> "sub";
            case "*" -> "mul";
            case "/" -> "sdiv";
            case "%" -> "srem";
            case "<" -> "icmp slt";
            case "<=" -> "icmp sle";
            case ">" -> "icmp sgt";
            case ">=" -> "icmp sge";
            case "==" -> "icmp eq";
            case "!=" -> "icmp ne";
            default -> throw new IllegalArgumentException("Unknown operator: " + operator);
        };
        String result = temporary(opcode + " " + left.typed() + ", " + right.operand());
        // Convert comparison results from i1 to the SPL integer 0 or 1.
        if (opcode.startsWith("icmp ")) {
            result = temporary("zext i1 " + result + " to i32");
        }
        return new Value(INT, result);
    }
}
