package impl;
import generated.Splc;
import generated.SplcBaseVisitor;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/** Replace this file and Splc.g4 with your own Project 5 implementation.
 *  Then optimize your compiler. No particular IR representation is required.
 */
public class IRGenerator extends SplcBaseVisitor<Void> {
    // 1. Module setup and symbols
    // Emit shared helpers once
    private final Set<String> helpers = new java.util.LinkedHashSet<>();

    // Module text in emission order
    private final StringBuilder ir = new StringBuilder();
    // Stack slots for the entry block
    private final StringBuilder allocations = new StringBuilder();

    // 1.1 Types and addresses
    // Array dimensions and struct layout
    private record Type(String llvm, Type element, Map<String, Field> fields, long length) {}
    // Zero-based field position
    private record Field(Type type, int index) {}
    // Storage type and pointer
    private record Address(Type type, String pointer, boolean privateScalar) {
        // Assume possible aliasing by default
        Address(Type type, String pointer) { this(type, pointer, false); }
        // Independent integer slots and integer globals
        boolean scalar() { return privateScalar || type == INT && pointer.startsWith("@"); }
    }
    // 1.2 Values and caches
    // Latest scalar value per address
    private final Map<String, Value> blockValues = new HashMap<>();
    // Last uncommitted scalar store
    private final Map<String, Value> pending = new LinkedHashMap<>();
    // Reads invalidated by shared writes
    private final Map<String, Value> sharedValues = new HashMap<>();
    // Forward a proven adjacent write across batches
    private Value lastArrayWrite;
    // Reusable instructions in this block
    private final Map<String, String> blockResults = new HashMap<>();
    // Immutable integer bindings
    private final Map<String, Value> constants = new HashMap<>();
    // Expressions computed before a loop
    private final Map<Splc.ExpressionContext, Value> hoisted = new HashMap<>();
    // Common literals across call sites
    private final Map<String, String> fixedArgs = new HashMap<>();
    // Divisions that can supply remainders
    private final Set<String> divisions = new HashSet<>();
    // Names assigned in this function
    private final Set<String> writtenNames = new HashSet<>();

    // Typed literal or register
    private record Value(Type type, String operand) {
        // Type followed by operand
        String typed() { return type.llvm() + " " + operand; }
    }
    // Return type and parameter types
    private record Function(String name, Type result, List<Type> parameters) {}

    // 1.3 Limits and scope stack
    // SPL integers occupy 32 bits
    private static final Type INT = new Type("i32", null, Map.of(), 0);
    // Scalar iterations per batch
    private static final int UNROLL_FACTOR = 16;
    // Limit code growth during expansion
    private static final int MAX_LOOP_TOKENS = 160;
    // Cap the size of an inlined body
    private static final int MAX_INLINE_TOKENS = 96;
    // Eight packed 32-bit integers
    private static final String LANES = "<8 x i32> ";
    // Module-wide symbols
    private final Map<String, Type> structs = new HashMap<>();
    // Function signatures by source name
    private final Map<String, Function> functions = new HashMap<>();
    // Functions eligible for inlining
    private final Map<String, Splc.FunctionDefContext> smallFunctions = new HashMap<>();
    // Limit nested expansion
    private int inlineDepth;
    // Innermost scope first
    private Deque<Map<String, Address>> scopes = new ArrayDeque<>();
    // Separate value and label counters
    private int nextValue;
    // Number block labels separately
    private int nextLabel;
    // Track functions using vector instructions
    private boolean usesVectors;
    // Declare the bit scan only when used
    private boolean usesFirstBit;
    // Predecessor for merge instructions
    private String currentBlock;
    // Stop after a branch or return
    private boolean terminated;
    // Tail calls reuse parameter slots
    private String tailFunction;
    // Destination slots for a tail call
    private final List<Address> tailArgs = new ArrayList<>();
    // First index in the current batch
    private String batchIndex;
    // Reuse common array bases only inside scalar batches
    private boolean scalarBatch;
    // Signed distance to the last index
    private long batchSpan;
    // Enable unsigned index shortcuts
    private boolean nonnegativeIndex;
    // Inclusive upper bounds for nonnegative values
    private final Map<String, Long> limits = new HashMap<>();
    // Use -1 for an unknown upper bound
    private long upper(String x) {
        if (x.matches("[0-9]{1,10}")) {
            long value = Long.parseLong(x);
            // Reject literals outside signed i32
            return value <= Integer.MAX_VALUE ? value : -1;
        }
        // Reuse a proven bound for this operand
        return limits.getOrDefault(x, -1L);
    }

    // 1.4 Start generation
    // Append one complete IR line
    protected void emit(String line) { ir.append(line).append('\n'); }

    // Compiler entry point
    public String generate(Splc.ProgramContext tree) {
        // Discard the previous module
        ir.setLength(0);
        // Forget types and functions from the last input
        structs.clear();
        functions.clear();
        smallFunctions.clear();
        inlineDepth = 0;
        // Start with one global scope
        scopes.clear();
        scopes.push(new HashMap<>());
        // Reset optional helpers and scan caches
        helpers.clear();
        queries.clear();
        usesFirstBit = false;
        // Dispatch to the program visitor
        visit(tree);
        // Declare the trailing-zero intrinsic on demand
        if (usesFirstBit) emit("declare i32 @llvm.cttz.i32(i32, i1 immarg)");
        // Scans share one table, cleared before each outer loop
        if (!queries.isEmpty()) {
            // Size the shared table for the largest scan
            int size = queries.values().stream().mapToInt(Query::rows).max().orElseThrow();
            emit("@scan.cache = private global [" + size + " x [4 x i32]] zeroinitializer");
            // Use memset to reset active rows
            helpers.add(MEMSET);
        }
        // Append each requested helper once
        helpers.forEach(this::emit);
        // Return the complete module to Main
        return ir.toString();
    }
    // 1.5 Register and visit the program
    // Declare symbols before generating bodies
    @Override public Void visitProgram(Splc.ProgramContext ctx) {
        // TODO: register symbols and types; translate global declarations, then functions.
        // Register read, write and integer power
        functions.put("read", new Function("@read", INT, List.of()));
        functions.put("write", new Function("@write", INT, List.of(INT)));
        functions.put("__spl_pow", new Function("@__spl_pow", INT, List.of(INT, INT)));
        // Check which arrays can use 16-bit storage
        findShortArrays(ctx);
        // Declare the three runtime functions
        emit("declare i32 @read()");
        emit("declare i32 @write(i32)");
        emit("declare i32 @__spl_pow(i32, i32)");
        // Resolve struct layouts and globals
        for (Splc.GlobalDefContext global : ctx.globalDef()) {
            // Resolve each struct before its later uses
            if (global.structDef() != null) {
                visit(global.structDef());
            } else if (global.globalVarDef() != null) {
                visit(global.globalVarDef());
            }
        }
        // Derive storage facts from all writes
        storageFacts(ctx);
        // Reset module-wide call analysis
        intervals.clear();
        fixedArgs.clear();
        // Compare arguments across all call sites
        for (var list : Trees.findAllRuleNodes(ctx, Splc.RULE_argumentList)) {
            // Identify the called function
            var call = (Splc.ExpressionContext) list.getParent();
            int index = 0;
            for (var arg : call.argumentList().expression()) {
                // Track each parameter position separately
                String key = call.Identifier().getText() + "#" + index++;
                // Keep only literals shared by all calls
                fixedArgs.merge(key, arg.Number() == null ? "" : arg.getText(), (a, b) -> a.equals(b) ? a : "");
            }
        }
        // Generate functions in source order
        for (Splc.GlobalDefContext global : ctx.globalDef()) {
            // Skip globals already emitted above
            if (global.functionDef() != null) {
                visit(global.functionDef());
            }
        }
        return null;
    }

    // 1.6 Resolve variable types
    // Resolve primitive or named type
    private Type typeOf(Splc.TypeContext ctx) {
        return ctx.INT() != null ? INT : structs.get(ctx.Identifier().getText());
    }

    // Build the complete variable type
    private Type declaredType(Splc.VariableDeclContext ctx) {
        // Narrow only arrays proven safe
        Type type = compact.contains(ctx.Identifier().getText()) ? SHORT : typeOf(ctx.type());
        List<Splc.ArrayDimensionContext> dimensions = ctx.arrayDimension();
        // Wrap innermost dimensions first
        for (int i = dimensions.size() - 1; i >= 0; i--) {
            String length = dimensions.get(i).Number().getText();
            // Preserve the element type and length
            type = new Type("[" + length + " x " + type.llvm() + "]", type, Map.of(), Long.parseLong(length));
        }
        return type;
    }

    // 1.7 Define structs and globals
    // Define a named LLVM struct
    @Override public Void visitStructDef(Splc.StructDefContext ctx) {
        String name = ctx.Identifier().getText();
        // Retain source field order
        Map<String, Field> fields = new LinkedHashMap<>();
        StringJoiner layout = new StringJoiner(", ", "{ ", " }");
        // Resolve each member declaration
        for (Splc.FieldDefContext field : ctx.fieldDef()) {
            Splc.VariableDeclContext declaration = field.variableDecl();
            Type type = declaredType(declaration);
            // Use its position for field access
            fields.put(declaration.Identifier().getText(), new Field(type, fields.size()));
            // Append the member type in the same order
            layout.add(type.llvm());
        }
        // Pair the type name with its layout
        Type type = new Type("%struct." + name, null, fields, 0);
        structs.put(name, type);
        // Emit the struct definition
        emit(type.llvm() + " = type " + layout);
        return null;
    }

    // Allocate zero-initialized global storage
    @Override public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        String name = declaration.Identifier().getText();
        Type type = declaredType(declaration);
        // Separate user names from runtime symbols
        String pointer = "@spl." + name;
        // Bind the global address
        scopes.peek().put(name, new Address(type, pointer));
        // Zero every element or field
        emit(pointer + " = global " + type.llvm() + " zeroinitializer");
        return null;
    }

    // 1.8 Track writes and check purity
    // Collect writes and reusable divisions
    private void findWrites(ParseTree node, Set<String> written, boolean declarations) {
        // Remember division expressions
        if (!declarations && node instanceof Splc.ExpressionContext e && e.DIV() != null) divisions.add(e.getText());
        // Loop declarations can hide outer names
        if (declarations && node instanceof Splc.VariableDeclContext v) written.add(v.Identifier().getText());
        // Inspect the left side of each assignment
        if (node instanceof Splc.ExpressionContext e && e.ASSIGN() != null) {
            var target = e.expression(0);
            // Unwrap a parenthesized destination
            while (target.LPAREN() != null && target.Identifier() == null) target = target.expression(0);
            // Record direct assignments
            if (target.getChildCount() == 1) written.add(target.getText());
        }
        // Inspect nested expressions too
        for (int i = 0; i < node.getChildCount(); i++) findWrites(node.getChild(i), written, declarations);
    }

    // Scalar helpers with loops and one exit
    private boolean pureLoop(Splc.FunctionDefContext f) {
        var body = f.block();
        var statements = body.statement();
        // Require one exit and at most two inputs
        if (f.parameterList() == null || f.parameterList().parameter().size() > 2
                || Trees.findAllRuleNodes(body, Splc.RULE_whileStatement).isEmpty()
                || Trees.findAllRuleNodes(body, Splc.RULE_returnStatement).size() != 1
                || statements.get(statements.size() - 1).returnStatement() == null) return false;
        // Seed the local names with parameters
        Set<String> locals = new HashSet<>();
        for (var p : f.parameterList().parameter()) locals.add(p.variableDecl().Identifier().getText());
        // Allow top-level scalar locals only
        for (var node : Trees.findAllRuleNodes(body, Splc.RULE_localVarDef)) {
            var decl = (Splc.LocalVarDefContext) node;
            var variable = decl.variableDecl();
            // Reject nested scopes, arrays and duplicate names
            if (decl.getParent().getParent() != body || variable.type().INT() == null
                    || !variable.arrayDimension().isEmpty() || !locals.add(variable.Identifier().getText())) return false;
        }
        // Exclude global reads, writes and other calls
        if (locals.stream().anyMatch(scopes.getLast()::containsKey)) return false;
        // Check every reference against the local names
        for (var node : Trees.findAllRuleNodes(body, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.Identifier() != null && (e.LPAREN() != null || !locals.contains(e.Identifier().getText()))) return false;
        }
        return true;
    }

    // 1.9 Memoize function results
    // Valid bit, two keys and result
    private static final String MEMO_TABLE = "[1024 x [4 x i32]]";

    // Check purity before caching recursion
    private boolean repeatedCalls(Splc.FunctionDefContext f) {
        // One or two inputs and a base case
        if (f.parameterList() == null || f.parameterList().parameter().size() > 2
                || !returnPair(f.block())) return false;
        // Only parameters may supply values
        Set<String> inputs = new HashSet<>();
        for (var p : f.parameterList().parameter()) inputs.add(p.variableDecl().Identifier().getText());
        // Count direct calls to this function
        int calls = 0;
        // Check the guard and both returns
        for (var node : Trees.findAllRuleNodes(f.block(), Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            // Reject assignments
            if (e.ASSIGN() != null) return false;
            if (e.Identifier() == null) continue;
            // Reject calls outside the function
            if (e.LPAREN() != null) {
                if (!e.Identifier().getText().equals(f.Identifier().getText())) return false;
                calls++;
            } else if (!inputs.contains(e.getText())) return false;
        }
        // Require two or more recursive calls
        return calls > 1;
    }

    // Reuse a pure result after checking every argument
    private void memoReturn(String name, int count, List<Splc.StatementContext> prefix, Splc.ExpressionContext expression) {
        // Fold high bits before selecting a cache slot
        String key = "%arg0";
        if (!prefix.isEmpty()) key = temporary("xor i32 %arg0, " + temporary("lshr i32 %arg0, 10"));
        // Mix both inputs for two-argument calls
        if (count == 2) {
            String second = "%arg1";
            if (!prefix.isEmpty()) second = temporary("xor i32 %arg1, " + temporary("lshr i32 %arg1, 10"));
            key = temporary("add i32 " + temporary("mul i32 " + key + ", 31") + ", " + second);
        }
        // Mask to 1,024 slots
        String slot = temporary("and i32 " + key + ", 1023");
        // Locate this function's cache row
        String row = temporary("getelementptr " + MEMO_TABLE + ", ptr @cache." + name + ", i32 0, i32 " + slot);
        // Empty rows always miss
        String hit = temporary("icmp ne i32 " + temporary("load i32, ptr " + row) + ", 0");
        List<String> save = new ArrayList<>();
        // Verify the complete argument list
        for (int i = 0; i < count; i++) {
            // Verify original arguments after hashing
            String ptr = temporary("getelementptr i32, ptr " + row + ", i32 " + (i + 1));
            String same = temporary("icmp eq i32 " + temporary("load i32, ptr " + ptr) + ", %arg" + i);
            // A collision fails the argument check
            hit = temporary("and i1 " + hit + ", " + same);
            // Delay writes until recursion finishes
            save.add("store i32 %arg" + i + ", ptr " + ptr);
        }
        // Last slot holds the result
        String result = temporary("getelementptr i32, ptr " + row + ", i32 3");
        // Split cache hits from full evaluation
        branch(hit, "reuse", "compute");
        // Return the cached value on hits
        startBlock("reuse");
        terminate("ret i32 " + temporary("load i32, ptr " + result));
        // Run the original statements on a miss
        startBlock("compute");
        prefix.forEach(this::visit);
        // Evaluate the return expression exactly once
        Value value = emitValue(expression);
        // Nested calls may overwrite this row
        save.forEach(this::instruction);
        instruction("store " + value.typed() + ", ptr " + result);
        // Mark the completed row valid
        instruction("store i32 1, ptr " + row);
        terminate("ret " + value.typed());
    }

    // 2. Functions and basic blocks
    // Generate one function at a time
    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        // TODO: LLVM IR function signature, parameters, blocks and terminators.
        String name = ctx.Identifier().getText();
        // Keep the runtime entry name
        String symbol = name.equals("main0") ? "@main0" : "@spl." + name;
        Type result = typeOf(ctx.type());
        // Allow an empty parameter list
        List<Splc.ParameterContext> parameters = ctx.parameterList() == null
                ? List.of() : ctx.parameterList().parameter();
        // Build the parameter list and LLVM signature together
        List<Type> types = new ArrayList<>();
        StringJoiner signature = new StringJoiner(", ");
        // Resolve parameter types in order
        for (int i = 0; i < parameters.size(); i++) {
            Type type = declaredType(parameters.get(i).variableDecl());
            types.add(type);
            // Pass arrays by pointer
            signature.add((type.element() == null ? type.llvm() : "ptr") + " %arg" + i);
        }
        // Register before any recursive calls
        functions.put(name, new Function(symbol, result, types));

        // 2.1 Prepare the function body
        // Cache pure integer loops and recursion
        boolean scalar = result == INT && types.stream().allMatch(t -> t == INT);
        boolean cacheLoop = scalar && pureLoop(ctx);
        // Keep separate caches for eligible functions
        boolean memo = cacheLoop || scalar && repeatedCalls(ctx);
        // Private, initially empty cache
        if (memo) emit("@cache." + name + " = private global " + MEMO_TABLE + " zeroinitializer");
        // Clear per-function analysis
        writtenNames.clear();
        divisions.clear();
        // Drop substitutions from the previous function
        constants.clear();
        hoisted.clear();
        reciprocals.clear();
        // Scan writes before substituting literals
        findWrites(ctx.block(), writtenNames, false);

        // Reset registers, labels and stack slots
        nextValue = 0;
        nextLabel = 0;
        // Reset per-function target features
        usesVectors = false;
        allocations.setLength(0);
        emit("");
        // Start the LLVM function definition
        ir.append("define ").append(result.llvm()).append(' ').append(symbol).append('(').append(signature).append(')');
        // Reserve space for target features
        int attributes = ir.length();
        emit(" {");
        // 2.2 Bind parameters and tail calls
        // First basic block
        startBlock("entry");
        // Insert stack allocations here later
        int entry = ir.length();
        // Parameters share the outer block
        scopes.push(new HashMap<>());
        // Bind parameters from left to right
        for (int i = 0; i < parameters.size(); i++) {
            Type type = types.get(i);
            // Match each incoming LLVM argument
            String argument = "%arg" + i;
            String id = parameters.get(i).variableDecl().Identifier().getText();
            // Substitute a common literal if available
            String literal = fixedArgs.getOrDefault(name + "#" + i, "");
            // Pick caller storage or a local copy
            Address storage = parameter(type, literal.isEmpty() ? argument : literal);
            // Bind the source parameter name
            scopes.peek().put(id, storage);
            // Remember only unchanged constants
            if (!literal.isEmpty() && !writtenNames.contains(id)) constants.put(storage.pointer(), new Value(INT, literal));
        }
        // Reset the tail-call target
        tailFunction = null;
        // Look for direct integer tail calls
        if (types.stream().allMatch(t -> t == INT) && Trees.findAllRuleNodes(ctx.block(), Splc.RULE_returnStatement)
                .stream().map(r -> inner(((Splc.ReturnStatementContext) r).expression()))
                .anyMatch(e -> e.LPAREN() != null && e.Identifier() != null && e.Identifier().getText().equals(name))) {
            // Reuse this function as the jump target
            tailFunction = name;
            tailArgs.clear();
            // Save original parameter addresses
            for (var p : parameters) tailArgs.add(lookup(p.variableDecl().Identifier().getText()));
            // Loop back here on tail calls
            jump("restart");
            startBlock("restart");
        }
        // 2.3 Select the body and finish the function
        // Recognize a reusable interval search
        recordInterval(ctx);
        var body = ctx.block();
        // Limit inlining to small, uncached bodies
        boolean small = result == INT && !memo && body.getSourceInterval().length() <= MAX_INLINE_TOKENS
                && types.stream().allMatch(t -> t == INT || t.element() != null);
        // Allow short guarded returns
        if (small && tailFunction == null && inlineReturns(body)) {
            smallFunctions.put(name, ctx);
        }
        // Cache the whole loop helper or the recursive branch
        if (cacheLoop) {
            // Separate the loop body from its final return
            int last = body.statement().size() - 1;
            memoReturn(name, types.size(), body.statement().subList(0, last), body.statement(last).returnStatement().expression());
        } else if (memo) {
            // Test the base case before probing the cache
            var guard = body.statement(0).ifStatement();
            emitCondition(guard.expression(), "base", "lookup");
            // Return immediately for the base case
            startBlock("base");
            visit(guard.block(0));
            // Cache only the recursive branch
            startBlock("lookup");
            memoReturn(name, types.size(), List.of(), alternate(body).returnStatement().expression());
        } else {
            // Visit the ordinary body in order
            emitStatements(body);
        }
        // Return zero on reachable fallthrough
        if (!terminated) {
            terminate("ret " + result.llvm() + " zeroinitializer");
        }
        // Leave the function scope
        scopes.pop();
        // Allocate once, outside all loops
        ir.insert(entry, allocations);
        // Enable AVX2 only for vector code
        if (usesVectors) ir.insert(attributes, " \"target-features\"=\"+avx2\"");
        // Close the function after inserting its prologue
        emit("}");

        // Register straight-line helpers for later calls
        int last = body.statement().size() - 1;
        if (small && last >= 0 && body.statement(last).returnStatement() != null
                && body.statement().subList(0, last).stream().allMatch(this::inlineStatement)) {
            // Remember this body for later calls
            smallFunctions.put(name, ctx);
        }
        return null;
    }

    // 2.4 Check inline candidates
    // Check whether eager evaluation is safe
    private boolean returnsValue(Splc.StatementContext s) {
        if (s.returnStatement() == null) return false;
        var e = inner(s.returnStatement().expression());
        // Constant positive divisors cannot be zero
        if ((e.DIV() != null || e.MOD() != null) && e.expression(1).getText().matches("[1-9][0-9]{0,8}")) {
            // Only the dividend still needs checking
            e = inner(e.expression(0));
        }
        // Reject side effects and unsafe reads
        return simpleValue(e);
    }

    // Locate the second return path
    private Splc.StatementContext alternate(Splc.BlockContext body) {
        var test = body.statement(0).ifStatement();
        // Use the following return when else is absent
        return test.ELSE() == null ? body.statement(1) : test.block(1).statement(0);
    }

    // Match a guarded return and its alternative
    private boolean returnPair(Splc.BlockContext block) {
        if (block.statement().isEmpty()) return false;
        var test = block.statement(0).ifStatement();
        // Require one safe base value
        if (test == null || test.block(0).statement().size() != 1
                || !returnsValue(test.block(0).statement(0))) return false;
        // Accept either an else or a final return
        if (test.ELSE() == null) {
            if (block.statement().size() != 2) return false;
        } else if (block.statement().size() != 1 || test.block(1).statement().size() != 1) return false;
        // Require the second path to return too
        return alternate(block).returnStatement() != null;
    }

    // Limit inlining to simple return paths
    private boolean inlineReturns(Splc.BlockContext block) {
        if (!returnPair(block)) return false;
        var test = block.statement(0).ifStatement();
        var rest = alternate(block);
        // Keep short guarded calls conditional
        return comparison(test.expression()) && (returnsValue(rest)
                || test.ELSE() == null && rest.getSourceInterval().length() <= MAX_INLINE_TOKENS / 4);
    }

    // Check statements before inlining
    private boolean inlineStatement(ParseTree node) {
        // Reject loops and early exits
        if (node instanceof Splc.WhileStatementContext || node instanceof Splc.ReturnStatementContext) return false;
        // Allow only local integer slots
        if (node instanceof Splc.VariableDeclContext v) return v.type().INT() != null && v.arrayDimension().isEmpty();
        // Inspect nested blocks recursively
        for (int i = 0; i < node.getChildCount(); i++) {
            if (!inlineStatement(node.getChild(i))) return false;
        }
        return true;
    }

    // 2.5 Emit instructions and temporaries
    // Bind a parameter to storage
    private Address parameter(Type type, String operand) {
        // Share the caller's array
        if (type.element() != null) return new Address(type, operand);
        // Copy scalars and structs by value
        Address storage = allocate(type);
        // Store the incoming value in the callee's slot
        store(storage, new Value(type, operand));
        return storage;
    }

    // Indent a basic-block instruction
    private void instruction(String text) {
        emit("  " + text);
    }

    // Reuse pure computations within a block
    private String temporary(String expression) {
        // Calls may observe pending globals
        if (expression.startsWith("call ")) {
            flushGlobals();
            // Invalidate possibly aliased reads
            sharedValues.clear();
            // Drop stale global values
            blockValues.keySet().removeIf(p -> p.startsWith("@"));
            // Always emit the call itself
            return emitTemporary(expression);
        }
        // Share identical instruction results
        return blockResults.computeIfAbsent(expression, this::emitTemporary);
    }

    // Define a fresh temporary
    private String emitTemporary(String expression) {
        // Take the next name in this function
        String name = "%v" + nextValue++;
        // Bind the instruction result once
        instruction(name + " = " + expression);
        return name;
    }

    // 2.6 Allocate slots and buffer stores
    // Reserve one typed stack slot
    private Address allocate(Type type) {
        // Reserve a pointer name before inserting alloca
        String name = "%v" + nextValue++;
        // Queue allocation for the entry block
        allocations.append("  ").append(name).append(" = alloca ").append(type.llvm()).append('\n');
        // Only plain integers have private slots
        return new Address(type, name, type == INT);
    }

    // Choose deferred or immediate stores
    private void store(Address address, Value value) {
        // Keep the latest scalar value
        if (address.scalar()) {
            blockValues.put(address.pointer(), value);
            // Replace earlier pending writes
            pending.put(address.pointer(), value);
        } else {
            // Truncate only proven 16-bit elements
            String operand = address.type() == SHORT ? "i16 " + temporary("trunc " + value.typed() + " to i16") : value.typed();
            // Write shared memory immediately
            instruction("store " + operand + ", ptr " + address.pointer());
            // Other pointers may alias this address
            sharedValues.clear();
            // Forward this exact store
            sharedValues.put(address.pointer(), value);
            lastArrayWrite = value;
        }
    }

    // 2.7 Open and terminate blocks
    // Generate a unique block label
    private String label(String prefix) {
        return prefix + "." + nextLabel++;
    }

    // Begin a new basic block
    private void startBlock(String block) {
        // Open the label before emitting instructions
        emit(block + ":");
        // Reset values at control-flow joins
        blockValues.clear();
        sharedValues.clear();
        blockResults.clear();
        // Reset the batch base and offsets
        offsets.clear();
        limits.clear();
        batchIndex = null;
        // Track the current predecessor
        currentBlock = block;
        terminated = false;
    }

    // Commit globals before calls and returns
    private void flushGlobals() {
        pending.entrySet().removeIf(e -> {
            // Keep local stores pending
            if (!e.getKey().startsWith("@")) return false;
            // Emit each final global value
            instruction("store " + e.getValue().typed() + ", ptr " + e.getKey());
            // Remove the committed entry
            return true;
        });
    }

    // Close the current block
    private void terminate(String text) {
        // Only globals survive a return
        if (text.startsWith("ret ")) {
            flushGlobals();
        } else {
            // Successors may read pending locals
            pending.forEach((ptr, value) -> instruction("store " + value.typed() + ", ptr " + ptr));
        }
        // Clear committed or discarded stores
        pending.clear();
        // Emit the branch or return last
        instruction(text);
        // Prevent instructions after the terminator
        terminated = true;
    }

    // Jump to one successor
    private void jump(String block) {
        terminate("br label %" + block);
    }

    // Branch on a one-bit condition
    private void branch(String condition, String whenTrue, String whenFalse) {
        terminate("br i1 " + condition + ", label %" + whenTrue + ", label %" + whenFalse);
    }

    // Convert nonzero integers to true
    private String truth(Value value) {
        return temporary("icmp ne " + value.typed() + ", 0");
    }

    // 2.8 Visit statements and locals
    // Visit statements in source order
    private void emitStatements(Splc.BlockContext ctx) {
        for (Splc.StatementContext statement : ctx.statement()) {
            // Stop at the first terminator
            if (terminated) {
                break;
            }
            // Dispatch to this statement's visitor
            visit(statement);
        }
    }

    // Enter a nested lexical scope
    @Override public Void visitBlock(Splc.BlockContext ctx) {
        scopes.push(new HashMap<>());
        // Inner declarations can shadow outer names
        emitStatements(ctx);
        // Discard writes to expired locals
        for (Address local : scopes.pop().values()) pending.remove(local.pointer());
        return null;
    }

    // Reserve a local variable
    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Splc.VariableDeclContext declaration = ctx.variableDecl();
        // Reserve storage using the complete array shape
        Address address = allocate(declaredType(declaration));
        // Bind the name before initialization
        scopes.peek().put(declaration.Identifier().getText(), address);
        // Evaluate an optional initializer once
        if (ctx.expression() != null) {
            Value initial = emitValue(ctx.expression());
            // Track unchanged literals outside inlining
            if (inlineDepth == 0 && address.privateScalar() && ctx.expression().Number() != null
                    && !writtenNames.contains(declaration.Identifier().getText())) {
                constants.put(address.pointer(), initial);
            }
            // Use normal store rules
            store(address, initial);
        }
        return null;
    }

    // 2.9 Return or restart
    // Return a result or restart
    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        var e = inner(ctx.expression());
        // Recognize a direct tail call
        if (e.Identifier() != null && e.LPAREN() != null && e.Identifier().getText().equals(tailFunction)) {
            if (e.argumentList() != null) {
                // Evaluate arguments before overwriting parameters
                var next = e.argumentList().expression().stream().map(this::emitValue).toList();
                // Rebind the saved slots
                for (int k = 0; k < next.size(); k++) store(tailArgs.get(k), next.get(k));
            }
            // Reuse the current stack frame
            jump("restart");
            return null;
        }
        // Return the computed operand
        terminate("ret " + emitValue(ctx.expression()).typed());
        return null;
    }

    // 3. Conditions and loop bounds
    // Strip grouping parentheses only
    private Splc.ExpressionContext inner(Splc.ExpressionContext e) {
        while (e.LPAREN() != null && e.Identifier() == null) e = e.expression(0);
        return e;
    }

    // Recognize relational and equality tests
    private boolean comparison(Splc.ExpressionContext e) {
        return e.LT() != null || e.LE() != null || e.GT() != null || e.GE() != null
                || e.EQ() != null || e.NEQ() != null;
    }

    // 3.1 Compare remainders
    // Produce a one-bit comparison
    private String compare(Splc.ExpressionContext e) {
        var left = inner(e.expression(0));
        String rhs = e.expression(1).getText();
        // Look for x % d compared with a literal
        String divisor = left.MOD() == null ? "" : left.expression(1).getText();
        if (left.MOD() != null && left.expression(1).getChildCount() == 1 && left.expression(1).Identifier() != null
                && simpleValue(left.expression(0))) {
            // Recover a known divisor from its last store
            var value = blockValues.get(lookup(divisor).pointer());
            if (value != null) divisor = value.operand();
        }
        // Compare a remainder with a literal
        if ((e.EQ() != null || e.NEQ() != null) && rhs.matches("[0-9]{1,9}")
                && left.MOD() != null && divisor.matches("[1-9][0-9]{0,8}")) {
            // Positive divisor and desired remainder
            int d = Integer.parseInt(divisor);
            int r = Integer.parseInt(rhs);
            // Power-of-two divisor and valid remainder
            if ((d & (d - 1)) == 0 && r < d) {
                // Evaluate the dividend once
                Value x = emitValue(left.expression(0));
                // Keep the sign for positive remainders
                // A negative dividend cannot yield a positive residue
                int mask = (d - 1) | (r == 0 ? 0 : Integer.MIN_VALUE);
                String bits = temporary("and " + x.typed() + ", " + mask);
                // Compare only the relevant bits
                return temporary(binaryOpcode(e.getChild(1).getText()) + " i32 " + bits + ", " + r);
            }
            // Odd divisor with an attainable remainder
            if ((d & 1) != 0 && r < d) {
                // Multiplicative inverse modulo 2^32
                int inverse = BigInteger.valueOf(d).modInverse(BigInteger.ONE.shiftLeft(32)).intValue();
                // Largest valid nonnegative quotient
                int limit = (Integer.MAX_VALUE - r) / d;
                Value x = emitValue(left.expression(0));
                // Scale the dividend minus the residue
                // A matching residue maps to an integer quotient
                String scaled = temporary("mul " + addConstant(x.operand(), -r).typed() + ", " + inverse);
                // Include negative multiples of the divisor
                if (r == 0) {
                    // Shift the signed range above zero
                    scaled = temporary("add i32 " + scaled + ", " + limit);
                    limit *= 2;
                }
                // Test the shifted range as unsigned
                String op = e.EQ() != null ? "ule" : "ugt";
                return temporary("icmp " + op + " i32 " + scaled + ", " + limit);
            }
        }
        // General comparison in source order
        Value a = emitValue(e.expression(0));
        Value b = emitValue(e.expression(1));
        // Select the comparison from the source token
        return temporary(binaryOpcode(e.getChild(1).getText()) + " " + a.typed() + ", " + b.operand());
    }

    // 3.2 Check safe evaluation
    // Check safety without prior reads
    private boolean simpleValue(Splc.ExpressionContext e) {
        return simpleValue(e, List.of());
    }

    // Allow only safe eager evaluation
    private boolean simpleValue(Splc.ExpressionContext e, List<String> seen) {
        e = inner(e);
        // Literals, names and proven reads
        if (e.getChildCount() == 1 || (!seen.isEmpty() && seen.contains(e.getText()))) return true;
        // Check the containing object
        if (e.DOT() != null) return simpleValue(e.expression(0), seen);
        // Require a fixed positive divisor
        if ((e.DIV() != null || e.MOD() != null) && e.expression(1).getText().matches("[1-9][0-9]{0,8}")) {
            return simpleValue(e.expression(0), seen);
        }
        // Check each arithmetic operand
        return (e.PLUS() != null || e.MINUS() != null || e.MUL() != null)
                && e.expression().stream().allMatch(x -> simpleValue(x, seen));
    }

    // Reject addresses with side effects
    private boolean simpleLocation(Splc.ExpressionContext e) {
        // Follow nested fields to their base
        if (e.DOT() != null) return simpleLocation(e.expression(0));
        if (e.LBRACK() == null) return e.getChildCount() == 1;
        // Check every array subscript
        return simpleLocation(e.expression(0)) && simpleValue(e.expression(1));
    }

    // Match a single safe assignment
    private Splc.ExpressionContext singleWrite(Splc.BlockContext b, List<String> seen) {
        if (b.statement().size() != 1 || b.statement(0).expressionStatement() == null) return null;
        // Only an expression statement can supply the write
        var e = b.statement(0).expressionStatement().expression();
        // Require a known destination and safe value
        return e.ASSIGN() != null && (e.expression(0).getChildCount() == 1 || seen.contains(e.expression(0).getText()))
                && simpleValue(e.expression(1), seen) ? e : null;
    }

    // Recognize a one-step increment or decrement
    private boolean unitUpdate(Splc.ExpressionContext e, String name) {
        return (e.PLUS() != null || e.MINUS() != null) && e.expression().size() == 2
                && e.expression(0).getText().equals(name) && e.expression(1).getText().equals("1");
    }

    // Match a specific source and destination
    private boolean assigns(Splc.StatementContext statement, String target, String source) {
        if (statement.expressionStatement() == null) return false;
        var e = statement.expressionStatement().expression();
        // Require both sides to match
        return e.ASSIGN() != null && e.expression(0).getText().equals(target) && e.expression(1).getText().equals(source);
    }

    // 3.3 Select swaps and compared values
    // Replace a guarded swap with selections
    private boolean selectExchange(Splc.ExpressionContext test, List<Splc.StatementContext> body) {
        // New temporary or existing variable
        var temp = body.get(0).localVarDef();
        var set = body.get(0).expressionStatement();
        var save = set == null ? null : set.expression();
        // Require a direct save
        if (temp == null && (save == null || save.ASSIGN() == null || save.expression(0).getChildCount() != 1)) return false;
        // Read the saved value from either form
        var initial = temp == null ? save.expression(1) : temp.expression();
        if (initial == null) return false;
        // Identify the saved variable
        String name = temp == null ? save.expression(0).getText() : temp.variableDecl().Identifier().getText();
        // Check both array subscripts
        for (var e : test.expression()) {
            if (e.LBRACK() == null || e.expression(0).getChildCount() != 1 || !simpleValue(e.expression(1))) return false;
        }
        // Reject changes to either address
        if (Trees.findAllTokenNodes(test, Splc.Identifier).stream().anyMatch(t -> t.getText().equals(name))) return false;
        // Keep the operand order of the test
        var a = test.expression(0);
        var b = test.expression(1);
        // Determine which element was saved
        boolean first = initial.getText().equals(a.getText());
        if (!first && !initial.getText().equals(b.getText())) return false;
        // Match both directions of the swap
        String from = initial.getText();
        String to = first ? b.getText() : a.getText();
        // Check both remaining copies
        if (!assigns(body.get(1), from, to) || !assigns(body.get(2), to, name)) return false;
        // Compute the comparison once
        String condition = compare(test);
        // Read both values before writing
        Value x = emitValue(a);
        Value y = emitValue(b);
        // Preserve the outer temporary on false
        if (temp == null) store(lookup(name), select(condition, first ? x : y, emitValue(save.expression(0))));
        // Write swapped or original elements
        store(emitAddress(a), select(condition, y, x));
        store(emitAddress(b), select(condition, x, y));
        return true;
    }

    // Reuse values already compared
    private boolean selectCompared(Splc.ExpressionContext test, Splc.ExpressionContext assignment) {
        var target = assignment.expression(0);
        // Require a repeatable target address
        if (!simpleLocation(target)) return false;
        // Find the replacement operand
        int side = test.expression(0).getText().equals(target.getText()) ? 1 : 0;
        // Match the assignment against the comparison
        if (!test.expression(1 - side).getText().equals(target.getText())
                || !test.expression(side).getText().equals(assignment.expression(1).getText())) return false;
        // Reject nested calls or assignments
        for (var node : Trees.findAllRuleNodes(test, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.ASSIGN() != null || e.Identifier() != null && e.LPAREN() != null) return false;
        }
        // Evaluate both operands once
        Value a = emitValue(test.expression(0));
        Value b = emitValue(test.expression(1));
        // Use the same operands for comparison and selection
        String cmp = temporary(binaryOpcode(test.getChild(1).getText()) + " " + a.typed() + ", " + b.operand());
        // Select the replacement or original
        store(emitAddress(target), side == 0 ? select(cmp, a, b) : select(cmp, b, a));
        return true;
    }

    // 3.4 Replace safe branches with select
    // Collect unconditional array reads
    private List<String> stableReads(Splc.ExpressionContext test) {
        List<String> seen = new ArrayList<>();
        // Include subscripts inside arithmetic
        for (var node : Trees.findAllRuleNodes(test, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            // Reject writes, calls and short circuits
            if (e.ASSIGN() != null || e.AND() != null || e.OR() != null
                    || e.Identifier() != null && e.LPAREN() != null) return List.of();
            // Record only repeatable addresses
            if (e.LBRACK() != null && simpleLocation(e)) seen.add(e.getText());
        }
        return seen;
    }

    // Fold lo <= x && x < hi or its complementary range
    private String rangeBit(Splc.ExpressionContext test) {
        if (test.AND() == null && test.OR() == null) return null;
        var a = inner(test.expression(0));
        var b = inner(test.expression(1));
        boolean inside = test.AND() != null;
        if (!comparison(a) || !comparison(b)) return null;
        int side = a.expression(0).Number() != null ? 0 : 1;
        boolean lower = side == 0 ? a.LE() != null : a.GE() != null;
        boolean below = side == 0 ? a.GT() != null : a.LT() != null;
        if (inside ? !lower || b.LT() == null : !below || b.GE() == null) return null;
        var x = inner(a.expression(1 - side));
        var lo = a.expression(side);
        var hi = b.expression(1);
        if (!simpleLocation(x) || !x.getText().equals(inner(b.expression(0)).getText())
                || lo.Number() == null || hi.Number() == null
                || lo.getText().length() > 9 || hi.getText().length() > 9) return null;
        int start = Integer.parseInt(lo.getText()), end = Integer.parseInt(hi.getText());
        if (start >= end) return null;
        // Negative offsets wrap above the unsigned interval
        Value offset = addConstant(emitValue(x).operand(), -start);
        return temporary((inside ? "icmp ult " : "icmp uge ") + offset.typed() + ", " + (end - start));
    }

    // Combine one or two comparisons
    private String predicate(Splc.ExpressionContext first, Splc.ExpressionContext test) {
        String range = rangeBit(test);
        if (range != null) return range;
        String condition = compare(first);
        // Reuse a single condition directly
        if (test == first) return condition;
        // Combine only prechecked conditions
        String op = test.AND() != null ? "and" : "or";
        return temporary(op + " i1 " + condition + ", " + compare(test.expression(1)));
    }

    // Collect unconditional reads in a short arithmetic expression
    private boolean cheapArm(Splc.ExpressionContext e, Set<String> reads) {
        e = inner(e);
        if (e.getChildCount() == 1) return true;
        if (e.LBRACK() != null) {
            reads.add(e.getText());
            return simpleLocation(e);
        }
        // No calls, division, assignments or short circuits
        return (e.PLUS() != null || e.MINUS() != null || e.MUL() != null)
                && e.expression().stream().allMatch(x -> cheapArm(x, reads));
    }

    // Match identical stack reads before the two writes
    private boolean commonRead(Splc.StatementContext a, Splc.StatementContext b) {
        if (!a.getText().equals(b.getText())) return false;
        Splc.ExpressionContext src;
        if (a.localVarDef() != null && b.localVarDef() != null) {
            var decl = a.localVarDef().variableDecl();
            if (decl.type().INT() == null || !decl.arrayDimension().isEmpty()) return false;
            src = a.localVarDef().expression();
        } else {
            if (a.expressionStatement() == null || b.expressionStatement() == null) return false;
            var write = laneWrite(a);
            if (write == null || write.expression(0).getChildCount() != 1) return false;
            src = write.expression(1);
        }
        return src != null && inner(src).LBRACK() != null && simpleLocation(inner(src));
    }

    // Return the write position after at most two shared reads
    private int sharedWrite(Splc.IfStatementContext ctx) {
        if (ctx.ELSE() == null) return -1;
        var yes = ctx.block(0).statement();
        var no = ctx.block(1).statement();
        int size = yes.size();
        if (size == 0 || size > 4 || size != no.size()) return -1;
        int pos = 0;
        while (pos < 2 && pos + 1 < size && commonRead(yes.get(pos), no.get(pos))) pos++;
        // Accept one identical trailing statement
        if (size > pos + 2 || size == pos + 2 && (yes.get(pos + 1).expressionStatement() == null
                || no.get(pos + 1).expressionStatement() == null
                || !yes.get(pos + 1).getText().equals(no.get(pos + 1).getText()))) return -1;
        if (yes.get(pos).expressionStatement() == null || no.get(pos).expressionStatement() == null) return -1;
        var a = laneWrite(yes.get(pos));
        var b = laneWrite(no.get(pos));
        if (a == null || b == null || !a.expression(0).getText().equals(b.expression(0).getText())) return -1;
        var dst = a.expression(0);
        var x = inner(a.expression(1));
        var y = inner(b.expression(1));
        if (dst.LBRACK() == null || !simpleLocation(dst)
                || x.getSourceInterval().length() + y.getSourceInterval().length() > 32) return -1;
        // Either arm can be a copy. Exclude aggregate values.
        if (x.PLUS() == null && x.MINUS() == null && x.MUL() == null
                && y.PLUS() == null && y.MINUS() == null && y.MUL() == null
                && (dst.expression(0).getChildCount() != 1 || lookup(dst.expression(0).getText()).type().element() != INT)) return -1;
        Set<String> left = new HashSet<>(), right = new HashSet<>();
        // Never introduce a read from the untaken arm
        return cheapArm(x, left) && cheapArm(y, right) && left.equals(right) ? pos : -1;
    }

    // Keep one address, one result and one store
    private void emitSharedWrite(Splc.IfStatementContext ctx, Splc.ExpressionContext test, int pos) {
        var yes = ctx.block(0).statement();
        var a = laneWrite(yes.get(pos));
        var b = laneWrite(ctx.block(1).statement(pos));
        // Test before the common reads. Keep branch locals scoped.
        String bit = booleanBit(test);
        if (pos > 0) scopes.push(new HashMap<>());
        for (int i = 0; i < pos; i++) visit(yes.get(i));
        store(emitAddress(a.expression(0)), select(bit, emitValue(a.expression(1)), emitValue(b.expression(1))));
        if (yes.size() > pos + 1) visit(yes.get(pos + 1));
        if (pos > 0) {
            for (Address local : scopes.pop().values()) pending.remove(local.pointer());
        }
    }

    // Same scalar destination, two indices into one array
    private boolean selectRead(Splc.IfStatementContext ctx, Splc.ExpressionContext test) {
        if (ctx.ELSE() == null) return false;
        for (var b : ctx.block()) {
            if (b.statement().size() != 1 || b.statement(0).expressionStatement() == null) return false;
        }
        var a = laneWrite(ctx.block(0).statement(0));
        var b = laneWrite(ctx.block(1).statement(0));
        if (a == null || b == null || a.expression(0).getChildCount() != 1
                || !a.expression(0).getText().equals(b.expression(0).getText())) return false;
        var x = inner(a.expression(1));
        var y = inner(b.expression(1));
        if (x.LBRACK() == null || y.LBRACK() == null || x.expression(0).getChildCount() != 1
                || !x.expression(0).getText().equals(y.expression(0).getText())
                || !simpleValue(x.expression(1)) || !simpleValue(y.expression(1))) return false;
        Address array = lookup(x.expression(0).getText());
        if (array.type().element() != INT) return false;
        // Select before dereferencing. The unused index may be out of bounds.
        String bit = booleanBit(test);
        Value index = select(bit, emitValue(x.expression(1)), emitValue(y.expression(1)));
        String ptr = temporary("getelementptr i32, ptr " + array.pointer() + ", " + index.typed());
        store(emitAddress(a.expression(0)), new Value(INT, emitTemporary("load i32, ptr " + ptr)));
        return true;
    }

    // Try a branch-free assignment
    private boolean selectValue(Splc.IfStatementContext ctx) {
        var test = inner(ctx.expression());
        if (selectRead(ctx, test)) return true;
        int pos = sharedWrite(ctx);
        if (pos >= 0) {
            emitSharedWrite(ctx, test, pos);
            return true;
        }
        // Separate the first comparison
        boolean pair = test.AND() != null || test.OR() != null;
        var first = pair ? inner(test.expression(0)) : test;
        // Keep other tests as branches
        if (!comparison(first)) return false;
        // Check for a three-step swap
        if (!pair && ctx.ELSE() == null && ctx.block(0).statement().size() == 3) {
            return selectExchange(test, ctx.block(0).statement());
        }
        // Try a direct conditional replacement
        if (!pair && ctx.ELSE() == null && ctx.block(0).statement().size() == 1
                && ctx.block(0).statement(0).expressionStatement() != null) {
            // Try reusing a value from the comparison
            var assignment = ctx.block(0).statement(0).expressionStatement().expression();
            if (assignment.ASSIGN() != null && selectCompared(test, assignment)) return true;
        }
        // Reuse reads from the first comparison
        var seen = stableReads(first);
        // Check the optional right operand
        if (pair && (!comparison(test.expression(1)) ||
                !test.expression(1).expression().stream().allMatch(e -> simpleValue(e, seen)))) return false;
        // Two ordered assignments per arm
        if (ctx.block(0).statement().size() == 2) {
            var yes = ctx.block(0).statement();
            var no = ctx.ELSE() == null ? null : ctx.block(1).statement();
            if (no != null && no.size() != 2) return false;
            // Prove both arms safe before evaluating either
            for (var block : ctx.block()) {
                for (int i = 0; i < 2; i++) {
                    var s = block.statement(i).expressionStatement();
                    if (s == null || s.expression().ASSIGN() == null) return false;
                    var e = s.expression();
                    var lhs = e.expression(0);
                    if (lhs.getChildCount() != 1 || !lookup(lhs.getText()).scalar()
                            || !simpleValue(e.expression(1), no == null ? seen : List.of())) return false;
                    // Avoid paying for both divisions
                    if (no != null && (!Trees.findAllTokenNodes(e.expression(1), Splc.DIV).isEmpty()
                            || !Trees.findAllTokenNodes(e.expression(1), Splc.MOD).isEmpty())) return false;
                    if (no == null && Trees.findAllTokenNodes(test, Splc.Identifier).stream()
                            .anyMatch(t -> t.getText().equals(lhs.getText()))) return false;
                    if (block != ctx.block(0) && !lhs.getText().equals(yes.get(i).expressionStatement()
                            .expression().expression(0).getText())) return false;
                }
            }
            // Each second assignment sees the selected first result
            String condition = predicate(first, test);
            for (int i = 0; i < 2; i++) {
                var e = yes.get(i).expressionStatement().expression();
                var other = no == null ? e.expression(0) : no.get(i).expressionStatement().expression().expression(1);
                store(emitAddress(e.expression(0)), select(condition, emitValue(e.expression(1)), emitValue(other)));
            }
            return true;
        }
        // Check both alternatives
        var yes = singleWrite(ctx.block(0), seen);
        var no = ctx.ELSE() == null ? null : singleWrite(ctx.block(1), seen);
        // Reject a path with extra effects
        if (yes == null || (ctx.ELSE() != null && no == null)) return false;
        var lhs = yes.expression(0);
        // Compare destinations by source expression
        boolean same = no == null || lhs.getText().equals(no.expression(0).getText());
        // Reject distinct array destinations
        if (!same && (lhs.LBRACK() != null || no.expression(0).LBRACK() != null)) return false;
        // Resolve each target once
        Address target = emitAddress(lhs);
        Address other = same ? target : emitAddress(no.expression(0));
        // Only safe scalar slots can be updated eagerly here
        if (lhs.LBRACK() == null && (!target.scalar() || !other.scalar())) return false;
        // Evaluate the common predicate
        String condition = predicate(first, test);
        var update = yes.expression(1);
        // Fold conditional unit updates
        if (no == null && unitUpdate(update, yes.expression(0).getText())) {
            // Extend the condition to zero or one
            String bit = temporary("zext i1 " + condition + " to i32");
            Value old = emitValue(yes.expression(0));
            // Choose increment or decrement
            String op = update.PLUS() != null ? "add" : "sub";
            store(target, new Value(INT, temporary(op + " " + old.typed() + ", " + bit)));
            return true;
        }
        // Select before one shared division
        if (no != null && same && (update.MOD() != null || update.DIV() != null)) {
            var alt = no.expression(1);
            String d = update.expression(1).getText();
            if ((update.MOD() != null ? alt.MOD() : alt.DIV()) != null && d.matches("[1-9][0-9]{0,8}")
                    && d.equals(alt.expression(1).getText())) {
                Value x = select(condition, emitValue(update.expression(0)), emitValue(alt.expression(0)));
                store(target, divideByConstant(x, Integer.parseInt(d), update.MOD() != null));
                return true;
            }
        }
        // Keep the old value without else
        Value a = emitValue(yes.expression(1));
        Value b = emitValue(no == null ? yes.expression(0) : no.expression(1));
        // Update distinct scalars independently
        if (other != target) {
            Value keep = emitValue(no.expression(0));
            // Preserve this destination on the true path
            store(other, select(condition, keep, b));
            // Retain the first destination on false
            b = emitValue(yes.expression(0));
        }
        // Write the selected result
        store(target, select(condition, a, b));
        return true;
    }

    // Choose between two integer values
    private Value select(String condition, Value a, Value b) {
        return new Value(INT, temporary("select i1 " + condition + ", " + a.typed() + ", " + b.typed()));
    }

    // 3.5 Build if and else blocks
    // Share the array write and counter update after a dense dispatch
    private boolean dispatchTail(Map<Integer, Splc.BlockContext> cases, String prefix, String done) {
        var other = cases.get(-1);
        if (other == null || other.statement().size() != 2 || other.statement(1).expressionStatement() == null) return false;
        var step = laneWrite(other.statement(1));
        if (step == null || step.expression(0).getChildCount() != 1
                || !unitUpdate(step.expression(1), step.expression(0).getText())) return false;
        Splc.ExpressionContext dst = null;
        // Every path must write the same integer cell before the same step
        for (var arm : cases.values()) {
            if (arm.statement().size() != 2 || arm.statement(0).expressionStatement() == null
                    || arm.statement(1).expressionStatement() == null
                    || !arm.statement(1).getText().equals(other.statement(1).getText())) return false;
            var w = laneWrite(arm.statement(0));
            if (w == null || !cheapArm(w.expression(1), new HashSet<>())) return false;
            if (dst == null) dst = w.expression(0);
            else if (!dst.getText().equals(w.expression(0).getText())) return false;
        }
        if (dst.LBRACK() == null || !simpleLocation(dst) || dst.expression(0).getChildCount() != 1
                || lookup(dst.expression(0).getText()).type().element() != INT) return false;
        // Evaluate only the selected expression
        StringJoiner inputs = new StringJoiner(", ");
        for (var arm : cases.entrySet()) {
            startBlock(prefix + "." + (arm.getKey() < 0 ? "other" : arm.getKey()));
            Value value = emitValue(laneWrite(arm.getValue().statement(0)).expression(1));
            inputs.add("[" + value.operand() + ", %" + currentBlock + "]");
            jump(done);
        }
        startBlock(done);
        Value result = new Value(INT, temporary("phi i32 " + inputs));
        store(emitAddress(dst), result);
        visit(other.statement(1));
        return true;
    }

    // Dense equality chains share one dispatch and one exit
    private boolean dispatch(Splc.IfStatementContext first) {
        Map<Integer, Splc.BlockContext> cases = new LinkedHashMap<>();
        Splc.ExpressionContext key = null;
        Splc.BlockContext fallback = null;
        int low = Integer.MAX_VALUE, high = -1;
        // Follow only an else block containing a single nested if
        for (var arm = first; arm != null; ) {
            var test = inner(arm.expression());
            if (test.EQ() == null) break;
            int side = test.expression(0).Number() != null ? 0 : 1;
            var literal = test.expression(side);
            var value = inner(test.expression(1 - side));
            if (literal.Number() == null || literal.getText().length() > 9 || !simpleLocation(value)
                    || key != null && !key.getText().equals(value.getText())) break;
            int id = Integer.parseInt(literal.getText());
            if (cases.putIfAbsent(id, arm.block(0)) != null) return false;
            key = value;
            low = Math.min(low, id);
            high = Math.max(high, id);
            fallback = arm.block(1);
            arm = fallback != null && fallback.statement().size() == 1 ? fallback.statement(0).ifStatement() : null;
        }
        if (cases.size() < 4 || high - low + 1 > 2 * cases.size()) return false;
        String prefix = label("dispatch"), done = prefix + ".end";
        StringJoiner table = new StringJoiner(" ");
        for (int id : cases.keySet()) table.add("i32 " + id + ", label %" + prefix + "." + id);
        terminate("switch " + emitValue(key).typed() + ", label %" + prefix + ".other [ " + table + " ]");
        // A missing else falls through. A return closes its own block.
        boolean join = false;
        cases.put(-1, fallback);
        if (dispatchTail(cases, prefix, done)) return true;
        for (var arm : cases.entrySet()) {
            startBlock(prefix + "." + (arm.getKey() < 0 ? "other" : arm.getKey()));
            if (arm.getValue() != null) visit(arm.getValue());
            if (!terminated) {
                jump(done);
                join = true;
            }
        }
        if (join) startBlock(done);
        return true;
    }

    // Generate conditional control flow
    @Override public Void visitIfStatement(Splc.IfStatementContext ctx) {
        // Prefer a proven safe selection
        if (selectValue(ctx) || dispatch(ctx)) return null;
        // Reserve true and merge labels
        String thenBlock = label("if.then");
        String end = label("if.end");
        boolean hasElse = ctx.ELSE() != null;
        // Skip directly to the join without else
        String elseBlock = hasElse ? label("if.else") : end;
        // Route the condition to both targets
        emitCondition(ctx.expression(), thenBlock, elseBlock);
        // Emit the true branch
        startBlock(thenBlock);
        visit(ctx.block(0));
        // A return already closes the true block
        boolean thenFallsThrough = !terminated;
        // Connect an unterminated true branch
        if (thenFallsThrough) {
            jump(end);
        }
        // Emit the optional false branch
        if (hasElse) {
            startBlock(elseBlock);
            visit(ctx.block(1));
            // Add a merge edge only for a live path
            boolean elseFallsThrough = !terminated;
            // Connect an unterminated false branch
            if (elseFallsThrough) {
                jump(end);
            }
            // Both branches already terminate
            if (!thenFallsThrough && !elseFallsThrough) {
                return null;
            }
        }
        // Continue in the shared block
        startBlock(end);
        return null;
    }

    // 3.6 Hoist invariant expressions
    // Check for loop-invariant arithmetic
    private boolean invariant(Splc.ExpressionContext e, Set<String> written) {
        // Literals never change
        if (e.Number() != null) return true;
        // Check names for writes or aliases
        if (e.Identifier() != null) {
            String name = e.getText();
            // Require an unchanged private integer
            return e.getChildCount() == 1 && !written.contains(name) && lookup(name).privateScalar();
        }
        // Permit safe arithmetic and grouping
        boolean safe = e.PLUS() != null || e.MINUS() != null || e.MUL() != null || e.LPAREN() != null;
        // Exclude potentially zero divisors
        if (e.DIV() != null || e.MOD() != null) safe = e.expression(1).getText().matches("[1-9][0-9]{0,8}");
        // Prove every operand invariant
        return safe && e.expression().stream().allMatch(c -> invariant(c, written));
    }

    // One scaled reciprocal per stable scalar divisor
    private record Reciprocal(String factor, String divisor, String shift, String sign) {}
    // Link each eligible expression to its scale
    private final Map<Splc.ExpressionContext, Reciprocal> reciprocals = new HashMap<>();

    // Prepare only scalar loops; packed division has its own setup
    private void prepareDivision(Splc.BlockContext body, Set<String> written) {
        Map<String, Reciprocal> prepared = new HashMap<>();
        for (var node : Trees.findAllRuleNodes(body, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.MOD() == null && e.DIV() == null) continue;
            var d = inner(e.expression(1));
            // Skip changing operands, calls and known constants
            if (d.Identifier() == null || !invariant(d, written)
                    || constants.containsKey(lookup(d.getText()).pointer())) continue;
            reciprocals.put(e, prepared.computeIfAbsent(d.getText(), name -> reciprocal(emitValue(d))));
        }
    }

    // Ignore the sign; use one for a skipped zero divisor
    private Reciprocal reciprocal(Value divisor) {
        String d = temporary("freeze " + divisor.typed());
        String sign = temporary("ashr i32 " + d + ", 31");
        String abs = temporary("sub i32 " + temporary("xor i32 " + d + ", " + sign) + ", " + sign);
        String safe = temporary("select i1 " + temporary("icmp eq i32 " + abs + ", 0") + ", i32 1, i32 " + abs);
        // Shift by 31 + ceil(log2(abs(d)))
        helpers.add("declare i32 @llvm.ctlz.i32(i32, i1 immarg)");
        String less = temporary("sub i32 " + safe + ", 1");
        String zeros = emitTemporary("call i32 @llvm.ctlz.i32(i32 " + less + ", i1 false)");
        String shift = temporary("zext i32 " + temporary("sub i32 63, " + zeros) + " to i64");
        // Round strictly upward, including powers of two
        String pow = temporary("shl i64 1, " + shift);
        String q = temporary("udiv i64 " + pow + ", " + temporary("zext i32 " + safe + " to i64"));
        return new Reciprocal(temporary("add i64 " + q + ", 1"), safe, shift, sign);
    }

    // Multiply in 64 bits, then shift back
    private Value fastDivide(Value x, Reciprocal m, boolean remainder) {
        String wide = temporary("sext " + x.typed() + " to i64");
        String product = temporary("mul i64 " + wide + ", " + m.factor());
        String q = temporary("trunc i64 " + temporary("ashr i64 " + product + ", " + m.shift()) + " to i32");
        String mask = temporary("ashr " + x.typed() + ", 31");
        if (!remainder) {
            // Round toward zero and restore the divisor's sign
            String quotient = temporary("sub i32 " + q + ", " + mask);
            String signed = temporary("xor i32 " + quotient + ", " + m.sign());
            return new Value(INT, temporary("sub i32 " + signed + ", " + m.sign()));
        }
        // Correct the dividend in parallel with the product
        String correction = temporary("and i32 " + mask + ", " + m.divisor());
        String adjusted = temporary("sub " + x.typed() + ", " + correction);
        String multiple = temporary("mul i32 " + q + ", " + m.divisor());
        return new Value(INT, temporary("sub i32 " + adjusted + ", " + multiple));
    }

    // Move invariant work before the loop
    private void hoist(ParseTree node, Set<String> written) {
        // Leave inner loops to their visitor
        if (node instanceof Splc.WhileStatementContext) return;
        // Prefer the largest invariant expression
        if (node instanceof Splc.ExpressionContext e && e.getChildCount() > 1 && invariant(e, written)) {
            // Reuse the result by parse node
            hoisted.put(e, emitValue(e));
            return;
        }
        // Search smaller subexpressions otherwise
        for (int i = 0; i < node.getChildCount(); i++) hoist(node.getChild(i), written);
    }

    // 3.7 Prove bounds stable
    // Collect names in the loop limit
    private boolean boundNames(Splc.ExpressionContext e, Set<String> names) {
        if (e.Number() != null) return true;
        // Track names that must stay fixed
        if (e.Identifier() != null) {
            // Accept direct integer references only
            if (e.getChildCount() != 1 || lookup(e.getText()).type() != INT) return false;
            names.add(e.getText());
            return true;
        }
        // Restrict bound calculations to safe arithmetic
        if (e.LPAREN() == null && e.PLUS() == null && e.MINUS() == null && e.MUL() == null) return false;
        return e.expression().stream().allMatch(child -> boundNames(child, names));
    }

    // Protect loop bounds and index
    private boolean stableBounds(ParseTree node, Set<String> names, boolean globals) {
        // Calls can modify global bounds
        if (globals && node instanceof Splc.ExpressionContext e && e.LPAREN() != null && e.Identifier() != null) return false;
        // Batch innermost loops only
        if (node instanceof Splc.WhileStatementContext) return false;
        // Reject shadowing and local aggregates
        if (node instanceof Splc.VariableDeclContext v) {
            return v.type().INT() != null && v.arrayDimension().isEmpty() && !names.contains(v.Identifier().getText());
        }
        // Check each assignment destination
        if (node instanceof Splc.ExpressionContext e && e.ASSIGN() != null) {
            var dest = e.expression(0);
            // Reject hidden or repeated index changes
            if (dest.LPAREN() != null || names.contains(dest.getText())) return false;
        }
        // Inspect every nested statement
        for (int i = 0; i < node.getChildCount(); i++) {
            if (!stableBounds(node.getChild(i), names, globals)) return false;
        }
        return true;
    }

    // 3.8 Recognize counted loops
    // Index, limit, comparison and signed step
    private record Batch(Splc.ExpressionContext index, Splc.ExpressionContext limit, String op, int step) {}

    // Recognize a counted loop
    private Batch batchPlan(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var block = loop.block();
        // Cap expansion by body size
        if (block.getSourceInterval().length() > MAX_LOOP_TOKENS) return null;
        // Require an ordered or unequal test
        if (test.LT() == null && test.LE() == null && test.GT() == null && test.GE() == null && test.NEQ() == null) return null;
        // Try either operand as the index
        for (int side = 0; side < 2; side++) {
            var index = inner(test.expression(side));
            // Treat the other operand as the limit
            var limit = test.expression(1 - side);
            // Require a direct integer index
            if (index.Identifier() == null || index.getChildCount() != 1 || lookup(index.getText()).type() != INT) continue;
            Set<String> names = new HashSet<>();
            // Keep the limit independent of the index
            if (!boundNames(limit, names) || !names.add(index.getText())) continue;
            // Normalize the comparison direction
            boolean up = (test.LT() != null || test.LE() != null) == (side == 0);
            // Detect globally visible loop inputs
            boolean globals = names.stream().anyMatch(n -> !lookup(n).privateScalar());
            // Zero marks an index with no update yet
            int step = 0;
            boolean safe = true;
            // Find one unconditional index update
            for (var s : block.statement()) {
                var e = s.expressionStatement() == null ? null : s.expressionStatement().expression();
                // Both arms advance the same counter after the array write
                var branch = s.ifStatement();
                if (branch != null && block.statement().size() == 1 && branch.block(0).statement().size() == 2
                        && sharedWrite(branch) == 0 && stableBounds(branch.expression(), names, globals)) {
                    e = laneWrite(branch.block(0).statement(1));
                }
                // Check for a single counter update
                if (e != null && e.ASSIGN() != null && e.expression(0).getText().equals(index.getText())) {
                    // Inspect the increment expression
                    var rhs = inner(e.expression(1));
                    // Infer direction for unequal bounds
                    if (test.NEQ() != null) up = rhs.PLUS() != null;
                    // Require one consistent step
                    if (step != 0 || (up ? rhs.PLUS() : rhs.MINUS()) == null || rhs.expression().size() != 2) return null;
                    // Accept the constant on either side
                    int pos = up && rhs.expression(0).Number() != null ? 1 : 0;
                    if (!rhs.expression(pos).getText().equals(index.getText()) || rhs.expression(1 - pos).Number() == null) return null;
                    // Check the literal before parsing its magnitude
                    String stride = rhs.expression(1 - pos).getText();
                    // Reject zero or oversized strides
                    if (stride.length() > 9 || stride.equals("0")) return null;
                    // Keep descending steps negative
                    step = (up ? 1 : -1) * Integer.parseInt(stride);
                } else if (!stableBounds(s, names, globals)) {
                    // Fall back on unstable bounds
                    safe = false;
                    break;
                }
            }
            // Require an actual induction step
            if (safe && step != 0) {
                // Preserve strict or inclusive bounds
                String op = (up ? "<" : ">") + (test.LE() != null || test.GE() != null ? "=" : "");
                return new Batch(index, limit, binaryOpcode(op), step);
            }
        }
        return null;
    }

    // 3.9 Unroll and guard a batch
    // Expand short loops with known limits
    private boolean expandShortLoop(Batch plan, Splc.BlockContext body) {
        // Read both endpoints before expansion
        String start = emitValue(plan.index()).operand();
        String limit = emitValue(plan.limit()).operand();
        // Require compile-time integer endpoints
        if (!start.matches("-?[0-9]{1,10}") || !limit.matches("-?[0-9]{1,10}")) return false;
        // Interpret operands as signed 32-bit values
        long first = (int) Long.parseLong(start);
        long stop = (int) Long.parseLong(limit);
        // Measure distance in the loop direction
        long span = plan.step() > 0 ? stop - first : first - stop;
        // Include the endpoint for inclusive tests
        if (plan.op().endsWith("e")) span++;
        long step = Math.abs(plan.step());
        // Round up to whole iterations
        long trips = Math.max(0, (span + step - 1) / step);
        // Check the final index for overflow
        long exit = first + trips * plan.step();
        // Limit full expansion to twelve iterations
        if (trips > 12 || exit < Integer.MIN_VALUE || exit > Integer.MAX_VALUE) return false;
        // Emit each iteration in source order
        for (int k = 0; k < trips; k++) visit(body);
        return true;
    }

    // Test the entire batch at once
    private void batchTest(Batch plan, String batch, String tail, int count) {
        // Widen before computing the last index
        String index = temporary("sext " + emitValue(plan.index()).typed() + " to i64");
        String limit = temporary("sext " + emitValue(plan.limit()).typed() + " to i64");
        // Signed span across the batch
        batchSpan = (long) plan.step() * (count - 1);
        String last = temporary("add i64 " + index + ", " + batchSpan);
        // Check any read that the scalar branch could skip
        String complete = temporary(plan.op() + " i64 " + last + ", " + limit);
        if (guardedLength > 0 && guardedLength < Long.MAX_VALUE) {
            String fits = guardedLength < count ? "false"
                    : temporary("icmp ule i64 " + index + ", " + (guardedLength - count));
            complete = temporary("and i1 " + complete + ", " + fits);
        }
        // The final lane can overwrite the fixed column
        if (fixedColumn != null) {
            String column = temporary("freeze " + emitValue(fixedColumn).typed());
            String distance = temporary("sub i32 " + column + ", " + emitValue(plan.index()).operand());
            String clear = temporary("icmp uge i32 " + distance + ", " + (count - 1));
            complete = temporary("and i1 " + complete + ", " + clear);
        }
        // Keep partial or uncertain groups on the fallback path
        branch(complete, batch, tail);
    }

    // 4. Eight-lane vectorization
    // Loop-local initializer expressions
    private final Map<String, Splc.ExpressionContext> laneTemps = new HashMap<>();
    // A temporary declared outside the loop survives the last batch
    private String liveTemp;
    // Values shared across all eight lanes
    private final Set<Splc.ExpressionContext> broadcasts = new HashSet<>();
    // Array destination for packed stores
    private Splc.ExpressionContext laneTarget;
    // Fixed column read from the destination array
    private Splc.ExpressionContext fixedColumn;
    // Induction variable name
    private String laneIndex;
    // Offset for a leading index update
    private int laneShift;
    // Positive spacing between adjacent lanes
    private int laneStep;
    // Reads requiring separate addresses
    private final Set<Splc.ExpressionContext> gather = new HashSet<>();
    // Packed arguments during helper expansion
    private Map<String, String> laneArgs;
    // Shortest array read on a conditional path
    private long guardedLength;

    // 4.1 Check consecutive accesses
    // Recognize an index plus invariant offsets
    private boolean linearIndex(Splc.ExpressionContext e, String i, Set<String> changing) {
        e = inner(e);
        // Stop at the induction variable
        if (e.getChildCount() == 1) return e.getText().equals(i);
        // Reject nonlinear index arithmetic
        if (e.expression().size() != 2 || e.PLUS() == null && e.MINUS() == null) return false;
        var a = e.expression(0);
        var b = e.expression(1);
        // Allow either order for addition
        return linearIndex(a, i, changing) && invariant(b, changing)
                || e.PLUS() != null && linearIndex(b, i, changing) && invariant(a, changing);
    }

    // Find the source array and access pattern
    private String contiguous(Splc.ExpressionContext e, String i, String acc) {
        // Exclude indices depending on local temporaries
        if (!laneTemps.isEmpty() && Trees.findAllTokenNodes(e, Splc.Identifier).stream()
                .anyMatch(t -> laneTemps.containsKey(t.getText()))) return null;
        // Separate the subscript from the base
        var sub = e.expression(1);

        var base = e.expression(0);
        // Allow a fixed row in two dimensions
        if (base.LBRACK() != null && invariant(base.expression(1), Set.of(i, acc))) base = base.expression(0);
        // Require a direct array base
        if (base.getChildCount() != 1) return null;
        // Distinguish sequential and repeated reads
        if (!linearIndex(sub, i, Set.of(i, acc))) {
            // Never broadcast a store destination
            if (e == laneTarget || !invariant(e.expression(1), Set.of(i, acc))) return null;
            // Mark one read for all lanes
            broadcasts.add(e);
        }
        return base.getText();
    }

    // 4.2 Check vector helpers
    // Only comparisons with safe, independent arguments
    private boolean lanePredicate(Splc.ExpressionContext e) {
        e = inner(e);
        if (comparison(e)) return e.expression().stream().allMatch(this::simpleValue);
        // Reject logic with unverified operands
        if (e.AND() == null && e.OR() == null && e.NOT() == null) return false;
        return e.expression().stream().allMatch(this::lanePredicate);
    }

    // Check helpers before vectorization
    private boolean laneFunction(Splc.FunctionDefContext f) {
        return scalarHelper(f, true);
    }

    // Distinguish eager lanes from cached scalar calls
    private boolean scalarHelper(Splc.FunctionDefContext f, boolean eager) {
        // Only inline integer arguments here
        if (f == null || functions.get(f.Identifier().getText()).parameters().stream().anyMatch(t -> t != INT)) return false;
        Set<String> names = new HashSet<>();
        // Track names available inside the helper
        for (var p : f.parameterList().parameter()) names.add(p.variableDecl().Identifier().getText());
        var body = f.block().statement();
        // Cached calls keep the original short-circuit order
        if (!eager && body.size() == 1 && body.get(0).returnStatement() != null) {
            // Check the complete return expression
            for (var node : Trees.findAllRuleNodes(f.block(), Splc.RULE_expression)) {
                var e = (Splc.ExpressionContext) node;
                // Exclude mutation, nested calls and free variables
                if (e.ASSIGN() != null || e.Identifier() != null
                        && (e.LPAREN() != null || !names.contains(e.Identifier().getText()))) return false;
            }
            return true;
        }
        // Check both alternatives for eager evaluation
        if (inlineReturns(f.block())) {
            // Require safe tests and local inputs
            return body.get(0).ifStatement().expression().expression().stream().allMatch(this::simpleValue)
                    && returnsValue(alternate(f.block()))
                    && Trees.findAllTokenNodes(f.block(), Splc.Identifier).stream().allMatch(t -> names.contains(t.getText()));
        }
        // Straight-line helpers end with a return
        if (body.get(body.size() - 1).returnStatement() == null) return false;
        // Check each local initializer in order
        for (int i = 0; i < body.size() - 1; i++) {
            var v = body.get(i).localVarDef();
            // Only expand safe local initializers
            if (v == null || v.expression() == null || !simpleValue(v.expression())) return false;
            String name = v.variableDecl().Identifier().getText();
            // Reject unknown names and shadowing
            if (!Trees.findAllTokenNodes(v.expression(), Splc.Identifier).stream().allMatch(t -> names.contains(t.getText()))
                    || !names.add(name)) return false;
        }
        // Require a safe final expression
        var result = body.get(body.size() - 1).returnStatement().expression();
        if (!simpleValue(result) && !lanePredicate(result)) return false;
        // Exclude references to global state
        return Trees.findAllTokenNodes(f.block(), Splc.Identifier).stream().allMatch(t -> names.contains(t.getText()));
    }

    // 4.3 Validate operands and aliases
    // Require a known positive divisor
    private boolean laneDivisor(Splc.ExpressionContext e) {
        e = inner(e);
        // Accept a positive literal
        if (e.Number() != null) return e.getText().matches("[1-9][0-9]{0,8}");
        // Reject lane-dependent divisors
        if (e.getChildCount() != 1 || laneTemps.containsKey(e.getText())) return false;
        // Look up an unchanged constant
        Value fixed = constants.get(lookup(e.getText()).pointer());
        if (fixed != null) return fixed.operand().matches("[1-9][0-9]{0,8}");
        // A varying divisor cannot share a reciprocal
        if (!lookup(e.getText()).privateScalar() || writtenNames.contains(e.getText())) return false;
        // Prepare this divisor once before the loop
        divisors.put(e.getText(), e);
        return true;
    }

    // Check independence before packing values
    private boolean laneInput(Splc.ExpressionContext e, String i, String acc) {
        e = inner(e);
        // Validate logical expressions in evaluation order
        if (e.AND() != null || e.OR() != null || e.NOT() != null) {
            return laneTest(e, firstTest(e), i, acc);
        }
        // Exclude the accumulator from contributions
        if (e.getChildCount() == 1) return !e.getText().equals(acc);
        // Preserve unary signs
        if (e.expression().size() == 1 && (e.PLUS() != null || e.MINUS() != null)) return laneInput(e.expression(0), i, acc);
        // Check the helper and each argument
        if (e.Identifier() != null && e.argumentList() != null) {
            return laneFunction(smallFunctions.get(e.Identifier().getText()))
                    && e.argumentList().expression().stream().allMatch(x -> laneInput(x, i, acc));
        }
        // A split field is a contiguous integer array
        if (e.DOT() != null) {
            var row = e.expression(0);
            // Read adjacent rows from the same field
            return laneTarget == null && laneStep == 1 && row.LBRACK() != null
                    && splitRecords.contains(row.expression(0).getText()) && row.expression(1).getText().equals(i);
        }
        // Classify array reads
        if (e.LBRACK() != null) {
            // Packed 16-bit reads require consecutive elements
            if (laneStep != 1 && compact.contains(e.expression(0).getText())) return false;
            String source = contiguous(e, i, acc);
            // Allow doubled stride or a repeated read
            if (laneTarget == null && source != null && (laneStep == 2 || broadcasts.contains(e))) return true;
            // Gather only for read-only reductions
            // A read-only table indexed by a contiguous stream
            var sub = inner(e.expression(1));
            boolean indirect = e.expression(0).getChildCount() == 1 && sub.LBRACK() != null
                    && sub.expression(0).getChildCount() == 1 && sub.expression(1).getText().equals(i)
                    && laneStep == 1 && lookup(e.expression(0).getText()).type().element() == INT;
            // A computed subscript can itself be evaluated in eight lanes
            if (laneTarget == null && source == null && laneStep == 1 && e.expression(0).getChildCount() == 1) {
                Address table = lookup(e.expression(0).getText());
                long n = table.type().length();
                if (table.type().element() == INT && !table.pointer().startsWith("%arg")
                        && (n == 8 || n == 16 || n >= 32 && n < PREFETCH_SIZE)) {
                    // A scalar field is not a vector of indices
                    if (!laneInput(sub, i, acc)) return false;
                    gather.add(e);
                    return true;
                }
            }
            // Exclude writes and loop-carried dependencies
            if (laneTarget == null && (source == null || laneStep != 1) && (simpleLocation(e) || indirect)
                    && Trees.findAllTokenNodes(e, Splc.Identifier).stream().noneMatch(t ->
                    t.getText().equals(acc) || laneTemps.containsKey(t.getText()))) {
                // Collect scattered elements individually
                gather.add(e);
                return true;
            }
            // Stores need consecutive elements
            if (source == null || laneStep != 1) return false;
            if (laneTarget == null) return true;
            // Same-column reads do not cross iterations
            if (source.equals(acc)) {
                String column = laneTarget.expression(1).getText();
                if (column.equals(e.expression(1).getText())) return true;
                // One invariant column can split a forward scan
                if (guardedLength == 0 || laneShift != 0 || !column.equals(i) || !broadcasts.contains(e)
                        || fixedColumn != null && !fixedColumn.getText().equals(sub.getText())) return false;
                fixedColumn = sub;
                return true;
            }
            // Distinct nonparameter arrays cannot overlap
            if (!lookup(acc).pointer().startsWith("%arg") && !lookup(source).pointer().startsWith("%arg")) return true;
            // Require matching indices for possible aliases
            return !broadcasts.contains(e) && e.expression(0).getChildCount() == 1
                    && laneTarget.expression(0).getChildCount() == 1
                    && e.expression(1).getText().equals(laneTarget.expression(1).getText());
        }
        // Expand small constant powers
        if (e.POW() != null && e.expression(1).getText().matches("[1-9]")) {
            return laneInput(e.expression(0), i, acc);
        }
        // Require safe division in every lane
        if ((e.DIV() != null || e.MOD() != null) && !inner(e.expression(1)).getText().equals(i)
                && !inner(e.expression(1)).getText().equals(acc) && laneDivisor(e.expression(1))) {
            return laneInput(e.expression(0), i, acc);
        }
        // Allow only arithmetic or comparisons
        boolean arithmetic = e.PLUS() != null || e.MINUS() != null || e.MUL() != null;
        if (e.expression().size() != 2 || (!arithmetic && !comparison(e))) return false;
        // Check both subtrees recursively
        return e.expression().stream().allMatch(x -> laneInput(x, i, acc));
    }

    // 4.4 Broadcast and inline
    // Repeat an integer across eight lanes
    private String splat(String n) {
        return "<i32 " + n + (", i32 " + n).repeat(7) + ">";
    }

    // Broadcast a runtime value
    private String broadcast(Value value) {
        // Fill the first lane
        String x = temporary("insertelement " + LANES + "poison, " + value.typed() + ", i32 0");
        // Copy lane zero into every position
        return temporary("shufflevector " + LANES + x + ", " + LANES + "poison, " + LANES + "zeroinitializer");
    }

    // Inline a helper on packed values
    private String laneCall(Splc.ExpressionContext e) {
        var f = smallFunctions.get(e.Identifier().getText());
        // Map each parameter to its vector operand
        var args = new HashMap<String, String>();
        int k = 0;
        // Evaluate arguments in the caller
        for (var p : f.parameterList().parameter()) {
            args.put(p.variableDecl().Identifier().getText(), emitLanes(e.argumentList().expression(k++), null));
        }
        // Switch to the helper's bindings
        laneArgs = args;
        var body = f.block().statement();
        String result;
        // Handle two safe return values
        if (inlineReturns(f.block())) {
            var test = body.get(0).ifStatement();
            // Build one condition bit per lane
            String mask = temporary("trunc " + LANES + emitLanes(test.expression(), null) + " to <8 x i1>");
            // Evaluate both proven-safe expressions
            String a = emitLanes(test.block(0).statement(0).returnStatement().expression(), null);
            String b = emitLanes(alternate(f.block()).returnStatement().expression(), null);
            // Select the matching result per lane
            result = temporary("select <8 x i1> " + mask + ", " + LANES + a + ", " + LANES + b);
        } else {
            // Bind local expressions in declaration order
            for (int i = 0; i < body.size() - 1; i++) {
                var v = body.get(i).localVarDef();
                // Later initializers can read earlier locals
                args.put(v.variableDecl().Identifier().getText(), emitLanes(v.expression(), null));
            }
            // Evaluate the helper's final return
            result = emitLanes(body.get(body.size() - 1).returnStatement().expression(), null);
        }
        // Restore normal expression lookup
        laneArgs = null;
        return result;
    }

    // 4.5 Build lane indices
    // Build indices or their remainders
    private String laneIndices(int divisor) {
        // Locate the current eight-element group
        String current = blockValues.get(lookup(laneIndex).pointer()).operand();
        // Recover its offset within the batch
        int start = offsets.getOrDefault(current, new Offset(batchIndex, 0)).amount();
        // Share the original batch index
        Value base = new Value(INT, batchIndex);
        var steps = new StringJoiner(", ", "<", ">");
        // Apply the stride to each lane
        for (int k = 0; k < 8; k++) {
            int step = start + k * laneStep;
            // Reduce constant offsets at compile time
            steps.add("i32 " + (divisor == 0 ? step : step % divisor));
        }
        // Zero requests unmodified indices
        if (divisor == 0) return temporary("add " + LANES + broadcast(base) + ", " + steps);
        // Compute one remainder per batch
        String first = broadcast(divideByConstant(base, divisor, true));
        // Add each lane's reduced offset
        String sum = temporary("add " + LANES + first + ", " + steps);
        String bound = splat(Integer.toString(divisor));
        // The sum stays below twice the divisor
        String fits = temporary("icmp ult " + LANES + sum + ", " + bound);
        // One subtraction suffices
        String wrapped = temporary("sub " + LANES + sum + ", " + bound);
        // Wrap only lanes past the bound
        return temporary("select <8 x i1> " + fits + ", " + LANES + sum + ", " + LANES + wrapped);
    }

    // 4.6 Emit packed arithmetic
    // Convert every nonzero lane to one
    private String laneBit(Splc.ExpressionContext e, String value) {
        e = inner(e);
        if (comparison(e) || e.NOT() != null || e.AND() != null || e.OR() != null) return value;
        String mask = temporary("icmp ne " + LANES + value + ", zeroinitializer");
        return temporary("zext <8 x i1> " + mask + " to <8 x i32>");
    }

    // Evaluate eight iterations together
    private String emitLanes(Splc.ExpressionContext e, Splc.ExpressionContext seed) {
        e = inner(e);
        // Replace the accumulator with zero
        if (e == seed) return "zeroinitializer";
        // Expand eligible helper calls
        if (e.Identifier() != null && e.argumentList() != null) return laneCall(e);
        // Use the helper's packed bindings
        if (laneArgs != null && e.Identifier() != null) return laneArgs.get(e.getText());
        // Gather scattered reads individually
        if (gather.contains(e)) {
            var index = lookup(laneIndex);
            // Preserve the group's starting index
            Value base = blockValues.get(index.pointer());
            // Try a table shuffle or a hardware gather first
            String packed = registerLookup(e);
            if (packed != null) return packed;
            // Fill every lane before using the result
            String v = "poison";
            // Visit each required element
            for (int k = 0; k < 8; k++) {
                store(index, addConstant(base.operand(), k * laneStep));
                // Insert the scalar into its lane
                v = temporary("insertelement " + LANES + v + ", " + emitValue(e).typed() + ", i32 " + k);
            }
            // Restore the index after gathering
            store(index, base);
            return v;
        }
        // Load consecutive integers together
        if ((e.LBRACK() != null || e.DOT() != null) && !broadcasts.contains(e)) {
            Address location = emitAddress(e);
            String p = location.pointer();
            // Widen compact elements before arithmetic
            if (location.type() == SHORT) {
                String v = temporary("load <8 x i16>, ptr " + p + ", align 2");
                // Preserve the sign of each 16-bit value
                return temporary("sext <8 x i16> " + v + " to <8 x i32>");
            }
            // Require only scalar alignment
            String lo = temporary("load <8 x i32>, ptr " + p + ", align 4");
            // Unit stride needs one load
            if (laneStep != 2) return lo;
            // Overlap loads to stop at offset 14
            String q = temporary("getelementptr i32, ptr " + p + ", i32 7");
            String hi = temporary("load <8 x i32>, ptr " + q + ", align 4");
            // Keep even offsets through fourteen
            return temporary("shufflevector " + LANES + lo + ", " + LANES + hi + ", " + LANES
                    + "<i32 0, i32 2, i32 4, i32 6, i32 9, i32 11, i32 13, i32 15>");
        }
        // Broadcast values shared by all lanes
        if (e.getChildCount() == 1 || broadcasts.contains(e)) {
            // Repeat an immediate directly
            if (e.Number() != null) return splat(e.getText());
            var init = laneTemps.get(e.getText());
            // Expand a loop-local initializer
            if (init != null) return emitLanes(init, seed);
            Value value = emitValue(e);
            // Reuse a known integer literal
            if (value.operand().matches("-?[0-9]{1,10}")) return splat(value.operand());
            // Vary only the induction variable
            return e.getText().equals(laneIndex) ? laneIndices(0) : broadcast(value);
        }
        // Share remainders for nonnegative indices
        if (nonnegativeIndex && laneArgs == null && e.MOD() != null
                && inner(e.expression(0)).getText().equals(laneIndex)
                && e.expression(1).getText().matches("[1-9][0-9]{0,8}")) {
            int d = Integer.parseInt(e.expression(1).getText());
            // Leave powers of two to vector arithmetic
            if (Integer.bitCount(d) > 1) return laneIndices(d);
        }
        // Compute the left operand first
        String a = emitLanes(e.expression(0), seed);
        // Reuse exponentiation by squaring
        if (e.POW() != null) return power(a, Integer.parseInt(e.expression(1).getText()), LANES);
        // Flip a normalized Boolean
        if (e.NOT() != null) return temporary("xor " + LANES + laneBit(e.expression(0), a) + ", " + splat("1"));
        // Preserve unary plus or negate
        if (e.expression().size() == 1) return e.PLUS() != null ? a : temporary("sub " + LANES + "zeroinitializer, " + a);

        // Evaluate the second packed operand
        if (laneArgs == null && (e.DIV() != null || e.MOD() != null)) {
            // Known nonnegative lanes need no sign correction
            String divisor = inner(e.expression(1)).getText();
            if (divisor.matches("[1-9][0-9]{0,8}")) {
                int d = Integer.parseInt(divisor);
                // Prove the maximum dividend across all lanes
                long bound = range(e.expression(0), "", -1);
                // Below d, the quotient is zero and the remainder is x
                if (bound >= 0 && bound < d) return e.MOD() != null ? a : "zeroinitializer";
                if (bound >= 0 && Integer.bitCount(d) == 1) {
                    // Count low bits in a power-of-two divisor
                    int mask = d - 1, shift = Integer.numberOfTrailingZeros(d);
                    // Keep low bits for %, shift them away for /
                    String op = e.MOD() != null ? "and " : "lshr ";
                    return temporary(op + LANES + a + ", " + splat(Integer.toString(e.MOD() != null ? mask : shift)));
                }
            }
            // Try a precomputed reciprocal for runtime divisors
            Scale scale = scales.get(divisor);
            if (scale != null) return laneDivide(a, scale, e.MOD() != null);
        }
        String b = emitLanes(e.expression(1), seed);
        // Combine validated Boolean lanes
        if (e.OR() != null || e.AND() != null) {
            return temporary((e.OR() != null ? "or " : "and ") + LANES
                    + laneBit(e.expression(0), a) + ", " + laneBit(e.expression(1), b));
        }
        // Drop addition of a zero seed
        if (a.equals("zeroinitializer") && e.PLUS() != null) return b;
        // Apply the source operator per lane
        String op = temporary(binaryOpcode(e.getChild(1).getText()) + " " + LANES + a + ", " + b);
        // Extend each comparison bit to i32
        return comparison(e) ? temporary("zext <8 x i1> " + op + " to <8 x i32>") : op;
    }

    // 4.7 Plan sums and comparisons
    // Find the first unconditional comparison
    private Splc.ExpressionContext firstTest(Splc.ExpressionContext e) {
        // Follow the left side through logical operators
        while (e.AND() != null || e.OR() != null || e.NOT() != null) e = inner(e.expression(0));
        return e;
    }

    // Prove bounds once per batch for guarded reads
    private boolean safeLane(Splc.ExpressionContext e, List<String> seen) {
        if (simpleValue(e, seen)) return true;
        if (guardedLength == 0 || laneShift != 0) return false;
        e = inner(e);
        // Only direct, same-index loads with known storage
        if (e.LBRACK() != null && e.expression(0).getChildCount() == 1 && e.expression(1).getText().equals(laneIndex)) {
            Address a = lookup(e.expression(0).getText());
            if (a.pointer().startsWith("%arg") || a.type().element() != INT || a.type().length() < 8) return false;
            guardedLength = Math.min(guardedLength, a.type().length());
            return true;
        }
        // The vector reciprocal already guards a zero divisor
        if ((e.DIV() != null || e.MOD() != null) && divisors.containsKey(inner(e.expression(1)).getText()))
            return safeLane(e.expression(0), seen);
        // No speculative calls or other divisions
        return (e.PLUS() != null || e.MINUS() != null || e.MUL() != null)
                && e.expression().stream().allMatch(x -> safeLane(x, seen));
    }

    // Check every part of a packed condition
    private boolean laneTest(Splc.ExpressionContext e, Splc.ExpressionContext first, String i, String acc) {
        e = inner(e);
        // Inspect nested logical expressions
        if (e.NOT() != null || e.AND() != null || e.OR() != null) {
            return e.expression().stream().allMatch(x -> laneTest(x, first, i, acc));
        }
        // Only the leftmost operand is always evaluated
        if (!laneInput(e, i, acc)) return false;
        if (e == first) return true;
        var reads = stableReads(first);
        return comparison(e) ? e.expression().stream().allMatch(x -> safeLane(x, reads)) : safeLane(e, reads);
    }

    // Combine partial results
    private String reduce(String op, String type, String a, String b) {
        // Sum by default
        if (op == null) return temporary("add " + type + a + ", " + b);
        // Compare candidates for minimum or maximum
        String comparison = temporary(op + " " + type + a + ", " + b);
        // Match the mask to the operand width
        String mask = type.equals(LANES) ? "<8 x i1> " : "i1 ";
        // Keep one winner per element
        return temporary("select " + mask + comparison + ", " + type + a + ", " + type + b);
    }

    // Seed represents the original accumulator
    private record LaneTerm(Splc.ExpressionContext expression, Splc.ExpressionContext seed) {}
    // Describe one update and both alternatives
    private record LanePlan(Splc.ExpressionContext update, List<LaneTerm> terms, String op,
            Splc.ExpressionContext flag, LaneTerm other) {}

    // Separate each iteration's contribution
    private LaneTerm sumTerm(Splc.ExpressionContext rhs, String i, String acc) {
        var seed = inner(rhs);
        // Accept the accumulator on the right
        if (seed.PLUS() != null && seed.expression().size() == 2 && inner(seed.expression(1)).getText().equals(acc)) {
            // Reject a second accumulator dependency
            if (!laneInput(seed.expression(0), i, acc)) return null;
            seed = inner(seed.expression(1));
        }
        // Walk the addition and subtraction chain
        while ((seed.PLUS() != null || seed.MINUS() != null) && seed.expression().size() == 2) {
            // Check each independent right operand
            if (!laneInput(seed.expression(1), i, acc)) return null;
            seed = inner(seed.expression(0));
        }
        // Require exactly the original accumulator
        return seed.getText().equals(acc) ? new LaneTerm(rhs, seed) : null;
    }

    // Match a write to this destination
    private boolean updates(Splc.StatementContext s, String name) {
        if (s.expressionStatement() == null) return false;
        var e = s.expressionStatement().expression();
        // Match a direct assignment to this name
        return e.ASSIGN() != null && e.expression(0).getText().equals(name);
    }

    // Check a fixed accumulator cell
    private boolean fixedCell(Splc.ExpressionContext update, String name) {
        var target = update.expression(0);
        // Reject index changes and possible aliases
        return simpleLocation(target)
                && Trees.findAllTokenNodes(target, Splc.Identifier).stream().noneMatch(t -> t.getText().equals(laneIndex))
                && Trees.findAllTokenNodes(update, Splc.Identifier).stream().filter(t -> t.getText().equals(name)).count() == 2
                && scopes.stream().flatMap(scope -> scope.values().stream()).noneMatch(a -> a.pointer().startsWith("%arg"));
    }

    // Plan independent scalar sums
    private List<LanePlan> parallelSums(Splc.BlockContext body, List<Splc.StatementContext> writes,
                                        Splc.IfStatementContext test) {
        // Collect optional else assignments
        List<Splc.StatementContext> others = test != null && test.ELSE() != null ? test.block(1).statement() : List.of();
        // Track how many writes are accounted for
        int matched = 0;
        List<LanePlan> plans = new ArrayList<>();
        // Check each accumulator separately
        for (var w : writes) {
            if (w.expressionStatement() == null) return null;
            var e = w.expressionStatement().expression();
            // Require a direct scalar destination
            if (e.ASSIGN() == null || e.expression(0).getChildCount() != 1) return null;
            String dest = e.expression(0).getText();
            // Exclude the index and local temporaries
            if (dest.equals(laneIndex) || laneTemps.containsKey(dest)) return null;
            // Count reads and writes across all branches
            long uses = Trees.findAllTokenNodes(body, Splc.Identifier).stream().filter(t -> t.getText().equals(dest)).count();
            // Match alternatives by name, regardless of order
            var alternative = others.stream().filter(s -> updates(s, dest)).findFirst().orElse(null);
            if (alternative != null) matched++;
            // One read and one write per arm
            if (uses != (alternative == null ? 2 : 4)) return null;
            // Check both contributions
            var p = planUpdate(e, test, new ArrayList<>(), false, dest, alternative);
            // Keep paired sums independent
            if (p == null || p.op() != null) return null;
            plans.add(p);
        }
        // Reject unmatched side effects
        return matched == others.size() ? plans : null;
    }

    // 4.8 Select a vector plan
    // Locate a direct or guarded assignment
    private Splc.ExpressionContext laneWrite(Splc.StatementContext statement) {
        if (statement.ifStatement() != null) {
            // Take the first guarded write
            var actions = statement.ifStatement().block(0).statement();
            // Handle at most two updates together
            if (actions.isEmpty() || actions.size() > 2) return null;
            statement = actions.get(0);
        }
        // Require an expression statement
        if (statement.expressionStatement() == null) return null;
        var e = statement.expressionStatement().expression();
        // Leave other expressions on the scalar path
        return e.ASSIGN() == null ? null : e;
    }
    // Group writes that touch exactly one position per iteration
    private List<LanePlan> pointwise(List<Splc.StatementContext> work) {
        List<LanePlan> plans = new ArrayList<>();
        boolean readsArray = false;
        for (var s : work) {
            var update = laneWrite(s);
            if (update == null || s.ifStatement() != null) return null;
            // Exclude shifted reads and possible parameter aliases
            for (var node : Trees.findAllRuleNodes(update, Splc.RULE_expression)) {
                var e = (Splc.ExpressionContext) node;
                if (e.LBRACK() == null) continue;
                if (e != update.expression(0)) readsArray = true;
                var base = e.expression(0);
                if (base.getChildCount() != 1 || !e.expression(1).getText().equals(laneIndex)
                        || lookup(base.getText()).pointer().startsWith("%arg")) return null;
            }
            // Keep statement order, including reads of earlier writes
            laneTarget = update.expression(0);
            if (laneTarget.LBRACK() == null) return null;
            String dest = laneTarget.expression(0).getText();
            var plan = planUpdate(update, null, new ArrayList<>(), false, dest, null);
            if (plan == null) return null;
            plans.add(plan);
        }
        // Leave simple initialization loops alone
        return readsArray ? plans : null;
    }


    // Plan the loop before emitting instructions
    private List<LanePlan> vectorPlan(Splc.BlockContext body, Batch plan) {
        // Discard the previous loop's operands
        laneTemps.clear();
        liveTemp = null;
        divisors.clear();
        scales.clear();
        // Clear broadcast and gather decisions
        broadcasts.clear();
        gather.clear();
        // Normalize stride magnitude
        laneStep = Math.abs(plan.step());
        laneTarget = null;
        // Record the source index
        String i = plan.index().getText();
        laneIndex = i;
        var work = body.statement();
        // Exclude one index update
        int last = work.size() - 1;
        // Bound the number of candidate statements
        if (last < 1 || last > 4) return null;
        // Locate a leading or trailing step
        boolean before = !updates(work.get(last), i);
        if (before && !updates(work.get(0), i)) return null;
        // Account for pre-increment or pre-decrement
        laneShift = before ? plan.step() : 0;
        // Isolate the work between index updates
        work = before ? work.subList(1, last + 1) : work.subList(0, last);
        // Several arrays indexed by the same counter
        if (last > 1 && work.stream().allMatch(s -> s.expressionStatement() != null
                && laneWrite(s) != null && laneWrite(s).expression(0).LBRACK() != null)) return pointwise(work);
        // Check two separately guarded sums
        if (last == 2 && work.stream().allMatch(s -> s.ifStatement() != null)) {
            List<LanePlan> pair = new ArrayList<>();
            // Analyze each condition independently
            for (var s : work) {
                var test = s.ifStatement();
                // Require one update per true branch
                if (test.block(0).statement().size() != 1) return null;
                var part = parallelSums(body, test.block(0).statement(), test);
                // Reject the pair if either fails
                if (part == null) return null;
                pair.addAll(part);
            }
            return pair;
        }
        // Look for a sum after a store
        LanePlan sumAfterStore = null;
        if (last == 2 && work.get(1).expressionStatement() != null) {
            // Identify the first write
            var write = laneWrite(work.get(0));
            // Require an indexed destination
            if (write != null && write.expression(0).LBRACK() != null) {
                var sum = work.get(1).expressionStatement().expression();
                // The sum needs a scalar target
                if (sum.ASSIGN() == null || sum.expression(0).getChildCount() != 1) return null;
                String name = sum.expression(0).getText();
                // The store must ignore the accumulator
                if (name.equals(i) || lookup(name).type() != INT || Trees.findAllTokenNodes(work.get(0), Splc.Identifier)
                        .stream().anyMatch(t -> t.getText().equals(name))) return null;
                var rhs = sum.expression(1);
                // Allow only the same array element
                if (!simpleValue(rhs, List.of(write.expression(0).getText()))) return null;
                // Check the accumulator's contribution
                var part = sumTerm(rhs, i, name);
                // Reject scattered or repeated reads
                if (part == null || !gather.isEmpty() || !broadcasts.isEmpty()) return null;
                // Schedule the sum after the store
                sumAfterStore = new LanePlan(sum, List.of(part), null, null, null);
                // Analyze the preceding write separately
                last--;
            }
        }
        // Find the main conditional or direct update
        var test = work.get(last - 1).ifStatement();
        var update = laneWrite(work.get(last - 1));
        // Fall back if no assignment matches
        if (update == null) return null;
        var target = update.expression(0);
        // Remember the exact array destination
        if (target.LBRACK() != null) laneTarget = target;
        var base = target;
        // Peel subscripts to find the base
        while (base.LBRACK() != null) base = base.expression(0);
        String dest = base.getText();
        // Reject indirect bases and index writes
        if (base.getChildCount() != 1 || dest.equals(i)) return null;
        List<LaneTerm> terms = new ArrayList<>();
        // Check preceding statements in source order
        for (int k = 0; k < last - 1; k++) {
            var s = work.get(k);
            // Combine contributions to the same sum
            if (test == null && laneTarget == null && updates(s, dest)) {
                var term = sumTerm(s.expressionStatement().expression().expression(1), i, dest);
                if (term == null) return null;
                // Keep each validated contribution
                terms.add(term);
                continue;
            }
            // A fresh assignment can serve as a local initializer
            if (k == 0 && last == 2 && s.expressionStatement() != null
                    && (test == null || test.block(0).statement().size() == 1)) {
                var set = laneWrite(s);
                if (set == null || set.expression(0).getChildCount() != 1) return null;
                String name = set.expression(0).getText();
                var rhs = set.expression(1);
                // Exclude reductions, aliases and self-dependencies
                if (!name.equals(dest) && lookup(name).privateScalar() && Trees.findAllTokenNodes(rhs, Splc.Identifier)
                        .stream().noneMatch(t -> t.getText().equals(name))) {
                    if (!laneInput(rhs, i, dest)) return null;
                    liveTemp = name;
                    laneTemps.put(name, rhs);
                    continue;
                }
            }
            // Try two independent final writes
            if (test == null && laneTarget == null && k == last - 2 && terms.isEmpty() && s.expressionStatement() != null) {
                return parallelSums(body, work.subList(k, last), null);
            }
            // Allow initialized local temporaries
            var decl = s.localVarDef();
            if (decl == null || decl.expression() == null) return null;
            String name = decl.variableDecl().Identifier().getText();
            // Prevent shadowing after earlier expressions
            if (laneTemps.containsKey(name) || k > 0 && scopes.stream().anyMatch(m -> m.containsKey(name))
                    || name.equals(dest) || Trees.findAllTokenNodes(decl.expression(), Splc.Identifier).stream()
                    .anyMatch(t -> t.getText().equals(name)) || !laneInput(decl.expression(), i, dest)) return null;
            // Save the initializer for lane expansion
            laneTemps.put(name, decl.expression());
        }
        // Split two writes under one condition
        if (test != null && test.block(0).statement().size() == 2) {
            return laneTarget == null ? parallelSums(body, test.block(0).statement(), test) : null;
        }
        // Locate an optional alternative
        Splc.StatementContext alternative = null;
        if (test != null && test.ELSE() != null) {
            // Accept one matching else assignment
            if (test.block(1).statement().size() != 1) return null;
            alternative = test.block(1).statement(0);
        }
        // Validate the main update
        var result = planUpdate(update, test, terms, last == 1, dest, alternative);
        // Require a real store before the sum
        if (result == null || sumAfterStore != null && laneTarget == null) return null;
        // Preserve store-before-read order
        return sumAfterStore == null ? List.of(result) : List.of(result, sumAfterStore);
    }

    // Classify stores, sums and extrema
    private LanePlan planUpdate(Splc.ExpressionContext update, Splc.IfStatementContext test,
                                List<LaneTerm> terms, boolean single, String dest, Splc.StatementContext alternative) {
        var target = update.expression(0);
        var rhs = update.expression(1);
        // Classify the update relative to the loop index
        String i = laneIndex;
        String op = null;
        // Check the destination element type
        if (laneTarget != null) {
            Type type = lookup(dest).type();
            // Descend through every array dimension
            for (var part = target; part.LBRACK() != null; part = part.expression(0)) type = type.element();
            if (type != INT) return null;
            // Accumulate into one stable cell
            if (test == null && single && fixedCell(update, dest)) {
                // Treat that cell as a scalar
                laneTarget = null;
                var term = sumTerm(rhs, i, target.getText());
                return term == null ? null : new LanePlan(update, List.of(term), null, null, null);
            }
            // Require consecutive independent stores
            if (laneStep != 1 || contiguous(target, i, "") == null || !laneInput(rhs, i, dest)) return null;
            // Keep the full value per element
            terms.add(new LaneTerm(rhs, null));
        } else {
            // Scalar reductions require integers
            if (lookup(dest).type() != INT) return null;
            // Recognize an additive update first
            var term = sumTerm(rhs, i, dest);
            if (term == null) {
                // Try a guarded minimum or maximum
                if (test == null || test.ELSE() != null || !laneInput(rhs, i, dest)) return null;
                var c = inner(test.expression());
                // Require an ordered comparison
                if (c.LT() == null && c.LE() == null && c.GT() == null && c.GE() == null) return null;
                // Identify the candidate side
                int side = c.expression(0).getText().equals(dest) ? 1 : 0;
                // Match the assigned candidate exactly
                if (!c.expression(1 - side).getText().equals(dest) || !c.expression(side).getText().equals(rhs.getText())) return null;
                // Normalize swapped comparison operands
                op = ((c.LT() != null || c.LE() != null) == (side == 0)) ? "icmp slt" : "icmp sgt";
                term = new LaneTerm(rhs, null);
                // The reduction now handles the condition
                test = null;
            }
            terms.add(term);
        }
        // Prepare an optional per-lane mask
        Splc.ExpressionContext flag = null;
        LaneTerm other = null;
        if (test != null) {
            // Strip parentheses around the guard
            flag = inner(test.expression());
            var first = firstTest(flag);
            // Preserve short-circuit safety
            if (!laneTest(flag, first, i, dest)) return null;
            // Reuse only unconditional reads
            var read = stableReads(first);
            // Never introduce a new guarded access
            if (!safeLane(rhs, read) || laneTarget != null && !read.contains(target.getText())) return null;
            if (alternative != null) {
                // Both paths must update the same target
                if (!updates(alternative, target.getText())) return null;
                var e = alternative.expressionStatement().expression().expression(1);
                // Check the false path independently
                if (!safeLane(e, read)) return null;
                // Extract its contribution or stored value
                if (laneTarget == null) other = sumTerm(e, i, dest);
                else if (laneInput(e, i, dest)) other = new LaneTerm(e, null);
                // Reject a branch that cannot be packed
                if (other == null) return null;
            } else if (laneTarget != null) {
                // Preserve untouched elements on false
                other = new LaneTerm(target, null);
            }
        }
        // Return the complete update plan
        return new LanePlan(update, terms, op, flag, other);
    }

    // 4.9 Emit and reduce one batch
    // Emit one packed batch
    private void emitVectorBatch(Batch plan, LanePlan lanes, int count) {
        var update = lanes.update();
        var target = update.expression(0);
        String i = laneIndex;
        // Start without a partial result
        String packed = null;
        // Prefetch only large indirect batches
        if (count == 96) prefetchReads(i);
        // Process eight iterations per vector
        for (int k = 0; k < count; k += 8) {
            // Address descending groups from their lowest index
            store(lookup(i), addConstant(batchIndex, laneShift + laneStep * (plan.step() > 0 ? k : -k - 7)));
            String part = null;
            // Combine all contributions within this group
            for (var term : lanes.terms()) {
                String value = emitLanes(term.expression(), term.seed());
                // Add each contribution once
                part = part == null ? value : temporary("add " + LANES + part + ", " + value);
            }
            // Select results under the packed condition
            if (lanes.flag() != null) {
                String bits = laneBit(lanes.flag(), emitLanes(lanes.flag(), null));
                var other = lanes.other();
                // Count true lanes directly
                if (part.equals(splat("1")) && other == null) part = bits;
                else {
                    // Keep one Boolean bit per lane
                    String mask = temporary("trunc " + LANES + bits + " to <8 x i1>");
                    // Missing contributions count as zero
                    String no = other == null ? "zeroinitializer" : emitLanes(other.expression(), other.seed());
                    // Choose one contribution per lane
                    part = temporary("select <8 x i1> " + mask + ", " + LANES + part + ", " + LANES + no);
                }
            }
            // Export the last original iteration before any store
            if (liveTemp != null && k + 8 == count) {
                String values = emitLanes(laneTemps.get(liveTemp), null);
                String last = temporary("extractelement " + LANES + values + ", i32 " + (plan.step() > 0 ? 7 : 0));
                store(lookup(liveTemp), new Value(INT, last));
            }
            // Write consecutive results together
            if (laneTarget != null && target.LBRACK() != null) {
                String ptr = emitAddress(target).pointer();
                instruction("store " + LANES + part + ", ptr " + ptr + ", align 4");
                // Forward the vector to the following sum
                blockResults.put("load <8 x i32>, ptr " + ptr + ", align 4", part);
            } else {
                // Merge this group into the running result
                packed = packed == null ? part : reduce(lanes.op(), LANES, packed, part);
            }
        }
        // Advance by the full signed batch
        store(lookup(i), addConstant(batchIndex, plan.step() * count));
        // Plain stores need no reduction
        if (packed == null) return;
        // Read the accumulator once
        String total = emitValue(update.expression(0)).operand();
        // Combine eight lanes in three steps
        for (int half = 4; half > 0; half /= 2) {
            var mask = new StringJoiner(", ", "<", ">");
            // Pick the upper half of active lanes
            for (int j = 0; j < 8; j++) mask.add("i32 " + (j < half ? j + half : "poison"));
            String high = temporary("shufflevector " + LANES + packed + ", " + LANES + "poison, " + LANES + mask);
            // Merge matching pairs
            packed = reduce(lanes.op(), LANES, packed, high);
        }
        // Extract the remaining scalar
        String x = temporary("extractelement " + LANES + packed + ", i32 0");
        // Combine with the original accumulator
        total = reduce(lanes.op(), "i32 ", total, x);
        // Commit one value per batch
        store(emitAddress(target), new Value(INT, total));
    }

    // 5. Search and repeated work
    // Skip groups without an early exit
    private boolean skipScanGroups(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var body = loop.block().statement();
        // Distinguish an early return from a guarded loop
        boolean stop = body.size() == 2 && body.get(0).ifStatement() != null;
        if (stop) {
            // Require a single conditional return
            var exit = body.get(0).ifStatement();
            if (exit.ELSE() != null || exit.block(0).statement().size() != 1
                    || exit.block(0).statement(0).returnStatement() == null) return false;
        } else if (body.size() != 1 || test.AND() == null) return false;
        // Separate the limit and element comparison
        var bound = stop ? test : inner(test.expression(0));
        var cmp = stop ? inner(body.get(0).ifStatement().expression()) : inner(test.expression(1));
        // Require an exclusive upper bound
        if (bound.LT() == null || !comparison(cmp) || bound.expression(0).getChildCount() != 1
                || !simpleValue(bound.expression(1))) return false;
        // Identify the cursor and its final update
        String i = bound.expression(0).getText();
        var inc = body.get(body.size() - 1);
        // Confirm unit stride and a stable limit
        if (!assigns(inc, i, i + "+1") || Trees.findAllTokenNodes(bound.expression(1), Splc.Identifier)
                .stream().anyMatch(t -> t.getText().equals(i))) return false;
        // Split the array element from the search key
        var a = cmp.expression(0);
        var key = cmp.expression(1);
        // Match the current element and a fixed key
        if (a.LBRACK() == null || a.expression(0).getChildCount() != 1 || !a.expression(1).getText().equals(i)
                || key.getChildCount() != 1 || key.getText().equals(i)) return false;
        // Respect the declared array extent
        long length = lookup(a.expression(0).getText()).type().length();
        if (length < 8 || length > Integer.MAX_VALUE) return false;
        // Enable vector instructions for this function
        usesVectors = true;
        // Four vectors for first-index searches
        if (stop && length >= 32 && inner(body.get(0).ifStatement().block(0).statement(0)
                .returnStatement().expression()).getText().equals(i)) {
            usesFirstBit = true;
            scanGroup(bound, cmp, length, 32, true);
        }
        // A guarded forward scan stops at the first false comparison
        Address array = lookup(a.expression(0).getText());
        if (!stop && length >= 128 && array.type().element() == INT && !array.pointer().startsWith("%arg")
                && lookup(i).privateScalar() && bound.expression(1).getChildCount() == 1) {
            usesFirstBit = true;
            scanGroup(bound, cmp, length, 32, false);
        }
        // Follow large groups with eight-element probes
        scanGroup(bound, cmp, length, 8, stop);
        return true;
    }

    // 5.1 Find the first match
    // Track the first index of a strict minimum or maximum
    private void extremeScan(Splc.WhileStatementContext loop, Batch plan) {
        var body = loop.block().statement();
        String i = plan.index().getText();
        if (!plan.op().equals("icmp slt") || plan.step() != 1 || body.size() != 2
                || !assigns(body.get(1), i, i + "+1")) return;
        var test = body.get(0).ifStatement();
        if (test == null || test.ELSE() != null) return;
        var cmp = inner(test.expression());
        // Optional availability mask and unset position
        Splc.ExpressionContext mask = null, empty = null, filter = null;
        String maskOp = "icmp ne";
        if (cmp.AND() != null) {
            mask = inner(cmp.expression(0));
            if (mask.NOT() != null) {
                maskOp = "icmp eq";
                mask = inner(mask.expression(0));
            } else if (comparison(mask)) {
                // The threshold stays fixed throughout the scan
                filter = inner(mask.expression(1));
                Set<String> writes = new HashSet<>();
                findWrites(loop, writes, true);
                if (filter.getChildCount() != 1 || !invariant(filter, writes)) return;
                maskOp = binaryOpcode(mask.getChild(1).getText());
                mask = inner(mask.expression(0));
            }
            if (mask.LBRACK() == null || mask.expression(0).getChildCount() != 1
                    || !mask.expression(1).getText().equals(i)
                    || lookup(mask.expression(0).getText()).type().element() != INT) return;
            cmp = inner(cmp.expression(1));
        }
        if (cmp.OR() != null) {
            empty = inner(cmp.expression(0));
            cmp = inner(cmp.expression(1));
        }
        // Require a direct array read and a strict comparison
        if (cmp.LT() == null && cmp.GT() == null) return;
        var a = cmp.expression(0);
        var key = cmp.expression(1);
        if (a.LBRACK() == null || a.expression(0).getChildCount() != 1
                || !a.expression(1).getText().equals(i)) return;
        Type data = lookup(a.expression(0).getText()).type();
        if (data.element() != INT || data.length() < 32 || data.length() > Integer.MAX_VALUE) return;
        var writes = test.block(0).statement();
        // Either compare against a saved slot or keep value and position together
        if (writes.size() == 1) {
            if (key.LBRACK() == null || !key.expression(0).getText().equals(a.expression(0).getText())
                    || key.expression(1).getChildCount() != 1
                    || !assigns(writes.get(0), key.expression(1).getText(), i)) return;
        } else if (writes.size() == 2 && key.Identifier() != null && key.getChildCount() == 1) {
            int slot = assigns(writes.get(0), key.getText(), a.getText()) ? 1 : 0;
            var pos = laneWrite(writes.get(slot));
            if (!assigns(writes.get(1 - slot), key.getText(), a.getText()) || pos == null
                    || writes.get(slot).expressionStatement() == null || pos.expression(0).getChildCount() != 1
                    || key.getText().equals(pos.expression(0).getText())
                    || !pos.expression(1).getText().equals(i)) return;
        } else return;
        // Only the current position may guard an unset index
        if (empty != null) {
            boolean unset = empty.LT() != null && empty.expression(1).getText().equals("0")
                    || empty.EQ() != null && empty.expression(1).getText().equals("-1");
            if (!unset || key.LBRACK() == null
                    || !empty.expression(0).getText().equals(key.expression(1).getText())) return;
        }
        if (mask != null) {
            // Check the whole read, including skipped entries
            if (lookup(a.expression(0).getText()).pointer().startsWith("%arg")) return;
            guardedLength = data.length();
        }
        usesVectors = usesFirstBit = true;
        String reduce = "@llvm.vector.reduce." + (cmp.LT() != null ? "smin" : "smax") + ".v32i32";
        helpers.add("declare i32 " + reduce + "(<32 x i32>)");
        String chunk = label("best.chunk"), change = label("best.change");
        String next = label("best.next"), tail = label("best.tail");
        // Amortize filtering over at least one and a half windows
        boolean threshold = filter != null && (!filter.getText().equals("0")
                || !maskOp.equals("icmp eq") && !maskOp.equals("icmp ne"));
        batchTest(plan, chunk, tail, threshold ? 48 : 32);
        startBlock(chunk);
        Value base = emitValue(plan.index());
        // One full group, lowered to native vectors
        String dataPtr = emitAddress(a).pointer();
        String values = temporary("load <32 x i32>, ptr " + dataPtr + ", align 4");
        String enabled = null;
        if (mask != null) {
            String flags = temporary("load <32 x i32>, ptr " + emitAddress(mask).pointer() + ", align 4");
            // Apply the scalar filter to all candidates
            String limit = filter == null || filter.getText().equals("0") ? "zeroinitializer"
                    : broadcast32(emitValue(filter).operand());
            enabled = temporary(maskOp + " <32 x i32> " + flags + ", " + limit);
            String scan = label("best.enabled");
            String bits = temporary("bitcast <32 x i1> " + enabled + " to i32");
            branch(temporary("icmp ne i32 " + bits + ", 0"), scan, next);
            startBlock(scan);
            // Neutral values cannot improve the minimum or maximum
            String edge = "i32 " + (cmp.LT() != null ? Integer.MAX_VALUE : Integer.MIN_VALUE);
            values = temporary("select <32 x i1> " + enabled + ", <32 x i32> " + values
                    + ", <32 x i32> <" + edge + (", " + edge).repeat(31) + ">");
        }
        String best = emitTemporary("call i32 " + reduce + "(<32 x i32> " + values + ")");
        // Only improving groups need the position
        if (empty != null) {
            // Never read a negative winner index
            String compare = label("best.compare");
            emitCondition(empty, change, compare);
            startBlock(compare);
        }
        String op = binaryOpcode(cmp.getChild(1).getText());
        branch(temporary(op + " i32 " + best + ", " + emitValue(key).operand()), change, next);
        startBlock(change);
        // Broadcast the winner and build the equality mask
        String all = broadcast32(best);
        String hits = temporary("icmp eq <32 x i32> " + values + ", " + all);
        // A real value may equal the neutral value
        if (enabled != null) hits = temporary("and <32 x i1> " + hits + ", " + enabled);
        String bits = temporary("bitcast <32 x i1> " + hits + " to i32");
        // The first matching bit preserves the original tie order
        String off = emitTemporary("call i32 @llvm.cttz.i32(i32 " + bits + ", i1 true)");
        // Replay only the winning update
        blockValues.put(lookup(i).pointer(), new Value(INT, temporary("add " + base.typed() + ", " + off)));
        visit(test.block(0));
        jump(next);
        // Overlap the final window only when it replaces several scalar steps
        startBlock(next);
        Value after = addConstant(base.operand(), 32);
        Value stop = emitValue(plan.limit());
        String left = temporary("sub " + stop.typed() + ", " + after.operand());
        // An unsigned check covers 4 through 31 remaining entries
        String partial = temporary("icmp ult " + addConstant(left, -4).typed() + ", 28");
        store(lookup(i), select(partial, addConstant(stop.operand(), -32), after));
        batchTest(plan, chunk, tail, 32);
        guardedLength = 0;
        startBlock(tail);
    }

    // Share a threshold or winning value across a search window
    private String broadcast32(String value) {
        String one = temporary("insertelement <32 x i32> poison, i32 " + value + ", i32 0");
        return temporary("shufflevector <32 x i32> " + one + ", <32 x i32> poison, <32 x i32> zeroinitializer");
    }

    // Skip only groups that cannot change the answer
    private void scanGroup(Splc.ExpressionContext bound, Splc.ExpressionContext cmp,
                           long length, int width, boolean stop) {
        String i = bound.expression(0).getText();
        // Split bounds, probing, advance and fallback
        String head = label("scan.check"), probe = label("scan.probe");
        String step = label("scan.skip"), tail = label("scan.tail");
        jump(head);
        // Recheck bounds before every load
        startBlock(head);
        Value index = emitValue(bound.expression(0));
        // Unsigned check also excludes negative indices
        String fits = temporary("icmp ule " + index.typed() + ", " + (length - width));
        String last = temporary("add " + index.typed() + ", " + (width - 1));
        // Keep the last lane below the limit
        String more = temporary("icmp slt i32 " + last + ", " + emitValue(bound.expression(1)).operand());
        // Require both bounds before reading
        branch(temporary("and i1 " + fits + ", " + more), probe, tail);
        // Both bounds allow a full vector read
        startBlock(probe);
        String base = emitAddress(cmp.expression(0)).pointer();
        // Compare every lane against the same key
        String key = broadcast(emitValue(cmp.expression(1)));
        String op = binaryOpcode(cmp.getChild(1).getText());
        String mask = null;
        // One bit per element in address order
        for (int k = 0; k < width; k += 8) {
            String ptr = k == 0 ? base : temporary("getelementptr i32, ptr " + base + ", i32 " + k);
            String values = temporary("load <8 x i32>, ptr " + ptr + ", align 4");
            // Freeze lanes the scalar search might skip
            String x = temporary("freeze " + LANES + values);
            String hits = temporary(op + " " + LANES + x + ", " + key);
            // Pack eight Boolean results into one byte
            String bits = temporary("bitcast <8 x i1> " + hits + " to i8");
            if (width == 32) bits = temporary("zext i8 " + bits + " to i32");
            // Place each byte at its original offset
            if (k == 0) mask = bits;
            else mask = temporary("or i32 " + mask + ", " + temporary("shl i32 " + bits + ", " + k));
        }
        if (width == 32) {
            // Invert the continuation mask to locate the first failure
            if (!stop) mask = temporary("xor i32 " + mask + ", -1");
            // First set bit in a nonempty mask
            String found = label("scan.found");
            // Never count trailing zeros on an empty mask
            branch(temporary("icmp eq i32 " + mask + ", 0"), step, found);
            startBlock(found);
            String offset = temporary("call i32 @llvm.cttz.i32(i32 " + mask + ", i1 true)");
            // Convert the first set bit to an absolute index
            String result = temporary("add i32 " + index.operand() + ", " + offset);
            store(lookup(i), new Value(INT, result));
            if (stop) terminate("ret i32 " + result);
            else jump(tail);
        } else {
            // Skip the batch only if no lane needs a scalar check
            branch(temporary("icmp eq i8 " + mask + (stop ? ", 0" : ", -1")), step, tail);
        }
        startBlock(step);
        // Advance only past a safe group
        store(lookup(i), addConstant(index.operand(), width));
        jump(head);
        // Resume scalar search at the first uncertain group
        startBlock(tail);
    }

    // 5.2 Fold repeated sums
    // Fold repeating contributions to one scalar sum
    private boolean foldRepeated(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var stmts = loop.block().statement();
        // Support increasing and decreasing scans
        boolean up = test.LT() != null;
        if ((!up && test.GT() == null) || stmts.size() < 2 || test.expression(0).getChildCount() != 1
                || test.expression(0).Identifier() == null || test.expression(1).getChildCount() != 1) return false;
        // Separate the changing cursor from its limit
        var index = test.expression(0);
        var limit = test.expression(1);
        String i = index.getText();
        // The counter advances once per iteration
        if (!assigns(stmts.get(stmts.size() - 1), i, i + (up ? "+1" : "-1"))) return false;
        if (i.equals(limit.getText()) || !lookup(i).privateScalar()) return false;
        var work = stmts.subList(0, stmts.size() - 1);
        // Local scratch must be reset on every iteration
        Set<String> local = new HashSet<>();
        for (var node : Trees.findAllRuleNodes(loop.block(), Splc.RULE_localVarDef)) {
            var v = (Splc.LocalVarDefContext) node;
            String name = v.variableDecl().Identifier().getText();
            // Require a fresh, unshadowed local each time
            if (v.expression() == null || v.variableDecl().type().INT() == null
                    || !v.variableDecl().arrayDimension().isEmpty() || !local.add(name)
                    || scopes.stream().anyMatch(m -> m.containsKey(name))) return false;
        }
        // Allow an inner cursor reset before a scan
        boolean nested = !Trees.findAllRuleNodes(loop.block(), Splc.RULE_whileStatement).isEmpty();
        if (nested && work.get(0).expressionStatement() != null) {
            // Verify the reset before treating the scan as repeatable
            var reset = work.get(0).expressionStatement().expression();
            if (reset.ASSIGN() == null || reset.expression(0).getChildCount() != 1) return false;
            String name = reset.expression(0).getText();
            // A reset cannot depend on the old cursor
            if (name.equals(i) || name.equals(limit.getText()) || !lookup(name).privateScalar()
                    || Trees.findAllTokenNodes(reset.expression(1), Splc.Identifier).stream()
                    .anyMatch(t -> t.getText().equals(name))) return false;
            local.add(name);
        }
        // A skipped iteration cannot contain a return
        if (!Trees.findAllRuleNodes(loop.block(), Splc.RULE_returnStatement).isEmpty()) return false;
        int period = 1, updates = 0;
        String sum = null;
        // Inspect all reads and writes before scaling
        for (var statement : work) {
            for (var node : Trees.findAllRuleNodes(statement, Splc.RULE_expression)) {
                var e = (Splc.ExpressionContext) node;
                // Calls may change the next iteration
                if (e.Identifier() != null && e.LPAREN() != null) return false;
                // Every index read must be periodic
                if (e.getChildCount() == 1 && e.getText().equals(i)) {
                    if (nested || !up || !(e.getParent() instanceof Splc.ExpressionContext mod)
                            || mod.MOD() == null || mod.expression(0) != e || mod.expression(1).Number() == null
                            || !mod.expression(1).getText().matches("[1-9][0-9]{0,4}")) return false;
                    // Extract the counter's period
                    int d = Integer.parseInt(mod.expression(1).getText());
                    // Combine periods by their least common multiple
                    period = period / BigInteger.valueOf(period).gcd(BigInteger.valueOf(d)).intValue() * d;
                    // Bound the work for one representative period
                    if (period > 8192) return false;
                }
                // Inspect writes outside temporary storage
                if (e.ASSIGN() == null) continue;
                if (e.expression(0).getChildCount() != 1 || !(e.getParent() instanceof Splc.ExpressionStatementContext)) return false;
                String dest = e.expression(0).getText();
                if (local.contains(dest)) continue;
                // Allow only one persistent accumulator
                var rhs = inner(e.expression(1));
                if (sum != null && !sum.equals(dest)) return false;
                // Follow the leftmost term back to the accumulator
                while (rhs.expression().size() == 2 && (rhs.PLUS() != null || rhs.MINUS() != null)) {
                    rhs = inner(rhs.expression(0));
                }
                // Each change starts from the old sum
                if (!rhs.getText().equals(dest)) return false;
                sum = dest;
                updates++;
            }
        }
        // Each update uses the sum exactly once
        String name = sum;
        if (sum == null || sum.equals(i) || !lookup(sum).privateScalar()
                || Trees.findAllTokenNodes(loop, Splc.Identifier).stream().filter(t -> t.getText().equals(name)).count() != 2L*updates) return false;
        if (period > 1 && nested) return false;
        // Read the original bounds once
        var first = emitValue(index);
        var stop = emitValue(limit);
        // Count iterations in the direction of travel
        String trips = temporary("sub i32 " + (up ? stop.operand()+", "+first.operand() : first.operand()+", "+stop.operand()));
        String valid = temporary((up ? "icmp slt " : "icmp sgt ") + first.typed() + ", " + stop.operand());
        // Signed remainders change across zero
        if (period > 1) {
            String positive = temporary("icmp sge " + first.typed() + ", 0");
            // Require two periods to save work
            String enough = temporary("icmp sge i32 " + trips + ", " + (2 * period));
            valid = temporary("and i1 " + valid + ", " + temporary("and i1 " + positive + ", " + enough));
        }
        // Skip the shortcut if the guard fails
        String enter = label("repeat.first"), finish = label("repeat.end");
        branch(valid, enter, finish);
        startBlock(enter);
        var acc = lookup(sum);
        // Save the original sum before measuring a delta
        String before = temporary("load i32, ptr " + acc.pointer());
        String count = trips;
        Value exit = stop;
        // An invariant scan contributes the same amount each time
        if (period == 1) {
            visit(loop.block());
        } else {
            // Run one full period before scaling
            String full = temporary("udiv i32 " + trips + ", " + period);
            String span = temporary("mul i32 " + full + ", " + period);
            // Stop at the last complete period
            exit = new Value(INT, temporary("add i32 " + first.operand() + ", " + span));
            count = full;
            String back = label("repeat.period"), end = label("repeat.scale");
            // Run until the first period ends
            String until = addConstant(first.operand(), period).operand();
            jump(back);
            startBlock(back);
            // Preserve the order of all updates
            visit(loop.block());
            branch(temporary("icmp slt " + emitValue(index).typed() + ", " + until), back, end);
            startBlock(end);
        }
        // Scale the increment and keep the scalar tail
        String after = blockValues.containsKey(acc.pointer()) ? blockValues.get(acc.pointer()).operand()
                : emitTemporary("load i32, ptr " + acc.pointer());
        // Subtract the seed before multiplying
        String delta = temporary("sub i32 " + after + ", " + before);
        String all = temporary("mul i32 " + delta + ", " + count);
        // Keep the initial sum and restore the exit index
        store(acc, new Value(INT, temporary("add i32 " + before + ", " + all)));
        store(lookup(i), exit);
        jump(finish);
        startBlock(finish);
        // A partial period still needs the original loop
        return period == 1;
    }

    // 5.3 Group independent columns
    // Group independent output columns
    private void columnGroups(Splc.WhileStatementContext loop) {
        var stmts = loop.block().statement();
        var test = inner(loop.expression());
        // Match reset, inner loop and column increment
        if (stmts.size() != 3 || test.LT() == null || test.expression(0).getChildCount() != 1
                || test.expression(0).Identifier() == null || test.expression(1).getChildCount() != 1) return;
        var nested = stmts.get(1).whileStatement();
        if (nested == null || nested.block().statement().size() != 2) return;
        // Require a bounded inner scan
        var bound = inner(nested.expression());
        var row = nested.block().statement();
        if (bound.LT() == null || bound.expression(0).getChildCount() != 1
                || bound.expression(0).Identifier() == null || bound.expression(1).getChildCount() != 1) return;
        // Keep row and column counters distinct
        String j = test.expression(0).getText(), k = bound.expression(0).getText();
        if (j.equals(k) || !lookup(j).privateScalar() || !assigns(stmts.get(2), j, j + "+1")
                || !assigns(row.get(1), k, k + "+1") || row.get(0).expressionStatement() == null) return;
        // Both loop bounds must stay fixed
        for (var stop : List.of(test.expression(1), bound.expression(1))) {
            if (stop.getText().equals(j) || stop.getText().equals(k)) return;
        }
        // Reset the inner counter for every group
        var init = stmts.get(0);
        var decl = init.localVarDef();
        if (decl != null) {
            // A local counter needs a constant start
            if (!decl.variableDecl().Identifier().getText().equals(k) || decl.expression() == null
                    || decl.expression().Number() == null) return;
        } else if (!updates(init, k) || !lookup(k).privateScalar()
                || init.expressionStatement().expression().expression(1).Number() == null) return;
        // Require consecutive writes along the outer index
        var update = laneWrite(row.get(0));
        if (update == null || update.expression(0).LBRACK() == null
                || !update.expression(0).expression(1).getText().equals(j)) return;
        // Reject aliasing through array parameters
        if (scopes.stream().flatMap(m -> m.values().stream()).anyMatch(a -> a.pointer().startsWith("%arg"))) return;
        // Find the array behind nested subscripts
        var base = update.expression(0);
        while (base.LBRACK() != null) base = base.expression(0);
        if (base.getChildCount() != 1) return;
        // Isolate the inner counter during validation
        scopes.push(new HashMap<>());
        try {
            // Check a local index before allocating its slot
            if (decl != null) scopes.peek().put(k, new Address(INT, "%check", true));
            // Drop the previous batch plan
            laneTemps.clear();
            liveTemp = null;
            divisors.clear();
            scales.clear();
            gather.clear();
            broadcasts.clear();
            // Treat adjacent columns as vector lanes
            laneIndex = j;
            laneTarget = update.expression(0);
            laneStep = 1;
            laneShift = 0;
            nonnegativeIndex = false;
            // Reuse the normal vector safety checks
            var plan = planUpdate(update, null, new ArrayList<>(), false, base.getText(), null);
            if (plan == null || !divisors.isEmpty()) return;
            usesVectors = true;
            // Interchange the column group and the inner loop
            var outer = new Batch(test.expression(0), test.expression(1), "icmp slt", 1);
            // Separate full groups from leftover columns
            String group = label("columns.start"), tail = label("columns.tail");
            String inner = label("columns.inner"), next = label("columns.next");
            // Four vectors cover one block of columns
            int width = 32;
            // Leave partial groups to the original loop
            batchTest(outer, group, tail, width);
            startBlock(group);
            // Reset the inner cursor once per column group
            visit(init);
            emitCondition(bound, inner, next);
            startBlock(inner);
            // Save the leftmost column before the vector update
            Value left = emitValue(outer.index());
            batchIndex = left.operand();
            emitVectorBatch(outer, plan, width);
            // Hold the column base until the inner loop finishes
            store(lookup(j), left);
            // Advance only the inner cursor
            visit(row.get(1));
            emitCondition(bound, inner, next);
            startBlock(next);
            // Move to the next group after the last row
            store(lookup(j), addConstant(emitValue(outer.index()).operand(), width));
            batchTest(outer, group, tail, width);
            startBlock(tail);
        } finally {
            // Restore the enclosing scope on every exit
            scopes.pop();
        }
    }

    // 5.4 Derive an affine row
    // Coefficients, bias and upper bound
    private long[] affineRow(Splc.ExpressionContext e, List<String> vars, String index,
                             int phase, long[][] rows, int mod, boolean fixed) {
        e = inner(e);
        int n = vars.size();
        // Reserve one coefficient per input, then bias and bound
        long[] out = new long[n + 2];
        // Literals contribute only to the bias
        if (e.Number() != null) {
            if (e.getText().length() > 9) return null;
            // Keep the full bound even when the bias is reduced
            out[n + 1] = Integer.parseInt(e.getText());
            out[n] = out[n + 1] % mod;
            return out;
        }
        // A fixed trip count makes every index known
        if (fixed && e.getText().equals(index)) {
            out[n] = phase % mod;
            out[n + 1] = phase;
            return out;
        }
        // Read the most recent row for this variable
        if (e.getChildCount() == 1) {
            int slot = vars.indexOf(e.getText());
            // Reject unknown inputs
            return slot < 0 ? null : rows[slot];
        }
        // The index remainder is fixed for this phase
        if (e.MOD() != null && inner(e.expression(0)).getText().equals(index)) {
            int period = Integer.parseInt(e.expression(1).getText());
            out[n + 1] = period - 1;
            // Substitute the residue for this phase
            out[n] = phase % period % mod;
            return out;
        }
        // Build larger rows from sums and products
        if (e.expression().size() != 2 || e.PLUS() == null && e.MUL() == null) return null;
        long[] a = affineRow(e.expression(0), vars, index, phase, rows, mod, fixed);
        long[] b = affineRow(e.expression(1), vars, index, phase, rows, mod, fixed);
        // Both operands need a proven bound
        if (a == null || b == null) return null;
        boolean mul = e.MUL() != null;
        // Prove the source operation fits signed i32
        long bound = mul ? a[n + 1] * b[n + 1] : a[n + 1] + b[n + 1];
        if (bound > Integer.MAX_VALUE) return null;
        // Check which sides still depend on the state
        boolean left = false, right = false;
        for (int j = 0; j < n; j++) {
            left |= a[j] != 0;
            right |= b[j] != 0;
            // Scale coefficients by the opposite constant term
            out[j] = (mul ? a[j] * b[n] + a[n] * b[j] : a[j] + b[j]) % mod;
        }
        // Reject products of two state-dependent expressions
        if (mul && left && right) return null;
        // Reduce the constant term separately
        out[n] = (mul ? a[n] * b[n] : a[n] + b[n]) % mod;
        out[n + 1] = bound;
        return out;
    }

    // 5.5 Precompute matrix powers
    // Square constant coefficients once per bit of a positive i32
    private String powers(long[][] rows, int[] mods, int bits) {
        int n = mods.length;
        // Give each recurrence its own coefficient table
        String name = "@advance.powers." + helpers.size();
        StringJoiner table = new StringJoiner(", ");
        // Bit k selects the transform for 2^k periods
        for (int bit = 0; bit < bits; bit++) {
            long[][] next = new long[n][n + 1];
            // Square all rows from the same matrix
            for (int a = 0; a < n; a++) {
                for (int b = 0; b <= n; b++) {
                    // Save this power before computing the next
                    table.add("i64 " + rows[a][b]);
                    // The last column carries the constant term
                    long sum = b == n ? rows[a][n] : 0;
                    // Compose the row with one column
                    for (int j = 0; j < n; j++) sum += rows[a][j] * rows[j][b];
                    // Reduce using the destination state's modulus
                    next[a][b] = sum % mods[a];
                }
            }
            // Use the square for the next bit
            rows = next;
        }
        // Emit coefficients independent of runtime inputs
        helpers.add(name + " = private constant [" + (bits * n * (n + 1)) + " x i64] [" + table + "]");
        return name;
    }

    // 5.6 Recognize a modular recurrence
    // Return null for fallback, "" for one try, or a retry label
    private String advanceState(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var stmts = loop.block().statement();
        // Match a counted loop with a small state
        if (test.LT() == null || test.expression(0).Identifier() == null || test.expression(0).getChildCount() != 1
                || test.expression(1).getChildCount() != 1 || stmts.size() < 2 || stmts.size() > 4) return null;
        var index = test.expression(0);
        String i = index.getText();
        // Require a private unit-step counter
        if (!assigns(stmts.get(stmts.size() - 1), i, i + "+1") || !lookup(i).privateScalar()
                || i.equals(test.expression(1).getText())) return null;
        // Track up to three ordered assignments
        List<String> vars = new ArrayList<>();
        List<Splc.ExpressionContext> ops = new ArrayList<>();
        // Combine every index period into one cycle
        int period = 1;
        Map<String, Integer> moduli = new HashMap<>();
        // Preserve assignment order inside each step
        for (var stmt : stmts.subList(0, stmts.size() - 1)) {
            if (stmt.expressionStatement() == null) return null;
            var expr = laneWrite(stmt);
            // Each row updates one scalar
            if (expr == null || expr.expression(0).getChildCount() != 1) return null;
            String id = expr.expression(0).getText();
            var rhs = inner(expr.expression(1));
            // Protect the cursor and limit from writes
            if (id.equals(i) || id.equals(test.expression(1).getText()) || !lookup(id).privateScalar()
                    || rhs.MOD() == null || !rhs.expression(1).getText().matches("[1-9][0-9]{0,8}")) return null;
            // Track one modulus per state
            int m = Integer.parseInt(rhs.expression(1).getText());
            // Reject a state that changes modulus
            if (moduli.putIfAbsent(id, m) != null && moduli.get(id) != m) return null;
            // Keep one row per distinct destination
            if (!vars.contains(id)) vars.add(id);
            ops.add(expr);
            // Only periodic index terms may use an inner remainder
            for (var node : Trees.findAllRuleNodes(rhs.expression(0), Splc.RULE_expression)) {
                var part = (Splc.ExpressionContext)node;
                if (part.MOD() == null) continue;
                // Require an index modulo a positive constant
                if (!inner(part.expression(0)).getText().equals(i)
                        || !part.expression(1).getText().matches("[1-9][0-9]{0,3}")) return null;
                int p = Integer.parseInt(part.expression(1).getText());
                // Use the least common multiple of all periods
                period = period / BigInteger.valueOf(period).gcd(BigInteger.valueOf(p)).intValue() * p;
                // Cap compile-time work per cycle
                if (period > 1024) return null;
            }
        }
        // Fixed trips can include the raw index and loop-invariant inputs
        String bound = test.expression(1).getText();
        boolean fixed = bound.matches("[1-9][0-9]{1,2}");
        // A known trip count needs just one transform
        if (fixed) period = Integer.parseInt(bound);
        // Only assigned states need a final store
        int outputs = vars.size();
        // Different moduli require independent updates
        for (var op : ops) {
            int m = moduli.get(op.expression(0).getText());
            // Find every state read by this update
            for (var node : Trees.findAllRuleNodes(op.expression(1), Splc.RULE_expression)) {
                var part = (Splc.ExpressionContext)node;
                if (part.getChildCount() != 1 || part.Identifier() == null || part.getText().equals(i)) continue;
                String input = part.getText();
                // Carry fixed inputs through unchanged
                if (fixed && !moduli.containsKey(input)) {
                    if (vars.size() == 3 || !lookup(input).privateScalar()) return null;
                    vars.add(input);
                    moduli.put(input, m);
                }
                // Reject dependencies across different moduli
                if (moduli.getOrDefault(input, m) != m) return null;
            }
        }
        // Align each modulus with its matrix row
        int[] mods = vars.stream().mapToInt(moduli::get).toArray();
        int n = vars.size();
        // Start with the identity transform
        long[][] rows = new long[n][n + 2];
        for (int j = 0; j < n; j++) {
            // Each input initially contributes only to itself
            rows[j][j] = 1;
            rows[j][n + 1] = mods[j] - 1L;
        }
        // 5.7 Prove input bounds
        // Widen each input while the source arithmetic still fits
        int[] initialLimits = mods.clone();
        // Widen inputs only for a single state update
        if (ops.size() == 1) {
            var step = inner(ops.get(0).expression(1)).expression(0);
            for (int a = 0; a < n; a++) {
                // Test the initial state first and fixed inputs at the end
                int phase = a == 0 ? 0 : period - 1;
                while (initialLimits[a] <= Integer.MAX_VALUE / 2) {
                    // Double the trial interval without wrapping
                    rows[a][n + 1] = 2L * initialLimits[a] - 1;
                    // Stop when an intermediate value may overflow
                    if (affineRow(step, vars, i, phase, rows, mods[0], fixed) == null) break;
                    initialLimits[a] *= 2;
                }
                // Restore the largest proven inclusive bound
                rows[a][n + 1] = initialLimits[a] - 1L;
            }
        }
        // Derive one period in source order
        for (int phase = 0; phase < period; phase++) {
            // Apply assignments in their original order
            for (var op : ops) {
                var rhs = inner(op.expression(1));
                // Later assignments see earlier updates
                int mod = moduli.get(op.expression(0).getText());
                long[] row = affineRow(rhs.expression(0), vars, i, phase, rows, mod, fixed);
                // An unproven step invalidates the whole transform
                if (row == null) return null;
                // A nonnegative residue is smaller than its modulus
                row[n + 1] = mod - 1L;
                rows[vars.indexOf(op.expression(0).getText())] = row;
            }
        }
        // 5.8 Guard the fast path
        // Fall back for unsafe signs, initial states and short trips
        // Retry on full-period boundaries after scalar batches
        boolean retry = !fixed && period > 1;
        String check = retry ? label("advance.check") : "";
        // Revisit this check after a scalar batch
        if (retry) {
            jump(check);
            startBlock(check);
        }
        // Measure the remaining iterations at runtime
        var start = emitValue(index);
        var end = emitValue(test.expression(1));
        String span = temporary("sub i32 " + end.operand() + ", " + start.operand());
        // Phase zero and enough work for the fast path
        String ok;
        if (retry) {
            // Require a forward span and a nonnegative start
            String ordered = temporary("icmp sgt " + end.typed() + ", " + start.operand());
            String positive = temporary("icmp sge " + start.typed() + ", 0");
            // Match the phase used to build the matrix
            String phase = temporary("urem " + start.typed() + ", " + period);
            String aligned = temporary("icmp eq i32 " + phase + ", 0");
            ok = temporary("and i1 " + temporary("and i1 " + ordered + ", " + positive) + ", " + aligned);
        } else ok = temporary("icmp eq " + start.typed() + ", 0");
        // Avoid setup for short runs
        String longRun = temporary("icmp sge i32 " + span + ", " + Math.max(4 * n, period));
        ok = temporary("and i1 " + ok + ", " + longRun);
        // Reuse the exact values checked by the guard
        String[] startValues = new String[n];
        for (int a = 0; a < n; a++) {
            String ptr = lookup(vars.get(a)).pointer();
            // Prefer a pending value over stale memory
            String raw = blockValues.containsKey(ptr) ? blockValues.get(ptr).operand()
                    : emitTemporary("load i32, ptr " + ptr);
            // Check and reuse one stable value
            String x = temporary("freeze i32 " + raw);
            startValues[a] = x;
            // One unsigned check excludes negative and large values
            ok = temporary("and i1 " + ok + ", " + temporary("icmp ult i32 " + x + ", " + initialLimits[a]));
        }
        // Failed checks lead to the ordinary loop
        String init = label("advance.init"), head = label("advance.bits"), done = label("advance.tail");
        branch(ok, init, done);
        startBlock(init);
        // 5.9 Advance by set bits
        // Apply whole periods and leave the rest to the loop
        String count = temporary("udiv i32 " + span + ", " + period);
        String offset = temporary("mul i32 " + count + ", " + period);
        // Account for a nonzero starting index
        if (retry) offset = temporary("add " + start.typed() + ", " + offset);
        store(lookup(i), new Value(INT, offset));
        jump(head);
        // Feed remaining bits and state back through phi
        startBlock(head);
        // Apply only the powers selected by the runtime count
        // Fixed trips need just one transform
        String table = powers(rows, mods, fixed ? 1 : 31);
        usesFirstBit = true;
        // Start with the period count, then reuse uncleared bits
        String bits = temporary("phi i32 [ " + count + ", %" + init + " ], [ %" + head + ".next, %" + head + " ]");
        String[] state = new String[n];
        // Carry each state across matrix applications
        for (int a = 0; a < n; a++)
            state[a] = temporary("phi i32 [ " + startValues[a] + ", %" + init + " ], [ %" + head + ".v" + a + ", %" + head + " ]");
        // Locate the lowest set bit in the nonzero count
        String bit = temporary("call i32 @llvm.cttz.i32(i32 " + bits + ", i1 true)");
        String base = temporary("getelementptr [" + (n * (n + 1)) + " x i64], ptr " + table + ", i32 " + bit);
        // Widen before computing the dot product
        for (int j = 0; j < n; j++) state[j] = temporary("zext i32 " + state[j] + " to i64");
        // All rows use the same input state
        for (int a = 0; a < n; a++) {
            String sum = "0";
            for (int b = 0; b <= n; b++) {
                // Read one coefficient from the selected matrix
                String ptr = temporary("getelementptr i64, ptr " + base + ", i32 " + (a * (n + 1) + b));
                String coeff = temporary("load i64, ptr " + ptr);
                // Add the bias directly in the last column
                String term = b == n ? coeff : temporary("mul i64 " + coeff + ", " + state[b]);
                sum = temporary("add i64 " + sum + ", " + term);
            }
            String out = "%" + head + ".v" + a;
            // Row sums fit in 63 bits; round the reciprocal up
            int d = mods[a];
            int divisorBits = 32 - Integer.numberOfLeadingZeros(d - 1);
            int shift = 63 + divisorBits;
            BigInteger scale = BigInteger.ONE.shiftLeft(shift).add(BigInteger.valueOf(d - 1))
                    .divide(BigInteger.valueOf(d));
            // The rounding error stays below 1 / d
            String product = temporary("mul i128 " + temporary("zext i64 " + sum + " to i128") + ", " + scale);
            // Only the low 32 bits of the remainder are needed
            String q = temporary("trunc i128 " + temporary("lshr i128 " + product + ", " + shift) + " to i32");
            String low = temporary("trunc i64 " + sum + " to i32");
            instruction(out + " = sub i32 " + low + ", " + temporary("mul i32 " + q + ", " + d));
            // Leave read-only inputs untouched
            if (a < outputs) store(lookup(vars.get(a)), new Value(INT, out));
        }
        // Clear the lowest set bit
        instruction("%" + head + ".next = and i32 " + bits + ", " + temporary("sub i32 " + bits + ", 1"));
        // Repeat until all selected powers have been applied
        branch(temporary("icmp ne i32 %" + head + ".next, 0"), head, done);
        startBlock(done);
        // An empty label means a single attempt
        return check;
    }

    // 6. Loop dispatch and scan caching
    // Each exact key stores an increment or a match count
    private static final String MEMSET = "declare void @llvm.memset.p0.i64(ptr, i8, i64, i1 immarg)";
    // Prefix table readiness and comparison
    private record Prefix(String ready, String op) {}
    // Phase selects a row, lag tracks deferred writes
    private record Rotation(Splc.ExpressionContext update, int period, Address phase, Address lag) {}
    // Store either a delta or a count to replay
    private record Query(String key, Splc.ExpressionContext sum, Batch plan, int slots,
                         Prefix prefix, Rotation rotation, Splc.IfStatementContext replay) {
        // Reserve a separate slot range for each phase
        int rows() { return slots * (rotation == null ? 1 : rotation.period()); }
    }
    // Match each inner loop to its query plan
    private final Map<Splc.WhileStatementContext, Query> queries = new HashMap<>();

    // 6.1 Count matching rows
    // A match triggers the same update, independent of position
    private Splc.ExpressionContext countedUpdate(Splc.WhileStatementContext scan, String i) {
        var body = scan.block().statement();
        // Require one conditional update and one increment
        if (body.size() != 2 || !assigns(body.get(1), i, i + "+1")) return null;
        var test = body.get(0).ifStatement();
        if (test == null || test.ELSE() != null || !comparison(inner(test.expression()))) return null;
        // Isolate the sole write inside the true branch
        var write = singleWrite(test.block(0), List.of());
        if (write == null || write.expression(0).getText().equals(i)) return null;
        String name = write.expression(0).getText();
        // Each match must apply the same update
        if (Trees.findAllTokenNodes(write.expression(1), Splc.Identifier).stream().anyMatch(t -> t.getText().equals(i)))
            return null;
        // The test must not depend on the evolving sum
        for (var node : Trees.findAllRuleNodes(test.expression(), Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            // Exclude side effects and short-circuit control flow
            if (e.ASSIGN() != null || e.AND() != null || e.OR() != null || e.getText().equals(name)
                    || e.Identifier() != null && e.LPAREN() != null) return null;
        }
        return write;
    }

    // Count matches without changing the accumulator
    private String countMatches(Query q) {
        var cursor = lookup(q.plan().index().getText());
        // Separate counting from cache writeback
        String miss = currentBlock, count = label("scan.count"), save = label("scan.save");
        jump(count);
        startBlock(count);
        // Carry the cursor and count through the back edge
        String i = temporary("phi i32 [0, %" + miss + "], [%" + count + ".next, %" + count + "]");
        String previous = temporary("phi i32 [0, %" + miss + "], [%" + count + ".total, %" + count + "]");
        // Resolve the subscript using this iteration's cursor
        blockValues.put(cursor.pointer(), new Value(INT, i));
        String matched = compare(inner(q.replay().expression()));
        // Add one for true and zero for false
        instruction("%" + count + ".total = add i32 " + previous + ", " + temporary("zext i1 " + matched + " to i32"));
        instruction("%" + count + ".next = add i32 " + i + ", 1");
        // Stop at the original exclusive limit
        branch(temporary("icmp ult i32 %" + count + ".next, " + q.plan().limit().getText()), count, save);
        startBlock(save);
        return "%" + count + ".total";
    }

    // 6.2 Replay matched updates
    // Group repeated x + x % d + c updates when the residue returns
    private String groupUpdates(Query q, Splc.ExpressionContext rhs, String matches) {
        var add = inner(rhs);
        long extra = 0;
        if (add.PLUS() == null || add.expression().size() != 2) return matches;
        if (add.expression(1).getText().matches("[0-9]{1,9}")) {
            extra = Long.parseLong(add.expression(1).getText());
            add = inner(add.expression(0));
        }
        String name = q.sum().getText();
        if (add.PLUS() == null || add.expression().size() != 2 || !add.expression(0).getText().equals(name)) return matches;
        var rem = inner(add.expression(1));
        if (rem.MOD() == null || !rem.expression(0).getText().equals(name)
                || !rem.expression(1).getText().matches("[1-9][0-9]{0,4}")) return matches;
        // After p steps the residue is 2^p x + (2^p - 1)c modulo d
        int d = Integer.parseInt(rem.expression(1).getText());
        // A full period has the same increment on every repetition
        int p = 1;
        while (p <= UNROLL_FACTOR && ((1 << p) - 1) % d != 0) p++;
        // Bound every partial sum by the scan length
        long room = Integer.MAX_VALUE - (extra + d - 1) * Long.parseLong(q.plan().limit().getText());
        if (p > UNROLL_FACTOR || room < 0) return matches;
        // Require enough work and nonnegative, nonwrapping states
        String enter = currentBlock, full = label("scan.period"), tail = label("scan.rest");
        Value initial = emitValue(q.sum());
        String sane = temporary("icmp ule i32 " + temporary("freeze " + initial.typed()) + ", " + room);
        String enough = temporary("icmp uge i32 " + matches + ", " + (p * 2));
        branch(temporary("and i1 " + sane + ", " + enough), full, tail);
        startBlock(full);
        // Measure one complete period and scale only its increment
        Address dst = lookup(name);
        for (int j = 0; j < p; j++) store(dst, emitValue(rhs));
        String diff = temporary("sub " + emitValue(q.sum()).typed() + ", " + initial.operand());
        String times = temporary("udiv i32 " + matches + ", " + p);
        String total = temporary("mul i32 " + times + ", " + diff);
        store(dst, new Value(INT, temporary("add " + initial.typed() + ", " + total)));
        String left = temporary("urem i32 " + matches + ", " + p);
        jump(tail);
        startBlock(tail);
        return temporary("phi i32 [" + matches + ", %" + enter + "], [" + left + ", %" + full + "]");
    }

    // A fixed increment scales directly, otherwise keep the update order
    private void replay(Query q, String matches, String done) {
        var target = lookup(q.sum().getText());
        // Recover the expression used on each match
        var rhs = laneWrite(q.replay().block(0).statement(0)).expression(1);
        matches = groupUpdates(q, rhs, matches);
        String hit = currentBlock, run = label("scan.replay");
        // Skip the expression entirely on zero matches
        branch(temporary("icmp ne i32 " + matches + ", 0"), run, done);
        startBlock(run);
        var first = inner(rhs);
        // Follow the left side of the addition chain
        while (first.PLUS() != null && first.expression().size() == 2) first = inner(first.expression(0));
        String name = q.sum().getText();
        // Scale only a sum with one accumulator read
        if (first.getText().equals(name) && Trees.findAllTokenNodes(rhs, Splc.Identifier).stream()
                .filter(t -> t.getText().equals(name)).count() == 1) {
            Value old = emitValue(q.sum());
            // Isolate one increment by subtracting the old value
            String delta = temporary("sub " + emitValue(rhs).typed() + ", " + old.operand());
            String amount = temporary("mul i32 " + delta + ", " + matches);
            // Commit all equal increments together
            store(target, new Value(INT, temporary("add " + old.typed() + ", " + amount)));
            jump(done);
            return;
        }
        // Otherwise count down the remaining matches
        String left = temporary("phi i32 [" + matches + ", %" + hit + "], [%" + run + ".next, %" + run + "]");
        // Each update reads the previous result
        store(target, emitValue(rhs));
        instruction("%" + run + ".next = sub i32 " + left + ", 1");
        // The current update consumes one match
        branch(temporary("icmp ugt i32 " + left + ", 1"), run, done);
    }

    // 6.3 Plan the scan cache
    // Check the input and loop boundaries before caching
    private void prepareQuery(Splc.WhileStatementContext outer) {
        var loop = outer.block().statement();
        // Try local keys and changing fields first
        if (reuseScan(outer, loop)) return;
        if (loop.size() < 3 || loop.get(1).whileStatement() == null || !comparison(outer.expression())
                || !outer.expression().expression().stream().allMatch(this::simpleValue)) return;
        // Match a reset followed by the inner scan
        var scan = loop.get(1).whileStatement();
        if (scan.expression().LT() == null || scan.expression().expression(0).Identifier() == null) return;
        // Each scan starts at zero and has a fixed length
        if (!assigns(loop.get(0), scan.expression().expression(0).getText(), "0")) return;
        var plan = batchPlan(scan);
        // Require a constant length and unit stride
        if (plan == null || plan.step() != 1 || !plan.op().equals("icmp slt")
                || !plan.limit().getText().matches("[1-9][0-9]{1,7}")) return;
        String cursor = plan.index().getText();
        // Keep the cursor private to this function
        if (!lookup(cursor).privateScalar()) return;
        // Reuse the dependence checks for one additive reduction
        var lanes = vectorPlan(scan.block(), plan);
        // A cached sum cannot recover an exposed temporary
        if (liveTemp != null) return;
        var extra = countedUpdate(scan, cursor);
        // Prefer a direct sum for a simple vector update
        if (extra != null && lanes != null && Trees.findAllTokenNodes(extra.expression(1), Splc.Identifier).size() < 2)
            extra = null;
        // Require one sum unless replay handles the update
        if (extra == null && (lanes == null || lanes.size() != 1 || laneTarget != null || lanes.get(0).op() != null)) return;
        var acc = (extra == null ? lanes.get(0).update() : extra).expression(0);
        // Only private scalar accumulators qualify
        if (acc.getChildCount() != 1 || !lookup(acc.getText()).privateScalar()) return;
        // No array writes or calls outside the scan
        String key = null;
        int slots = 0, period = 0;
        // Allow only one changing input to the sum
        var replay = extra == null ? null : scan.block().statement(0).ifStatement();
        // Count reuse depends only on the filter
        var read = Trees.findAllTokenNodes(replay == null ? scan : replay.expression(), Splc.Identifier);
        for (var stmt : loop.subList(2, loop.size())) {
            // Check everything executed between scans
            if (stmt.expressionStatement() == null) return;
            var e = laneWrite(stmt);
            if (e == null || e.expression(0).getChildCount() != 1 || !simpleValue(e.expression(1))) return;
            String name = e.expression(0).getText();
            // Reject visible side effects outside the scan
            if (!lookup(name).privateScalar()) return;
            if (name.equals(cursor) || name.equals(acc.getText()) || read.stream().noneMatch(t -> t.getText().equals(name))) continue;
            // Reject a second independent input
            if (key != null && !key.equals(name)) return;
            key = name;
            var rhs = inner(e.expression(1));
            // Bound the key space by its modulus
            if (rhs.MOD() == null || !rhs.expression(1).getText().matches("[1-9][0-9]{0,3}")) return;
            // Round up to a power of two
            int range = Integer.parseInt(rhs.expression(1).getText());
            slots = Integer.highestOneBit(Math.max(31, range - 1)) << 1;
            period = range;
            // A constant stride may cover only part of the range
            var delta = inner(rhs.expression(0));
            if (delta.PLUS() != null && delta.expression().size() == 2 && delta.expression(0).getText().equals(key)
                    && delta.expression(1).getText().matches("[0-9]{1,9}")) {
                int stride = Integer.parseInt(delta.expression(1).getText());
                // Divide by the greatest common divisor
                period /= BigInteger.valueOf(range).gcd(BigInteger.valueOf(stride)).intValue();
                // Keep short cycles in a smaller table
                if (period <= 512) slots = Math.min(slots, 1024);
            }
        }
        // Reuse a fixed scan even when the caller normalizes the sum
        if (slots == 0) {
            if (loop.subList(2, loop.size()).stream().noneMatch(s -> updates(s, acc.getText()))) return;
            // One row suffices for a fixed scan
            slots = 1;
        }
        // Clear the active rows
        instruction("call void @llvm.memset.p0.i64(ptr @scan.cache, i8 0, i64 " + (16 * slots) + ", i1 false)");
        // Consider prefix counts for long threshold cycles
        Prefix prefix = replay == null && period > 1024 ? preparePrefix(outer, scan, key, acc.getText(), slots) : null;
        queries.put(scan, new Query(key, acc, plan, slots, prefix, null, replay));
    }

    // 6.4 Visit a while loop
    // Restore the exit index even on a cache hit
    @Override
    public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        Query q = queries.get(ctx);
        // Outer loops can prepare a cache for an inner loop
        if (q == null) {
            prepareQuery(ctx);
            // Generate the loop and visit its body
            originalLoop(ctx);
            if (ctx.block().statement().size() > 1) {
                // Flush any skipped field updates on exit
                var innerScan = queries.get(ctx.block().statement(1).whileStatement());
                if (innerScan != null && innerScan.rotation() != null) applySkipped(innerScan);
            }
            return null;
        }
        // Use one fixed key for an invariant scan
        String key = "0";
        if (q.key() != null) {
            var addr = lookup(q.key());
            // Read the current key before changing the cursor
            key = blockValues.containsKey(addr.pointer()) ? blockValues.get(addr.pointer()).operand()
                    : emitTemporary("load i32, ptr " + addr.pointer());
        }
        // Save the old sum only when measuring a delta
        String before = q.replay() == null ? emitValue(q.sum()).operand() : null;
        // 6.5 Read prefix counts
        // Use cumulative counts only inside the covered range
        String finish = null;
        if (q.prefix() != null) {
            String prefix = label("prefix.hit"), normal = label("prefix.fallback");
            finish = label("prefix.done");
            // Shift signed keys into the prefix table
            String offset = temporary("add i32 " + key + ", " + q.slots());
            String fits = temporary("icmp ult i32 " + offset + ", " + (2 * q.slots()));
            // Fall back on a missing table or out-of-range key
            branch(temporary("and i1 " + q.prefix().ready() + ", " + fits), prefix, normal);
            startBlock(prefix);
            String p = temporary("getelementptr i32, ptr @scan.prefix, i32 " + offset);
            // P(k) counts values below k, P(k+1) includes ties
            String op = q.prefix().op();
            String amount = null;
            // Read the count strictly below the key
            if (!op.equals("<=") && !op.equals(">")) amount = temporary("load i32, ptr " + p);
            if (!op.equals("<") && !op.equals(">=")) {
                // The next position includes equal elements
                String next = temporary("getelementptr i32, ptr " + p + ", i32 1");
                String ties = temporary("load i32, ptr " + next);
                // Their difference counts exact matches
                amount = amount == null ? ties : temporary("sub i32 " + ties + ", " + amount);
            }
            // Take complements for the opposite comparisons
            if (op.equals(">") || op.equals(">=") || op.equals("!="))
                amount = temporary("sub i32 " + q.plan().limit().getText() + ", " + amount);
            // Restore both the sum and the final cursor
            store(lookup(q.sum().getText()), new Value(INT, temporary("add i32 " + before + ", " + amount)));
            store(lookup(q.plan().index().getText()), emitValue(q.plan().limit()));
            jump(finish);
            startBlock(normal);
        }
        // 6.6 Probe and fill the cache
        // Fold high bits into the index, then check the complete key
        String mixed = temporary("xor i32 " + key + ", " + temporary("lshr i32 " + key + ", 10"));
        String slot = temporary("and i32 " + mixed + ", " + (q.slots() - 1));
        var cycle = q.rotation();
        // Keep distinct phases of the same key apart
        if (cycle != null) {
            String phase = advance(cycle.phase(), cycle.period());
            String offset = temporary("mul i32 " + phase + ", " + q.slots());
            slot = temporary("add i32 " + slot + ", " + offset);
        }
        // Each row contains four 32-bit slots
        String row = temporary("getelementptr [4 x i32], ptr @scan.cache, i32 " + slot);
        // Check both occupancy and key
        String tag = temporary("getelementptr i32, ptr " + row + ", i32 1");
        String val = temporary("getelementptr i32, ptr " + row + ", i32 2");
        // A slot index alone cannot prove a match
        String valid = temporary("icmp ne i32 " + temporary("load i32, ptr " + row) + ", 0");
        String same = temporary("icmp eq i32 " + temporary("load i32, ptr " + tag) + ", " + key);
        String hit = label("query.hit"), miss = label("query.miss"), done = label("query.end");
        // Require a valid row and an exact key
        branch(temporary("and i1 " + valid + ", " + same), hit, miss);
        startBlock(hit);
        // Reuse the saved count or increment
        String inc = temporary("load i32, ptr " + val);
        if (q.replay() == null) store(lookup(q.sum().getText()), new Value(INT, temporary("add i32 " + before + ", " + inc)));
        // Restore the cursor even when the scan is skipped
        Value stop = emitValue(q.plan().limit());
        // A nonpositive length leaves the cursor at zero
        if (q.plan().limit().Identifier() != null)
            stop = select(temporary("icmp sgt " + stop.typed() + ", 0"), stop, new Value(INT, "0"));
        store(lookup(q.plan().index().getText()), stop);
        // Apply count-based updates to the current sum
        if (q.replay() != null) replay(q, inc, done);
        else {
            // Record one deferred pass through the fields
            if (cycle != null) advance(cycle.lag(), cycle.period());
            jump(done);
        }
        startBlock(miss);
        // Learn a count or a sum increment on a miss
        String delta;
        // A replay cache needs only the match count
        if (q.replay() != null) delta = countMatches(q);
        else {
            // Catch up before reading the array again
            if (cycle != null) applySkipped(q);
            originalLoop(ctx);
            // Cache the difference, independent of the starting sum
            delta = temporary("sub i32 " + emitValue(q.sum()).operand() + ", " + before);
        }
        // Write the payload and key before marking the row valid
        instruction("store i32 " + delta + ", ptr " + val);
        instruction("store i32 " + key + ", ptr " + tag);
        instruction("store i32 1, ptr " + row);
        // Replay a new count through the same hit path
        jump(q.replay() != null ? hit : done);
        startBlock(done);
        // Join the optional prefix path
        if (finish != null) {
            jump(finish);
            startBlock(finish);
        }
        return null;
    }

    // 6.7 Peel early divisors
    // Peel a short prefix when the index is used as a divisor
    private void peelDivisors(Splc.WhileStatementContext ctx) {
        var test = inner(ctx.expression());
        var lines = ctx.block().statement();
        // Match a guarded return followed by an update
        if (!comparison(test) || lines.size() != 2 || lines.get(0).ifStatement() == null
                || !test.expression().stream().allMatch(this::simpleValue)) return;
        var choice = lines.get(0).ifStatement();
        var update = laneWrite(lines.get(1));
        // Require one return and one scalar increment
        if (choice.ELSE() != null || choice.block(0).statement().size() != 1
                || choice.block(0).statement(0).returnStatement() == null || update == null
                || update.expression(0).getChildCount() != 1) return;
        // Identify the divisor candidate
        var index = update.expression(0);
        String i = index.getText();
        // The condition cannot change the counter
        if (!assigns(lines.get(1), i, i + "+1") || !lookup(i).privateScalar()
                || !stableBounds(choice.expression(), Set.of(i), false)) return;
        var cond = inner(choice.expression());
        // Match a remainder using the loop counter as divisor
        if (!comparison(cond) || cond.expression(0).MOD() == null
                || !cond.expression(0).expression(1).getText().equals(i)) return;
        Address dst = lookup(i);
        // Require a known positive starting divisor
        Value seed = blockValues.get(dst.pointer());
        if (seed == null || !seed.operand().matches("[1-9][0-9]{0,4}")) return;
        int start = Integer.parseInt(seed.operand());
        String done = label("peel.done");
        // Turn at most sixteen divisors into constants
        for (int x = start; x < start + 16; x++) {
            String enter = label("peel.step");
            // Check the original bound before each test
            emitCondition(test, enter, done);
            startBlock(enter);
            // Expose the constant to remainder simplification
            blockValues.put(dst.pointer(), new Value(INT, Integer.toString(x)));
            visit(choice);
            // Increment only on the path without a return
            store(dst, new Value(INT, Integer.toString(x + 1)));
        }
        // Failed divisibility tests also rule out their multiples
        var lhs = inner(test.expression(0));
        boolean square = lhs.MUL() != null && lhs.expression().stream().allMatch(x -> x.getText().equals(i));
        if (start == 2 && cond.EQ() != null && cond.expression(1).getText().equals("0")
                && invariant(cond.expression(0).expression(0), Set.of(i))
                && (test.LT() != null || test.LE() != null) && (lhs.getText().equals(i) || square)
                && invariant(test.expression(1), Set.of(i))) {
            String group = label("div.check"), body = label("div.group");
            jump(group);
            startBlock(group);
            // The peeled prefix ends at a multiple of six
            Value base = emitValue(index);
            Value last = addConstant(base.operand(), 5);
            // Prove the full interval valid without wrapping
            String safe = temporary("icmp ule " + base.typed() + ", " + ((square ? 46340 : Integer.MAX_VALUE) - 5));
            blockValues.put(dst.pointer(), last);
            branch(temporary("and i1 " + safe + ", " + compare(test)), body, done);
            startBlock(body);
            // Only offsets 1 and 5 are coprime to 2 and 3
            for (int step : new int[]{1, 5}) {
                store(dst, addConstant(base.operand(), step));
                visit(choice);
            }
            store(dst, addConstant(base.operand(), 6));
            jump(group);
        } else jump(done);
        // Resume at the first untested divisor
        startBlock(done);
    }

    // 6.8 Choose loop optimizations
    // Walk a contiguous int array until a comparison fails
    private boolean pointerScan(Splc.ExpressionContext test, String index, int delta) {
        int side = test.expression(0).LBRACK() != null ? 0 : 1;
        var cell = test.expression(side);
        var limit = test.expression(1 - side);
        if (cell.LBRACK() == null || cell.expression(0).getChildCount() != 1
                || !cell.expression(1).getText().equals(index)) return false;
        Address array = lookup(cell.expression(0).getText());
        // Keep variable-pivot scans on the index path
        if (array.type().element() != INT || limit.Number() == null) return false;
        // Compute the first address and fixed operand once
        String begin = emitAddress(cell).pointer();
        Value bound = emitValue(limit);
        String entry = currentBlock, loop = label("scan.ptr"), end = label("scan.end");
        jump(loop);
        startBlock(loop);
        String ptr = temporary("phi ptr [" + begin + ", %" + entry + "], [%" + loop + ".next, %" + loop + "]");
        Value item = new Value(INT, emitTemporary("load i32, ptr " + ptr));
        instruction("%" + loop + ".next = getelementptr i32, ptr " + ptr + ", i64 " + delta);
        String args = side == 0 ? item.typed() + ", " + bound.operand() : bound.typed() + ", " + item.operand();
        branch(temporary(binaryOpcode(test.getChild(1).getText()) + " " + args), loop, end);
        // Recover the final index from the stopping address
        startBlock(end);
        String stop = temporary("ptrtoint ptr " + ptr + " to i64");
        String base = temporary("ptrtoint ptr " + array.pointer() + " to i64");
        String bytes = temporary("sub i64 " + stop + ", " + base);
        String offset = temporary("ashr i64 " + bytes + ", 2");
        store(lookup(index), new Value(INT, temporary("trunc i64 " + offset + " to i32")));
        return true;
    }

    // Carry a single scan index across iterations
    private boolean scanIndex(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var body = loop.block().statement();
        if (body.size() != 1 || body.get(0).expressionStatement() == null || !comparison(test)
                || test.expression().stream().noneMatch(e -> e.LBRACK() != null)
                || !test.expression().stream().allMatch(e -> simpleLocation(e) || simpleValue(e))) return false;
        var step = laneWrite(body.get(0));
        if (step == null || step.expression(0).getChildCount() != 1) return false;
        var index = step.expression(0);
        Address dst = lookup(index.getText());
        if (!dst.privateScalar() || !unitUpdate(step.expression(1), index.getText())) return false;
        int delta = step.expression(1).PLUS() != null ? 1 : -1;
        if (pointerScan(test, index.getText(), delta)) return true;
        // Use the original stopping test before every increment
        String entry = currentBlock, scan = label("scan.index"), done = label("scan.end");
        Value initial = emitValue(index);
        jump(scan);
        startBlock(scan);
        String pos = temporary("phi i32 [" + initial.operand() + ", %" + entry + "], [%" + scan + ".next, %" + scan + "]");
        blockValues.put(dst.pointer(), new Value(INT, pos));
        instruction("%" + scan + ".next = add i32 " + pos + ", " + delta);
        branch(compare(test), scan, done);
        // Publish the first index that failed the test
        startBlock(done);
        store(dst, new Value(INT, pos));
        return true;
    }

    // Small dynamic loops with one straight-line back edge
    private boolean stateLoop(Splc.WhileStatementContext loop) {
        var test = inner(loop.expression());
        var body = loop.block().statement();
        if (!comparison(test) || body.isEmpty() || body.size() > 4
                || loop.getSourceInterval().length() > 90) return false;
        // Only private integer slots can stay in SSA
        Map<String, Splc.ExpressionContext> slots = new LinkedHashMap<>();
        Set<String> locals = new HashSet<>();
        for (var s : body) {
            if (s.localVarDef() != null) {
                var decl = s.localVarDef().variableDecl();
                if (decl.type().INT() == null || !decl.arrayDimension().isEmpty()) return false;
                locals.add(decl.Identifier().getText());
                continue;
            }
            // Both bounds of a binary search can be updated by select
            var choice = s.ifStatement();
            if (choice == null && s.expressionStatement() == null
                    || choice != null && !comparison(inner(choice.expression()))) return false;
            int arms = choice == null ? 1 : choice.block().size();
            for (int k = 0; k < arms; k++) {
                var w = choice == null ? laneWrite(s) : singleWrite(choice.block(k), List.of());
                if (w == null || w.expression(0).getChildCount() != 1 || locals.contains(w.expression(0).getText())) return false;
                Address dst = lookup(w.expression(0).getText());
                if (!dst.privateScalar()) return false;
                slots.put(dst.pointer(), w.expression(0));
            }
        }
        if (slots.isEmpty() || slots.size() > 4) return false;
        // Keep calls and extra control flow on the general path
        for (var node : Trees.findAllRuleNodes(loop, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.AND() != null || e.OR() != null || e.Identifier() != null && e.LPAREN() != null
                    || e.ASSIGN() != null && !(e.getParent() instanceof Splc.ExpressionStatementContext)) return false;
        }
        String entry = currentBlock, bodyLabel = label("state.body"), end = label("state.end");
        Map<String, Value> first = new LinkedHashMap<>();
        slots.forEach((ptr, src) -> first.put(ptr, emitValue(src)));
        branch(compare(test), bodyLabel, end);
        startBlock(bodyLabel);
        // Use the previous iteration's values
        int mark = ir.length();
        for (String ptr : slots.keySet()) blockValues.put(ptr, new Value(INT, "%v" + nextValue++));
        var carried = new HashMap<>(blockValues);
        visit(loop.block());
        String repeat = compare(test);
        // Fill in the back edge once its operands are known
        StringBuilder phis = new StringBuilder();
        Map<String, String> inputs = new LinkedHashMap<>();
        for (String ptr : slots.keySet()) {
            String pair = "phi i32 [" + first.get(ptr).operand() + ", %" + entry
                    + "], [" + pending.remove(ptr).operand() + ", %" + bodyLabel + "]";
            inputs.put(ptr, pair);
            phis.append("  ").append(carried.get(ptr).operand()).append(" = ").append(pair).append('\n');
        }
        ir.insert(mark, phis);
        branch(repeat, bodyLabel, end);
        startBlock(end);
        // Zero trips keep the incoming values
        inputs.forEach((ptr, pair) -> store(lookup(slots.get(ptr).getText()), new Value(INT, temporary(pair))));
        return true;
    }

    // Match adjacent cells in a one-dimensional integer array
    private Splc.ExpressionContext previousCell(Splc.BlockContext block, Batch plan) {
        var code = block.statement();
        String i = plan.index().getText();
        if (Math.abs(plan.step()) != 1 || !lookup(i).privateScalar() || code.isEmpty() || code.size() > 2) return null;
        var choice = code.get(0).ifStatement();
        if (choice != null) {
            if (sharedWrite(choice) != 0 || choice.block(0).statement().size() + code.size() != 3) return null;
            var test = inner(choice.expression());
            if (!(comparison(test) ? test.expression() : List.of(test)).stream()
                    .allMatch(e -> cheapArm(e, new HashSet<>()))) return null;
        } else if (code.size() != 2) return null;
        var step = code.size() == 2 ? code.get(1) : choice.block(0).statement(1);
        if (!assigns(step, i, i + (plan.step() > 0 ? "+1" : "-1"))) return null;
        var w = laneWrite(code.get(0));
        if (w == null || !cheapArm(w.expression(1), new HashSet<>())) return null;
        var dst = w.expression(0);
        if (dst.LBRACK() == null || dst.expression(0).getChildCount() != 1) return null;
        String base = dst.expression(0).getText();
        if (lookup(base).type().element() != INT) return null;
        // A forward recurrence or a descending stack reduction
        String index = dst.expression(1).getText();
        String prev = null;
        if (index.equals(i)) prev = i + (plan.step() > 0 ? "-1" : "+1");
        if (plan.step() < 0 && index.equals(i + "-2")) prev = i + "-1";
        if (plan.step() < 0 && index.equals(i + "-1")) prev = i;
        if (prev == null) return null;
        for (var node : Trees.findAllRuleNodes(w.expression(1), Splc.RULE_expression)) {
            var read = (Splc.ExpressionContext) node;
            if (read.getText().equals(base + "[" + prev + "]")) return read;
        }
        return null;
    }

    // Two multiply-add steps share one dependency on the accumulator
    private boolean pairedSteps(Splc.BlockContext block, Batch plan, int count) {
        var code = block.statement();
        String i = plan.index().getText();
        if (code.size() != 2 || !updates(code.get(1), i) || code.get(0).expressionStatement() == null) return false;
        var w = laneWrite(code.get(0));
        if (w == null || w.expression(0).getChildCount() != 1) return false;
        String x = w.expression(0).getText();
        var rhs = inner(w.expression(1));
        if (x.equals(i) || !lookup(x).privateScalar() || rhs.expression().size() != 2
                || (rhs.PLUS() == null && rhs.MINUS() == null)) return false;
        var mul = inner(rhs.expression(0));
        var term = rhs.expression(1);
        if (mul.MUL() == null || !cheapArm(term, new HashSet<>())
                || Trees.findAllTokenNodes(term, Splc.Identifier).stream().anyMatch(t -> t.getText().equals(x))) return false;
        int side = mul.expression(0).getText().equals(x) ? 0 : 1;
        if (!mul.expression(side).getText().equals(x) || !invariant(mul.expression(1 - side), Set.of(x, i))) return false;
        Value c = emitValue(mul.expression(1 - side));
        String square = temporary("mul " + c.typed() + ", " + c.operand());
        String state = emitValue(w.expression(0)).operand();
        // x' = x*c*c +/- (a*c + b), with plain i32 arithmetic
        for (int k = 0; k < count; k += 2) {
            Value a = emitValue(term);
            visit(code.get(1));
            Value b = emitValue(term);
            visit(code.get(1));
            String scaled = temporary("mul " + a.typed() + ", " + c.operand());
            String pair = temporary("add " + b.typed() + ", " + scaled);
            String product = temporary("mul i32 " + state + ", " + square);
            state = temporary((rhs.PLUS() != null ? "add" : "sub") + " i32 " + product + ", " + pair);
        }
        store(lookup(x), new Value(INT, state));
        return true;
    }

    // Choose one arm for all full batches. Leave the short tail alone.
    private boolean invariantBranch(Splc.BlockContext block, Batch plan, Set<String> written) {
        var code = block.statement();
        if (code.size() != 2 || code.get(0).ifStatement() == null || !updates(code.get(1), plan.index().getText())) return false;
        var choice = code.get(0).ifStatement();
        var test = inner(choice.expression());
        if (choice.ELSE() == null || choice.getSourceInterval().length() > 64
                || !(comparison(test) ? test.expression() : List.of(test)).stream().allMatch(e -> invariant(e, written))) return false;
        // Bound code size and exclude control transfers
        for (var arm : choice.block()) {
            if (arm.statement().size() != 1) return false;
            var stmt = arm.statement(0);
            var w = laneWrite(stmt);
            if (stmt.expressionStatement() == null || w == null || !simpleLocation(w.expression(0))
                    || !cheapArm(w.expression(1), new HashSet<>())) return false;
        }
        String choose = label("invariant.test"), tail = label("invariant.end");
        String[] paths = {label("invariant.yes"), label("invariant.no")};
        // Check the trip count before reading the flag
        batchTest(plan, choose, tail, UNROLL_FACTOR);
        startBlock(choose);
        emitCondition(test, paths[0], paths[1]);
        for (int side = 0; side < 2; side++) {
            startBlock(paths[side]);
            scalarBatch = true;
            batchIndex = emitValue(plan.index()).operand();
            for (int k = 0; k < UNROLL_FACTOR; k++) {
                visit(choice.block(side));
                visit(code.get(1));
            }
            scalarBatch = false;
            batchTest(plan, paths[side], tail, UNROLL_FACTOR);
        }
        startBlock(tail);
        nonnegativeIndex = false;
        return true;
    }

    // Limit code growth on branch-heavy scalar loops
    private int scalarWidth(Splc.BlockContext body) {
        int branches = Trees.findAllRuleNodes(body, Splc.RULE_ifStatement).size();
        if (branches >= 6) return 4;
        if (branches >= 4) return 8;
        return UNROLL_FACTOR;
    }

    // Generate grouped and scalar loops
    private Void originalLoop(Splc.WhileStatementContext ctx) {
        // A complete replacement needs no further loop
        if (histogram(ctx) || foldRepeated(ctx) || scanIndex(ctx)) return null;
        // Try partial shortcuts before the generic loop
        peelDivisors(ctx);
        repeatedRemainder(ctx);
        columnGroups(ctx);
        // Remember where a periodic recurrence can retry
        String retry = advanceState(ctx);
        boolean advanced = retry != null;
        var test = ctx.expression();
        Set<String> written = new HashSet<>();
        // Collect assignments and local declarations
        findWrites(ctx, written, true);
        // Move safe invariant expressions before entry
        hoist(ctx.block(), written);
        // Try a scan before a counted loop
        Batch plan = skipScanGroups(ctx) ? null : batchPlan(ctx);
        if (plan == null && !advanced && stateLoop(ctx)) return null;
        if (plan != null) {
            // Expand known short loops directly
            if (inner(test).NEQ() == null && expandShortLoop(plan, ctx.block())) return null;
            // Try a wide comparison before general vectorization
            if (inner(test).NEQ() == null) compareScan(ctx.block(), plan);
            // Special loops leave only their scalar tail
            if (inner(test).LT() != null) extremeScan(ctx, plan);
            if (interleave(ctx.block(), plan) || !advanced && skipCycles(ctx, plan)) plan = null;
            else if (inner(test).NEQ() == null && shortDot(ctx.block(), plan)) plan = null;
        }
        // 6.9 Emit batches and the scalar tail
        if (plan != null) {
            // Prove unit-step indices stay nonnegative
            nonnegativeIndex = inner(test).NEQ() == null && plan.step() == 1 && plan.op().equals("icmp slt")
                    && emitValue(plan.index()).operand().matches("[0-9]{1,9}");
            // Check packing and data dependencies
            // Only forward unit steps use a shared bounds check
            guardedLength = plan.step() == 1 ? Long.MAX_VALUE : 0;
            var lanes = vectorPlan(ctx.block(), plan);
            if (lanes == null) {
                guardedLength = 0;
                fixedColumn = null;
            }
            // Mark functions that emit packed instructions
            if (lanes != null) {
                usesVectors = true;
                // Compute shared reciprocals outside the batch
                divisors.forEach(this::prepareDivisor);
            } else {
                prepareDivision(ctx.block(), written);
            }
            // Choose groups from largest to smallest
            int[] groups;
            // Preserve scalar order when unrolling
            if (lanes == null && !advanced && invariantBranch(ctx.block(), plan, written)) groups = new int[0];
            else if (lanes == null) groups = new int[]{advanced ? UNROLL_FACTOR : scalarWidth(ctx.block())};
            // Allow prefetch distance for large tables
            else if (plan.step() == 1 && gather.stream().anyMatch(this::largeStream)) groups = new int[]{96, 8};
            // Shorter groups for gathers, paired updates and overlap checks
            else if (!gather.isEmpty() || lanes.size() > 1 || fixedColumn != null) groups = new int[]{32, 8};
            // Larger groups for single filtered reductions
            else if (laneTarget == null && lanes.get(0).flag() != null) groups = new int[]{128, 64, 32, 8};
            else groups = new int[]{64, 32, 8};
            // Resume vector batches after the ordered group
            String resume = null;
            if (fixedColumn != null) {
                resume = label("batch.retry");
                jump(resume);
                startBlock(resume);
            }
            // Test remaining iterations at each smaller width
            for (int count : groups) {
                // Distinguish main and remainder loops
                String batch = label(count == groups[0] ? "batch.body" : count == 8 ? "tail.body" : "mid.body");
                String tail = label("while.cond");
                // Prepare a jump table only for scalar chains
                if (lanes == null) prepareChain(ctx.block(), plan, tail);
                // Read the first element only after the full-batch guard
                var cell = lanes == null && !advanced && chainRead == null ? previousCell(ctx.block(), plan) : null;
                String init = cell == null ? batch : label("carry.init");
                batchTest(plan, init, tail, count);
                Value seed = null;
                if (cell != null) {
                    startBlock(init);
                    seed = emitValue(cell);
                    jump(batch);
                }
                startBlock(batch);
                int phiPos = ir.length();
                // Capture the first index once
                batchIndex = emitValue(plan.index()).operand();
                if (nonnegativeIndex) {
                    // A full group bounds its first index
                    long bound = upper(plan.limit().getText());
                    limits.put(batchIndex, (bound < 0 ? Integer.MAX_VALUE : bound) - count);
                }
                scalarBatch = lanes == null;
                if (cell != null) sharedValues.put(emitAddress(cell).pointer(), new Value(INT, "%" + batch + ".top"));
                if (lanes != null) {
                    // Emit the validated plans in order
                    for (var part : lanes) emitVectorBatch(plan, part, count);
                } else if (advanced || !pairedSteps(ctx.block(), plan, count) && !groupSum(ctx.block(), plan, count)) {
                    // Preserve order for dependent iterations
                    for (int k = 0; k < count; k++) visit(ctx.block());
                }
                if (cell != null) {
                    // Seed the next batch with the previous array write
                    ir.insert(phiPos, "  %" + batch + ".top = phi i32 [" + seed.operand() + ", %" + init
                            + "], [" + lastArrayWrite.operand() + ", %" + batch + "]\n");
                }
                // End the chain shortcut before the next group
                chainRead = null;
                // Clear assumptions tied to this batch
                scalarBatch = false;
                batchIndex = null;
                nonnegativeIndex = false;
                // Test the next group before repeating
                // Recheck the phase when a retry label exists
                if (!terminated) batchTest(plan, advanced && !retry.isEmpty() ? retry : batch, tail, count);
                // Continue with smaller groups
                startBlock(tail);
            }
            if (fixedColumn != null) {
                // Only the group containing the overwritten column needs scalar order
                fixedColumn = null;
                String overlap = label("batch.ordered"), rest = label("batch.last");
                batchTest(plan, overlap, rest, 8);
                startBlock(overlap);
                for (int k = 0; k < 8; k++) visit(ctx.block());
                jump(resume);
                startBlock(rest);
            }
            guardedLength = 0;
        }
        // Handle leftovers and unrecognized loops
        String body = label("while.body");
        String end = label("while.end");
        // Check the condition before entering
        emitCondition(test, body, end);
        // Reach the body only on a true condition
        startBlock(body);
        // Visit the original body
        visit(ctx.block());
        // Repeat unless the body already terminated
        if (!terminated) emitCondition(test, body, end);
        // Continue after the loop
        startBlock(end);
        return null;
    }

    // 7. Expressions and calls
    // Keep expression effects and discard the result
    @Override public Void visitExpressionStatement(Splc.ExpressionStatementContext ctx) {
        emitValue(ctx.expression());
        return null;
    }

    // 7.1 Look up names and compute addresses
    // Resolve the nearest visible declaration
    private Address lookup(String name) {
        // Search from inner to outer scopes
        for (Map<String, Address> scope : scopes) {
            Address address = scope.get(name);
            if (address != null) {
                // Stop at the first match
                return address;
            }
        }
        // Report an unresolved name
        throw new IllegalArgumentException("Unknown variable: " + name);
    }

    // Find storage without loading its contents
    private Address emitAddress(Splc.ExpressionContext ctx) {
        // Keep one contiguous column per integer field
        if (ctx.DOT() != null && ctx.expression(0).LBRACK() != null) {
            var item = ctx.expression(0);
            String name = item.expression(0).getText();
            // Use column layout only for eligible arrays
            if (splitRecords.contains(name)) {
                var data = lookup(name);
                // Recover the field ordinal from the struct
                int field = data.type().element().fields().get(ctx.Identifier().getText()).index();
                String row = emitValue(item.expression(1)).operand();
                // Offset by whole columns, then by row
                return new Address(INT, temporary("getelementptr [" + data.type().length() + " x i32], ptr "
                        + data.pointer() + ", i32 " + field + ", i32 " + row));
            }
        }
        // Use the ordinary layout for all other objects
        if (ctx.DOT() != null || ctx.LBRACK() != null) {
            // Resolve the enclosing object first
            Address base = emitAddress(ctx.expression(0));
            String origin = base.pointer();
            Type type;
            String index;
            // Look up a named struct member
            if (ctx.DOT() != null) {
                Field field = base.type().fields().get(ctx.Identifier().getText());
                type = field.type();
                // Use its fixed field number
                index = Integer.toString(field.index());
            } else {
                // Descend one array dimension
                type = base.type().element();
                // Evaluate the subscript exactly once
                index = emitValue(ctx.expression(1)).operand();
                // Reuse the global base for indirect reads and writes
                if (scalarBatch && base.type().element() == INT && index.startsWith("%")
                        && !index.equals(batchIndex) && !offsets.containsKey(index)) {
                    if (origin.startsWith("@")) origin = temporary("freeze ptr " + origin);
                    // Share the widened index, preserving its sign when needed
                    String op = upper(index) >= 0 ? "zext" : "sext";
                    String wide = temporary(op + " i32 " + index + " to i64");
                    return new Address(type, temporary("getelementptr " + base.type().llvm() + ", ptr "
                            + origin + ", i32 0, i64 " + wide));
                }
                Offset offset = offsets.get(index);
                // Recognize offsets within this batch
                if (offset != null && offset.base().equals(batchIndex)
                        && offset.amount() >= Math.min(0, batchSpan) && offset.amount() <= Math.max(0, batchSpan)) {
                    // Compute the first element's address
                    String first = temporary("getelementptr " + base.type().llvm() + ", ptr "
                            + base.pointer() + ", i32 0, i32 " + batchIndex);
                    // Step by a constant element count
                    return new Address(type, temporary("getelementptr " + type.llvm() + ", ptr "
                            + first + ", i32 " + offset.amount()));
                }
            }
            // Stay in the object, then index inside
            String pointer = temporary("getelementptr " + base.type().llvm() + ", ptr "
                    + origin + ", i32 0, i32 " + index);
            // Preserve the selected element type
            return new Address(type, pointer);
        }
        // Look up a plain variable
        if (ctx.Identifier() != null && ctx.LPAREN() == null) {
            return lookup(ctx.Identifier().getText());
        }
        // Parentheses preserve assignable storage
        if (ctx.LPAREN() != null && ctx.Identifier() == null) {
            return emitAddress(ctx.expression(0));
        }
        // Materialize a returned aggregate
        Value value = emitValue(ctx);
        Address address = allocate(value.type());
        // Keep a local addressable copy
        store(address, value);
        return address;
    }

    // 7.2 Inline a function body
    // Expand a small function in place
    private Value inlineCall(Splc.FunctionDefContext callee, Map<String, Address> arguments) {
        // Save the caller's scopes
        var caller = scopes;
        scopes = new ArrayDeque<>();
        // Share only the global scope
        scopes.push(caller.getLast());
        // Bind the callee's parameters
        scopes.push(arguments);
        // Track nested expansion depth
        inlineDepth++;
        var statements = callee.block().statement();
        // Separate the final return from earlier statements
        int last = statements.size() - 1;
        Value result;
        // Handle a guarded return
        if (inlineReturns(callee.block())) {
            var test = statements.get(0).ifStatement();
            // Find the alternative return
            var no = alternate(callee.block());
            // Evaluate the guard before either value
            String condition = compare(test.expression());
            // The true expression is safe to compute eagerly
            Value a = emitValue(test.block(0).statement(0).returnStatement().expression());
            // Select only when both values are safe
            if (returnsValue(no)) {
                result = select(condition, a, emitValue(no.returnStatement().expression()));
            } else {
                // Record the first incoming block
                String left = currentBlock;
                // Isolate the guarded expression
                String more = label("call.more");
                String end = label("call.end");
                // Skip it on the true path
                branch(condition, end, more);
                startBlock(more);
                // Evaluate only on the false path
                Value b = emitValue(no.returnStatement().expression());
                // Nested expressions can change blocks
                String right = currentBlock;
                jump(end);
                startBlock(end);
                // Merge values by actual predecessor
                result = new Value(INT, temporary("phi i32 [ " + a.operand() + ", %" + left
                        + " ], [ " + b.operand() + ", %" + right + " ]"));
            }
        } else {
            // Emit statements before the final return
            for (int i = 0; i < last; i++) visit(statements.get(i));
            // Use the returned expression directly
            result = emitValue(statements.get(last).returnStatement().expression());
        }
        // Drop writes to expired inline slots
        for (Address local : arguments.values()) pending.remove(local.pointer());
        inlineDepth--;
        // Restore the caller's scopes
        scopes = caller;
        return result;
    }

    // 7.3 Evaluate arguments and call
    // Generate a function call
    private Value emitCall(Splc.ExpressionContext ctx) {
        String name = ctx.Identifier().getText();
        // Read the registered signature
        Function function = functions.get(name);
        // Cap nested inlining at two levels
        var callee = inlineDepth < 2 ? smallFunctions.get(name) : null;
        // Limit growth inside an expanded call
        if (callee != null && inlineDepth > 0 && callee.block().getSourceInterval().length() > 32) callee = null;
        // Support calls without arguments
        List<Splc.ExpressionContext> arguments = ctx.argumentList() == null
                ? List.of() : ctx.argumentList().expression();
        // Separate inline bindings from call operands
        Map<String, Address> bindings = new HashMap<>();
        StringJoiner operands = new StringJoiner(", ");
        // Evaluate arguments left to right
        for (int i = 0; i < arguments.size(); i++) {
            var arg = arguments.get(i);
            // Follow the declared parameter type
            Type type = function.parameters().get(i);
            boolean array = type.element() != null;
            // Pass array addresses and other values
            String value = array ? emitAddress(arg).pointer() : emitValue(arg).operand();
            // Choose inline bindings or typed call operands
            if (callee != null) {
                // Bind each inlined parameter
                String param = callee.parameterList().parameter(i).variableDecl().Identifier().getText();
                bindings.put(param, parameter(type, value));
            } else {
                // Format a typed call operand
                operands.add((array ? "ptr" : type.llvm()) + " " + value);
            }
        }
        // Expand the body if eligible
        if (callee != null) return inlineCall(callee, bindings);
        // Otherwise emit a real call
        return new Value(function.result(), temporary("call " + function.result().llvm() + " "
                + function.name() + "(" + operands + ")"));
    }

    // 7.4 Short-circuit a logical value
    // Keep nested predicates in i1
    private String booleanBit(Splc.ExpressionContext e) {
        e = inner(e);
        if (comparison(e)) return compare(e);
        if (e.AND() != null || e.OR() != null) return emitLogical(e);
        if (e.NOT() != null) return temporary("xor i1 " + booleanBit(e.expression(0)) + ", true");
        return truth(emitValue(e));
    }

    // A later nonzero test can reuse the original bit
    private Value integerBit(String bit) {
        String result = temporary("zext i1 " + bit + " to i32");
        blockResults.put("icmp ne i32 " + result + ", 0", bit);
        limits.put(result, 1L);
        return new Value(INT, result);
    }

    // Keep the short-circuit result as one bit
    private String emitLogical(Splc.ExpressionContext ctx) {
        String range = rangeBit(ctx);
        if (range != null) return range;
        var lhs = inner(ctx.expression(0));
        var rhs = inner(ctx.expression(1));
        // Combine comparisons only for safe right operands
        if (comparison(lhs) && comparison(rhs) && rhs.expression().stream().allMatch(this::simpleValue)) {
            String op = ctx.AND() != null ? "and" : "or";
            // Combine one-bit comparison results
            String bits = temporary(op + " i1 " + compare(lhs) + ", " + compare(rhs));
            return bits;
        }
        // AND stops at false, OR stops at true
        boolean and = ctx.AND() != null;
        // Evaluate the left operand first
        String left = booleanBit(ctx.expression(0));
        // Record its final block
        String leftBlock = currentBlock;
        // Keep the right side in its own block
        String rightBlock = label("logic.rhs");
        String end = label("logic.end");
        // Skip right on false AND or true OR
        branch(left, and ? rightBlock : end, and ? end : rightBlock);
        startBlock(rightBlock);
        // Evaluate the required right operand
        String right = booleanBit(ctx.expression(1));
        // Record its actual predecessor
        String rightEnd = currentBlock;
        // Join from the block that produced the right value
        jump(end);
        // Join both paths
        startBlock(end);
        // Merge the shortcut and evaluated value
        String result = temporary("phi i1 [ " + (and ? "false" : "true") + ", %" + leftBlock
                + " ], [ " + right + ", %" + rightEnd + " ]");
        return result;
    }

    // 7.5 Fold constant offsets
    // Base operand and signed displacement
    private record Offset(String base, int amount) {}
    // Remember the base of each derived operand
    private final Map<String, Offset> offsets = new HashMap<>();

    // Fold successive constant offsets
    private Value addConstant(String operand, int amount) {
        // Evaluate literal additions directly
        if (operand.matches("-?[0-9]{1,10}")) {
            return new Value(INT, Integer.toString((int) Long.parseLong(operand) + amount));
        }
        // Find an earlier displacement
        Offset old = offsets.get(operand);
        if (old != null) {
            // Reuse the original base
            operand = old.base();
            amount += old.amount();
        }
        // Drop a zero net offset
        if (amount == 0) return new Value(INT, operand);
        String result = temporary("add i32 " + operand + ", " + amount);
        // Record the offset for later addresses
        offsets.put(result, new Offset(operand, amount));
        // Preserve bounds only for safe forward offsets
        long bound = upper(operand);
        if (bound >= 0 && amount >= 0 && bound + amount <= Integer.MAX_VALUE)
            limits.put(result, bound + amount);
        return new Value(INT, result);
    }

    // 7.6 Read expression values
    // Reuse a different pair in (a op b) op c
    private Value reusePair(Splc.ExpressionContext expr) {
        if ((expr.PLUS() == null && expr.MUL() == null) || expr.expression().size() != 2) return null;
        var pair = inner(expr.expression(0));
        var c = inner(expr.expression(1));
        if (pair.expression().size() != 2 || (expr.PLUS() != null ? pair.PLUS() : pair.MUL()) == null) return null;
        var a = inner(pair.expression(0));
        var b = inner(pair.expression(1));
        // Use only current private scalar values, never speculative loads
        String[] values = new String[3];
        var terms = List.of(a, b, c);
        for (int n = 0; n < 3; n++) {
            var e = terms.get(n);
            if (e.getChildCount() != 1 || e.Identifier() == null) return null;
            Address slot = lookup(e.getText());
            if (!slot.privateScalar()) return null;
            Value v = blockValues.get(slot.pointer());
            if (v != null) values[n] = v.operand();
        }
        String op = expr.PLUS() != null ? "add i32 " : "mul i32 ";
        if (values[2] == null) return null;
        if (values[0] != null && values[1] != null && blockResults.containsKey(op + values[0] + ", " + values[1])) return null;
        // Plain i32 addition and multiplication are associative
        for (int i = 0; i < 2; i++) {
            if (values[i] == null) continue;
            String known = blockResults.get(op + values[i] + ", " + values[2]);
            if (known == null) continue;
            Value rest = emitValue(i == 0 ? b : a);
            String result = temporary(op + known + ", " + rest.operand());
            blockResults.put(op + rest.operand() + ", " + known, result);
            return new Value(INT, result);
        }
        return null;
    }

    // Evaluate an expression to a typed operand
    private Value emitValue(Splc.ExpressionContext ctx) {
        // Start the next group while this group runs
        if (ctx == chainRead) {
            // Fetch the fourth successor at the start of each group
            if (hop == 0) {
                String ptr = temporary("getelementptr i32, ptr " + JUMP_TABLE + ", " + emitValue(ctx.expression(1)).typed());
                ahead = emitTemporary("load i32, ptr " + ptr);
                // Carry the table's proven bound to the shortcut
                Long bound = arrayBounds.get(column(ctx));
                if (bound != null) limits.put(ahead, bound);
            }
            // The first three reads still run in order
            if (++hop == HOPS) {
                hop = 0;
                // Replace only the fourth read
                return new Value(INT, ahead);
            }
        }
        // Reuse a loop-invariant result
        Value cached = hoisted.get(ctx);
        if (cached != null) return cached;
        // Return integer literals directly
        if (ctx.Number() != null) {
            return new Value(INT, ctx.Number().getText());
        }
        // Read variables, elements or fields
        if (ctx.DOT() != null || ctx.LBRACK() != null
                || (ctx.Identifier() != null && ctx.LPAREN() == null)) {
            // Get the address before loading
            Address address = emitAddress(ctx);
            // Separate scalar and shared memory
            Map<String, Value> values = address.scalar() ? blockValues : sharedValues;
            // Prefer a known or constant value
            Value known = values.getOrDefault(address.pointer(), constants.get(address.pointer()));
            if (known != null) return known;
            // Load only on a cache miss
            Value loaded = new Value(address.type(), emitTemporary("load " + address.type().llvm()
                    + ", ptr " + address.pointer()));
            // Restore the signed value of a compact element
            if (address.type() == SHORT) loaded = new Value(INT, temporary("sext " + loaded.typed() + " to i32"));
            // Reuse proven element bounds across loops
            if (ctx.LBRACK() != null || ctx.DOT() != null) {
                Long bound = arrayBounds.get(column(ctx));
                // Attach the bound to the loaded register
                if (bound != null) limits.put(loaded.operand(), bound);
            }
            // Remember the value until invalidated
            values.put(address.pointer(), loaded);
            return loaded;
        }
        // Distinguish calls from grouping
        if (ctx.LPAREN() != null) {
            return ctx.Identifier() != null ? emitCall(ctx) : emitValue(ctx.expression(0));
        }
        // 7.7 Assign and evaluate operators
        // Evaluate assignment in source order
        if (ctx.ASSIGN() != null) {
            // Resolve the destination first
            Address target = emitAddress(ctx.expression(0));
            // Recursively evaluate the entire right side
            Value value = emitValue(ctx.expression(1));
            // Commit or defer the write
            store(target, value);
            // Return the value for chained assignments
            return value;
        }
        // Preserve logical short circuits
        if (ctx.AND() != null || ctx.OR() != null) {
            return integerBit(emitLogical(ctx));
        }
        // Negate a predicate before extending it
        if (ctx.NOT() != null) {
            var x = inner(ctx.expression(0));
            if (comparison(x) || x.NOT() != null || x.AND() != null || x.OR() != null)
                return integerBit(booleanBit(ctx));
        }
        // Check earlier assignments before emitting another pair
        Value reused = reusePair(ctx);
        if (reused != null) return reused;
        // Evaluate the left operand
        Value left = emitValue(ctx.expression(0));
        // Handle one operand before binary operators
        if (ctx.expression().size() == 1) {
            // Unary plus leaves the value unchanged
            if (ctx.PLUS() != null) {
                return left;
            }
            // Negate by subtracting from zero
            if (ctx.MINUS() != null) {
                return new Value(INT, temporary("sub i32 0, " + left.operand()));
            }
            // Logical negation tests for zero
            String result = temporary("icmp eq " + left.typed() + ", 0");
            // Return an integer zero or one
            return integerBit(result);
        }
        // Evaluate the right operand exactly once
        Value right = emitValue(ctx.expression(1));
        String operator = ctx.getChild(1).getText();
        // Fold a constant increment or decrement
        if ((ctx.PLUS() != null || ctx.MINUS() != null) && right.operand().matches("-?[0-9]{1,10}")) {
            int delta = (int) Long.parseLong(right.operand());
            return addConstant(left.operand(), ctx.PLUS() != null ? delta : -delta);
        }
        // Handle SPL exponentiation separately
        if (operator.equals("^")) {
            // Expand small literal exponents
            if (right.operand().matches("[0-9]{1,2}")) {
                return new Value(INT, power(left.operand(), Integer.parseInt(right.operand()), "i32 "));
            }
            // Delegate remaining powers to the runtime
            return new Value(INT, temporary("call i32 @__spl_pow(" + left.typed()
                    + ", " + right.typed() + ")"));
        }
        // Evaluate operands before simplifying division
        if ((operator.equals("/") || operator.equals("%")) && right.operand().matches("[0-9]{1,10}")) {
            long divisor = Long.parseLong(right.operand());
            // Require a positive signed divisor
            if (divisor > 0 && divisor <= Integer.MAX_VALUE) {
                boolean mod = operator.equals("%");
                // Try one signed correction before reciprocal division
                if (mod && Integer.bitCount((int) divisor) > 1 && upper(left.operand()) < 0) {
                    var sum = inner(ctx.expression(0));
                    if ((sum.PLUS() != null || sum.MINUS() != null) && sum.expression().size() == 2
                            && maxAbs(sum.expression(0)) + maxAbs(sum.expression(1)) < 2 * divisor) {
                        return smallRemainder(left, (int) divisor);
                    }
                }
                Value value = divideByConstant(left, (int) divisor, mod);
                // Propagate the tighter quotient or remainder bound
                long bound = upper(left.operand());
                if (bound >= 0) limits.put(value.operand(), mod ? Math.min(bound, divisor - 1) : bound / divisor);
                return value;
            }
        }
        // Reuse the scale chosen at loop entry
        Reciprocal scale = reciprocals.get(ctx);
        if (scale != null) return fastDivide(left, scale, ctx.MOD() != null);
        // Look for an existing quotient
        if (ctx.MOD() != null) {
            // Match both operands in this block
            String q = blockResults.get("sdiv " + left.typed() + ", " + right.operand());
            // Share division even when remainder comes first
            if (q == null && divisions.contains(ctx.expression(0).getText() + "/" + ctx.expression(1).getText())) {
                q = temporary("sdiv " + left.typed() + ", " + right.operand());
            }
            if (q != null) {
                // Subtract quotient times divisor
                String product = temporary("mul i32 " + q + ", " + right.operand());
                return new Value(INT, temporary("sub " + left.typed() + ", " + product));
            }
        }
        // Emit the remaining binary operation
        String opcode = binaryOpcode(operator);
        String result = temporary(opcode + " " + left.typed() + ", " + right.operand());
        // Cache reversed operands for commutative operations
        if (operator.equals("+") || operator.equals("*")) {
            blockResults.put(opcode + " " + right.typed() + ", " + left.operand(), result);
            // Overflow invalidates the sign proof
            long a = upper(left.operand()), b = upper(right.operand());
            long bound = operator.equals("+") ? a + b : a * b;
            // Keep bounds only without signed overflow
            if (a >= 0 && b >= 0 && bound <= Integer.MAX_VALUE) limits.put(result, bound);
        }
        // Reuse the operand after inverse operations
        if (operator.equals("+")) {
            blockResults.put("sub i32 " + result + ", " + right.operand(), left.operand());
        } else if (operator.equals("-")) {
            // Addition can undo subtraction too
            blockResults.put("add i32 " + result + ", " + right.operand(), left.operand());
        }
        // Convert comparison bits to integers
        if (opcode.startsWith("icmp ")) return integerBit(result);
        return new Value(INT, result);
    }

    // 7.8 Map operators and branch on conditions
    // Square recursively for scalars or vectors
    private String power(String base, int exponent, String type) {
        // Power zero yields one
        if (exponent == 0) return "1";
        // Power one reuses the base
        if (exponent == 1) return base;
        // Compute the half power only once
        String half = power(base, exponent / 2, type);
        String square = temporary("mul " + type + half + ", " + half);
        // Odd exponents need one extra factor
        return exponent % 2 == 0 ? square : temporary("mul " + type + square + ", " + base);
    }

    // Map SPL operators to LLVM instructions
    private String binaryOpcode(String operator) {
        return switch (operator) {
            // Integer arithmetic
            case "+" -> "add";
            case "-" -> "sub";
            case "*" -> "mul";
            // Signed division and remainder
            case "/" -> "sdiv";
            case "%" -> "srem";
            // Signed ordering comparisons
            case "<" -> "icmp slt";
            case "<=" -> "icmp sle";
            case ">" -> "icmp sgt";
            case ">=" -> "icmp sge";
            // Equality ignores signedness
            case "==" -> "icmp eq";
            case "!=" -> "icmp ne";
            default -> throw new IllegalArgumentException("Unknown operator: " + operator);
        };
    }

    // Branch directly on a condition
    private void emitCondition(Splc.ExpressionContext ctx, String whenTrue, String whenFalse) {
        // Unwrap grouped conditions
        if (ctx.LPAREN() != null && ctx.Identifier() == null) {
            emitCondition(ctx.expression(0), whenTrue, whenFalse);
        } else if (ctx.NOT() != null) {
            // Negation swaps the two destinations
            emitCondition(ctx.expression(0), whenFalse, whenTrue);
        } else if (ctx.AND() != null || ctx.OR() != null) {
            String range = rangeBit(ctx);
            if (range != null) {
                branch(range, whenTrue, whenFalse);
                return;
            }
            // Preserve logical evaluation order
            boolean and = ctx.AND() != null;
            String rhs = label("logic.rhs");
            // Route only necessary paths to the right
            emitCondition(ctx.expression(0), and ? rhs : whenTrue, and ? whenFalse : rhs);
            startBlock(rhs);
            // Reuse the original destinations
            emitCondition(ctx.expression(1), whenTrue, whenFalse);
        } else if (comparison(ctx)) {
            // Branch on the comparison bit directly
            branch(compare(ctx), whenTrue, whenFalse);
        } else {
            // Treat nonzero integers as true
            branch(truth(emitValue(ctx)), whenTrue, whenFalse);
        }
    }

    // 7.9 Divide by constants
    // A bounded sum needs at most one adjustment
    private Value smallRemainder(Value x, int divisor) {
        // For -2d < x < 2d, adjust at most once
        String high = temporary("icmp sge " + x.typed() + ", " + divisor);
        String low = temporary("icmp sle " + x.typed() + ", " + -divisor);
        // Negative remainders keep the dividend's sign
        Value reduced = select(high, addConstant(x.operand(), -divisor), x);
        return select(low, addConstant(x.operand(), divisor), reduced);
    }

    // Divide by a positive constant
    private Value divideByConstant(Value left, int divisor, boolean remainder) {
        // Division by one needs no instruction
        if (divisor == 1) {
            return remainder ? new Value(INT, "0") : left;
        }
        // At most one subtraction
        long max = upper(left.operand());
        // A dividend below the divisor remains unchanged by %
        if (max >= 0 && max < divisor) return remainder ? left : new Value(INT, "0");
        if (max >= 0 && max < 2L * divisor && Integer.bitCount(divisor) != 1) {
            // A quotient of zero or one needs only a comparison
            String ge = temporary("icmp uge " + left.typed() + ", " + divisor);
            // Subtract d exactly when x reaches d
            return remainder ? select(ge, addConstant(left.operand(), -divisor), left)
                    : new Value(INT, temporary("zext i1 " + ge + " to i32"));
        }
        // Use the nonnegative index proof
        if (nonnegativeIndex && batchIndex != null) {
            Offset offset = offsets.get(left.operand());
            // Require a bounded forward displacement
            if (remainder && offset != null && offset.base().equals(batchIndex)
                    && offset.amount() > 0 && offset.amount() < UNROLL_FACTOR) {
                // Compute the first remainder once
                Value base = divideByConstant(new Value(INT, batchIndex), divisor, true);
                // Reduce the displacement at compile time
                int delta = offset.amount() % divisor;
                // Equal residues need no adjustment
                if (delta == 0) return base;
                // Test for wraparound before adding
                String fits = temporary("icmp ult " + base.typed() + ", " + (divisor - delta));
                // Subtract one divisor when needed
                String add = temporary("select i1 " + fits + ", i32 " + delta + ", i32 " + (delta - divisor));
                return new Value(INT, temporary("add " + base.typed() + ", " + add));
            }
        }
        // Check whether a sign correction is necessary
        boolean nonnegative = upper(left.operand()) >= 0 || nonnegativeIndex && left.operand().equals(batchIndex);
        // Mask or shift only for proven nonnegative inputs
        if (nonnegative && Integer.bitCount(divisor) == 1) {
            String op = remainder ? "and " + left.typed() + ", " + (divisor - 1)
                    : "lshr " + left.typed() + ", " + Integer.numberOfTrailingZeros(divisor);
            return new Value(INT, temporary(op));
        }
        String quotient;
        // Signed division by a power of two
        if ((divisor & (divisor - 1)) == 0) {
            // Extract the sign mask
            String sign = temporary("ashr " + left.typed() + ", 31");
            // Bias negative inputs toward zero
            String bias = temporary("and i32 " + sign + ", " + (divisor - 1));
            String adjusted = temporary("add " + left.typed() + ", " + bias);
            // Shift the corrected dividend
            quotient = temporary("ashr i32 " + adjusted + ", " + Integer.numberOfTrailingZeros(divisor));
        } else {
            // Reserve precision for signed inputs
            int shift = 31 + (32 - Integer.numberOfLeadingZeros(divisor - 1));
            // Round the scaled reciprocal upward
            long multiplier = ((1L << shift) + divisor - 1) / divisor;
            // Cancel common powers of two
            int zeros = Long.numberOfTrailingZeros(multiplier);
            // Preserve the sign while widening
            String wide = temporary("sext " + left.typed() + " to i64");
            // Multiply in 64 bits
            String product = temporary("mul i64 " + wide + ", " + (multiplier >> zeros));
            // Undo the reciprocal scaling
            String scaled = temporary("ashr i64 " + product + ", " + (shift - zeros));
            // Keep the uncorrected quotient
            String floor = temporary("trunc i64 " + scaled + " to i32");
            // A nonnegative index needs no correction
            if (nonnegative) {
                quotient = floor;
            } else if (remainder && batchIndex != null && inlineDepth == 0 && divisions.isEmpty()) {
                // Correct the dividend in remainder-only batches
                String negative = temporary("icmp slt " + left.typed() + ", 0");
                // Subtract one divisor for negative inputs
                left = select(negative, addConstant(left.operand(), -divisor), left);
                quotient = floor;
            } else {
                // Correct negative quotients toward zero
                String correction = temporary("lshr " + left.typed() + ", 31");
                quotient = temporary("add i32 " + floor + ", " + correction);
            }
        }
        // Recover the signed remainder
        if (remainder) {
            String multiple = temporary("mul i32 " + quotient + ", " + divisor);
            // Subtract divisor times quotient
            return new Value(INT, temporary("sub " + left.typed() + ", " + multiple));
        }
        // Return the signed quotient
        return new Value(INT, quotient);
    }

    // 8. Tables, searches and cycles
    // Repeated counts of a[i] < key
    private Prefix preparePrefix(Splc.WhileStatementContext outer, Splc.WhileStatementContext scan,
                                 String key, String sum, int radius) {
        var guard = inner(outer.expression());
        boolean down = guard.GT() != null;
        // Accept strict bounds in either direction
        if (!down && guard.LT() == null || guard.expression(0).Identifier() == null
                || guard.expression(0).getChildCount() != 1 || guard.expression(1).getChildCount() != 1) return null;
        String rounds = guard.expression(0).getText();
        var steps = outer.block().statement();
        // Require one private counter with unit stride
        if (!assigns(steps.get(steps.size() - 1), rounds, rounds + (down ? "-1" : "+1"))
                || !lookup(rounds).privateScalar()) return null;
        // Match the inner count and its cursor update
        var body = scan.block().statement();
        String i = scan.expression().expression(0).getText();
        if (body.size() != 2 || !assigns(body.get(1), i, i + "+1")) return null;
        // Get the comparison from a branch or an added flag
        var test = body.get(0).ifStatement();
        Splc.ExpressionContext cmp;
        if (test != null) {
            // Recognize a guarded increment
            if (test.ELSE() != null || test.block(0).statement().size() != 1
                    || !assigns(test.block(0).statement(0), sum, sum + "+1")) return null;
            cmp = inner(test.expression());
        } else {
            // Also accept adding a comparison result
            var op = laneWrite(body.get(0));
            if (op == null || !op.expression(0).getText().equals(sum)) return null;
            var rhs = inner(op.expression(1));
            if (rhs.PLUS() == null || rhs.expression().size() != 2 || !rhs.expression(0).getText().equals(sum)) return null;
            // Take the right operand as the flag
            cmp = inner(rhs.expression(1));
        }
        if (!comparison(cmp)) return null;
        // Locate the threshold on either side
        int side = inner(cmp.expression(0)).getText().equals(key) ? 1 : 0;
        if (!inner(cmp.expression(1 - side)).getText().equals(key)) return null;
        var a = inner(cmp.expression(side));
        String predicate = cmp.getChild(1).getText();
        // Reverse the predicate when the key comes first
        if (side == 1) predicate = predicate.startsWith("<") ? ">" + predicate.substring(1)
                : predicate.startsWith(">") ? "<" + predicate.substring(1) : predicate;
        // Require one consecutive input stream
        if (a.LBRACK() == null || a.expression(0).getChildCount() != 1 || !a.expression(1).getText().equals(i)) return null;
        var base = lookup(a.expression(0).getText());
        int size = Integer.parseInt(scan.expression().expression(1).getText());
        // Avoid building a table for small scans
        if (base.type().element() != INT || size > base.type().length() || size < 128) return null;

        // Bucket t contains values strictly below t after the prefix pass
        // 8.1 Build prefix counts
        helpers.add("@scan.prefix = private global [32770 x i32] zeroinitializer");
        // Widen both endpoints before subtraction
        String highEnd = temporary("sext " + emitValue(guard.expression(down ? 0 : 1)).typed() + " to i64");
        String lowEnd = temporary("sext " + emitValue(guard.expression(down ? 1 : 0)).typed() + " to i64");
        String roundsLeft = temporary("sub i64 " + highEnd + ", " + lowEnd);
        // Build only when future queries repay the setup
        String ready = temporary("icmp sge i64 " + roundsLeft + ", " + Math.max(128, 8 * radius / size));
        String fill = label("prefix.fill"), count = label("prefix.count");
        String accumulate = label("prefix.sum"), end = label("prefix.end");
        // Skip setup when too few scans remain
        branch(ready, fill, end);
        startBlock(fill);
        // Clear the active range and its sentinels
        instruction("call void @llvm.memset.p0.i64(ptr @scan.prefix, i8 0, i64 " + (8 * radius + 8) + ", i1 false)");
        jump(count);
        startBlock(count);
        // Advance once per source element
        String j = temporary("phi i32 [0, %" + fill + "], [%" + count + ".next, %" + count + "]");
        String p = temporary("getelementptr i32, ptr " + base.pointer() + ", i32 " + j);
        String x = temporary("load i32, ptr " + p);
        // Detect values outside the query range
        String low = temporary("icmp slt i32 " + x + ", " + -radius);
        String high = temporary("icmp sge i32 " + x + ", " + radius);
        // Reserve slot zero for values below the range
        String pos = temporary("add i32 " + x + ", " + (radius + 1));
        String clipped = temporary("select i1 " + low + ", i32 0, i32 " + pos);
        // Route large values to the upper sentinel
        String slot = temporary("select i1 " + high + ", i32 " + (2 * radius + 1) + ", i32 " + clipped);
        String ptr = temporary("getelementptr i32, ptr @scan.prefix, i32 " + slot);
        // Add this occurrence to its frequency bin
        String old = temporary("load i32, ptr " + ptr);
        instruction("store i32 " + temporary("add i32 " + old + ", 1") + ", ptr " + ptr);
        instruction("%" + count + ".next = add i32 " + j + ", 1");
        // Finish counting before computing prefixes
        branch(temporary("icmp ult i32 %" + count + ".next, " + size), count, accumulate);
        startBlock(accumulate);
        // Start with the first nonsentinel slot
        String k = temporary("phi i32 [1, %" + count + "], [%" + accumulate + ".next, %" + accumulate + "]");
        String here = temporary("getelementptr i32, ptr @scan.prefix, i32 " + k);
        String prev = temporary("getelementptr i32, ptr " + here + ", i32 -1");
        // Add the prefix immediately to the left
        String total = temporary("add i32 " + temporary("load i32, ptr " + here) + ", " + temporary("load i32, ptr " + prev));
        instruction("store i32 " + total + ", ptr " + here);
        instruction("%" + accumulate + ".next = add i32 " + k + ", 1");
        // Include the last threshold used by lookups
        branch(temporary("icmp ult i32 " + k + ", " + (2 * radius)), accumulate, end);
        startBlock(end);
        // Return both the guard and the normalized comparison
        return new Prefix(ready, predicate);
    }

    // 8.2 Recognize histogram updates
    // A constant increment into bins[keys[i]]
    private boolean histogram(Splc.WhileStatementContext outer) {
        var top = outer.block().statement();
        // Detect a scan repeated by an outer loop
        boolean repeated = (top.size() == 3 || top.size() == 4) && top.get(1).whileStatement() != null;
        Splc.ExpressionContext edit = null;
        var loop = repeated ? top.get(1).whileStatement() : outer;
        var test = inner(loop.expression());
        var body = loop.block().statement();
        // Require a fixed upper limit and a single increment
        if (body.size() != 2 || test.LT() == null || test.expression(0).getChildCount() != 1
                || test.expression(0).Identifier() == null || !test.expression(1).getText().matches("[1-9][0-9]{0,7}")) return false;
        String i = test.expression(0).getText();
        // A repeated scan must restart at zero
        if (repeated && !assigns(top.get(0), i, "0")) return false;
        if (!assigns(body.get(1), i, i + "+1") || !lookup(i).privateScalar()) return false;
        var update = laneWrite(body.get(0));
        if (update == null || body.get(0).expressionStatement() == null) return false;
        // Identify the destination bin
        var cell = update.expression(0);
        var rhs = inner(update.expression(1));
        // Match an increment of that same bin
        if (cell.LBRACK() == null || cell.expression(0).getChildCount() != 1 || rhs.PLUS() == null
                || rhs.expression().size() != 2 || !rhs.expression(0).getText().equals(cell.getText())
                || !rhs.expression(1).getText().equals("1")) return false;
        // Extract the key array indexed by the cursor
        var key = cell.expression(1);
        if (key.LBRACK() == null || key.expression(0).getChildCount() != 1 || !key.expression(1).getText().equals(i)) return false;
        Address bins = lookup(cell.expression(0).getText()), input = lookup(key.expression(0).getText());
        int size = Integer.parseInt(test.expression(1).getText());
        // Distinct arrays with no parameter aliases
        if (bins.equals(input) || bins.type().element() != INT || input.type().element() != INT
                || bins.pointer().startsWith("%arg") || input.pointer().startsWith("%arg")
                || input.type().length() < size || size < 64) return false;
        // Width counts bins, size counts input keys
        int width = (int) bins.type().length();
        String weight = "1", rounds = null, end = null;
        if (repeated) {
            // Require a positive countdown with unit decrements
            var guard = inner(outer.expression());
            if (guard.GT() == null || guard.expression(0).getChildCount() != 1 || guard.expression(0).Identifier() == null
                    || !guard.expression(1).getText().equals("0")) return false;
            // Require a separate countdown variable
            rounds = guard.expression(0).getText();
            if (rounds.equals(i) || !lookup(rounds).privateScalar()
                    || !assigns(top.get(top.size() - 1), rounds, rounds + "-1")) return false;
            // Allow one pure key replacement after each scan
            if (top.size() == 4) {
                edit = laneWrite(top.get(2));
                if (top.get(2).expressionStatement() == null || edit == null) return false;
                var place = edit.expression(0);
                if (place.LBRACK() == null || !place.expression(0).getText().equals(key.expression(0).getText())
                        || !simpleValue(place.expression(1)) || !simpleValue(edit.expression(1))) return false;
            }
            // Initially count each key for all rounds
            weight = emitValue(guard.expression(0)).operand();
            String start = label("bins.enter");
            end = label("bins.end");
            // Skip all reads on an empty outer loop
            branch(temporary("icmp sgt i32 " + weight + ", 0"), start, end);
            startBlock(start);
        } else {
            // A single scan also starts at zero
            Value initial = blockValues.get(lookup(i).pointer());
            if (initial == null || !initial.operand().equals("0")) return false;
            // Large tables can use conflict detection
            if (width >= 16384 && size >= 4096) {
                conflictBins(bins, input, lookup(i), size & -16);
                // Keep the fallback and leftover iterations
                return false;
            }
            // Split only small tables with enough updates
            if (width < 1 || width > 1024 || width % 8 != 0 || size < 4 * width) return false;
        }
        // 8.3 Merge four bin streams
        // Four independent update streams
        String[] targets = { bins.pointer(), bins.pointer(), bins.pointer(), bins.pointer() };
        if (!repeated) {
            // Keep the first stream in the original bins
            String scratch = allocate(new Type("[" + (3 * width) + " x i32]", INT, Map.of(), 3L * width)).pointer();
            helpers.add(MEMSET);
            // Zero only the three extra copies
            instruction("call void @llvm.memset.p0.i64(ptr " + scratch + ", i8 0, i64 " + (12 * width) + ", i1 false)");
            // Assign each copy a disjoint range
            for (int j = 1; j < 4; j++)
                targets[j] = temporary("getelementptr i32, ptr " + scratch + ", i32 " + ((j - 1) * width));
        }
        // Separate groups of four from the tail
        String enter = currentBlock, scan = label("bins.update"), finish = label("bins.finish");
        jump(scan);
        startBlock(scan);
        // Carry the first key position across iterations
        String pos = temporary("phi i32 [0, %" + enter + "], [%" + scan + ".next, %" + scan + "]");
        String base = temporary("getelementptr i32, ptr " + input.pointer() + ", i32 " + pos);
        // Send each key to its own stream
        for (int j = 0; j < 4; j++) addBin(base, j, targets[j], weight);
        instruction("%" + scan + ".next = add i32 " + pos + ", 4");
        // Round the full-group boundary down to four
        branch(temporary("icmp ult i32 %" + scan + ".next, " + (size & -4)), scan, finish);
        startBlock(finish);
        // Count the last one to three keys directly
        for (int j = size & -4; j < size; j++) addBin(input.pointer(), j, bins.pointer(), weight);
        if (!repeated) {
            // Merge eight bins at a time
            String merge = label("bins.merge");
            end = label("bins.end");
            jump(merge);
            startBlock(merge);
            usesVectors = true;
            // Merge eight corresponding bins at once
            String k = temporary("phi i32 [0, %" + finish + "], [%" + merge + ".next, %" + merge + "]");
            String total = null;
            // Sum each bin across the four streams
            for (String target : targets) {
                String ptr = temporary("getelementptr i32, ptr " + target + ", i32 " + k);
                String term = temporary("load " + LANES + ", ptr " + ptr + ", align 4");
                total = total == null ? term : temporary("add " + LANES + total + ", " + term);
            }
            // Include the original bin value exactly once
            String output = temporary("getelementptr i32, ptr " + bins.pointer() + ", i32 " + k);
            instruction("store " + LANES + total + ", ptr " + output + ", align 4");
            instruction("%" + merge + ".next = add i32 " + k + ", 8");
            // Advance to the next eight bins
            branch(temporary("icmp ult i32 %" + merge + ".next, " + width), merge, end);
            startBlock(end);
        }
        // Restore the final source cursor
        store(lookup(i), new Value(INT, Integer.toString(size)));
        // Join the path that skipped all repetitions
        if (repeated) {
            if (edit == null) {
                store(lookup(rounds), new Value(INT, "0"));
                jump(end);
            } else {
                // A replacement affects only subsequent scans
                String apply = label("bins.edit"), adjust = label("bins.adjust"), next = label("bins.next");
                jump(apply);
                startBlock(apply);
                Value remaining = addConstant(emitValue(inner(outer.expression()).expression(0)).operand(), -1);
                Address slot = emitAddress(edit.expression(0));
                Value index = emitValue(edit.expression(0).expression(1));
                Value value = emitValue(edit.expression(1));
                String more = temporary("icmp ne " + remaining.typed() + ", 0");
                String inside = temporary("icmp ult " + index.typed() + ", " + size);
                branch(temporary("and i1 " + more + ", " + inside), adjust, next);
                startBlock(adjust);
                // Move the remaining weight from the old bin to the new one
                String old = emitTemporary("load i32, ptr " + slot.pointer());
                adjustBin(bins.pointer(), old, temporary("sub i32 0, " + remaining.operand()));
                adjustBin(bins.pointer(), value.operand(), remaining.operand());
                jump(next);
                startBlock(next);
                store(slot, value);
                store(lookup(rounds), remaining);
                branch(more, apply, end);
            }
            startBlock(end);
        }
        return true;
    }

    // Read one key and add its weight to the selected bin
    private void addBin(String base, int offset, String target, String amount) {
        String key = temporary("getelementptr i32, ptr " + base + ", i32 " + offset);
        String index = temporary("load i32, ptr " + key);
        adjustBin(target, index, amount);
    }

    // Reload after each update in case both keys select the same bin
    private void adjustBin(String target, String index, String amount) {
        String cell = temporary("getelementptr i32, ptr " + target + ", i32 " + index);
        String next = temporary("add i32 " + emitTemporary("load i32, ptr " + cell) + ", " + amount);
        // Commit one weighted occurrence
        instruction("store i32 " + next + ", ptr " + cell);
    }

    // 8.4 Shuffle or gather lookups
    // Register lookup for small tables, gather for larger ones
    private String registerLookup(Splc.ExpressionContext access) {
        if (laneStep != 1 || access.expression(0).getChildCount() != 1) return null;
        // Check the table length and element type
        Address table = lookup(access.expression(0).getText());
        long n = table.type().length();
        if (table.type().element() != INT || table.pointer().startsWith("%arg")) return null;
        var sub = inner(access.expression(1));
        // Reuse the planned subscript or wrap a small cyclic table
        boolean cyclic = sub.MOD() != null && sub.expression(0).getText().equals(laneIndex)
                // Also allow a cyclic index for small tables
                && sub.expression(1).getText().equals(Long.toString(n));
        if (n != 8 && n != 16) {
            // Reserve wide gathers for independent table reads
            if (n < 32 || n >= PREFETCH_SIZE) return null;
            // Eight independent addresses
            // Read eight indexed integers with a four-byte scale
            helpers.add("declare <8 x i32> @llvm.x86.avx2.gather.d.d.256(<8 x i32>, ptr, <8 x i32>, <8 x i32>, i8 immarg)");
            return emitTemporary("call " + LANES + "@llvm.x86.avx2.gather.d.d.256(" + LANES + "zeroinitializer, ptr "
                    + table.pointer() + ", " + LANES + emitLanes(sub, null) + ", " + LANES + splat("-1") + ", i8 4)");
        }
        String idx = emitLanes(cyclic ? sub.expression(0) : sub, null);
        // Use a register permutation for eight entries
        helpers.add("declare <8 x i32> @llvm.x86.avx2.permd(<8 x i32>, <8 x i32>)");
        String lo = permute(table.pointer(), idx);
        if (n == 8) return lo;
        // For 16 entries, bit 3 selects the upper half
        String hi = permute(temporary("getelementptr i32, ptr " + table.pointer() + ", i32 8"), idx);
        String bit = temporary("shl " + LANES + idx + ", " + splat("28"));
        String high = temporary("icmp slt " + LANES + bit + ", zeroinitializer");
        return temporary("select <8 x i1> " + high + ", " + LANES + hi + ", " + LANES + lo);
    }

    // Permute a single table of eight integers
    private String permute(String ptr, String idx) {
        String values = temporary("load " + LANES + ", ptr " + ptr + ", align 4");
        // Freeze unused entries before permuting
        String table = temporary("freeze " + LANES + values);
        return emitTemporary("call " + LANES + "@llvm.x86.avx2.permd(" + LANES + table + ", " + LANES + idx + ")");
    }

    // 8.5 Prefetch large tables
    // 32 MiB of integer data
    private static final int PREFETCH_SIZE = 1 << 23;

    // Recognize a large table with indirect indexing
    private boolean largeStream(Splc.ExpressionContext e) {
        var sub = inner(e.expression(1));
        return e.expression(0).getChildCount() == 1 && sub.LBRACK() != null
                && sub.expression(1).getText().equals(laneIndex) && sub.expression(0).getChildCount() == 1
                && lookup(e.expression(0).getText()).type().length() >= PREFETCH_SIZE;
    }

    // Prefetch only future addresses in this batch
    private void prefetchReads(String i) {
        for (var e : gather) {
            // Ignore smaller tables in the same batch
            if (!largeStream(e)) continue;
            helpers.add("declare void @llvm.prefetch.p0(ptr, i32 immarg, i32 immarg, i32 immarg)");
            Address counter = lookup(i);
            // Save the real cursor before probing future addresses
            Value saved = blockValues.get(counter.pointer());
            // Prefetch every fourth item from offsets 48 to 92
            for (int off = 48; off < 96; off += 4) {
                store(counter, addConstant(batchIndex, laneShift + off));
                // Compute the future address without loading its value
                String ptr = emitAddress(e).pointer();
                instruction("call void @llvm.prefetch.p0(ptr " + ptr + ", i32 0, i32 2, i32 1)");
            }
            // Restore the cursor before emitting the batch
            store(counter, saved);
        }
    }

    // 8.6 Recognize interval searches
    // One read and two shrinking bounds
    private record Interval(String array, int arrayArg, String size, int sizeArg, int keyArg, String op) {}
    // Retain only validated search functions
    private final Map<String, Interval> intervals = new HashMap<>();

    // Match a binary search that returns the lower bound
    private void recordInterval(Splc.FunctionDefContext f) {
        var body = f.block().statement();
        // Require two initial bounds, a loop and a return
        if (body.size() != 4 || f.parameterList() == null || body.get(2).whileStatement() == null
                || body.get(3).returnStatement() == null) return;
        // Find both endpoints and the search loop
        var init = body.get(0).localVarDef();
        var top = body.get(1).localVarDef();
        var loop = body.get(2).whileStatement();
        // Start the interval at zero
        if (init == null || top == null || init.expression() == null || top.expression() == null
                || !init.expression().getText().equals("0") || loop.block().statement().size() != 2) return;
        String low = init.variableDecl().Identifier().getText(), high = top.variableDecl().Identifier().getText();
        // Extract the midpoint and its branch
        var mid = loop.block().statement(0).localVarDef();
        var cond = loop.block().statement(1).ifStatement();
        // Check the loop comparison and returned endpoint
        if (mid == null || mid.expression() == null || cond == null || cond.block().size() != 2
                || !loop.expression().getText().equals(low + "<" + high)
                || !body.get(3).returnStatement().expression().getText().equals(low)) return;
        // Identify the midpoint and direction test
        String pivot = mid.variableDecl().Identifier().getText();
        var test = inner(cond.expression());
        // Match the midpoint of the current interval
        if (!mid.expression().getText().equals("(" + low + "+" + high + ")/2") || !comparison(test)
                || cond.block(0).statement().size() != 1 || cond.block(1).statement().size() != 1
                || !assigns(cond.block(0).statement(0), low, pivot + "+1")
                || !assigns(cond.block(1).statement(0), high, pivot)) return;
        // Require a read at exactly that midpoint
        var load = inner(test.expression(0));
        if (load.LBRACK() == null || inner(load.expression(0)).getChildCount() != 1
                || !load.expression(1).getText().equals(pivot)) return;
        // Identify the table, size and query key
        String array = inner(load.expression(0)).getText(), size = inner(top.expression()).getText();
        String key = inner(test.expression(1)).getText();
        var args = f.parameterList().parameter().stream().map(p -> p.variableDecl().Identifier().getText()).toList();
        // No shadowing or ignored arguments
        if (new HashSet<>(List.of(array, size, key, low, high, pivot)).size() != 6
                || !args.contains(key) || !args.contains(size) && !size.matches("[1-9][0-9]{0,8}")
                || !List.of(array, size, key).containsAll(args)) return;
        // Remember argument positions for the caller
        intervals.put(f.Identifier().getText(), new Interval(array, args.indexOf(array), size,
                args.indexOf(size), args.indexOf(key), binaryOpcode(test.getChild(1).getText())));
    }

    // 8.7 Interleave four searches
    // Independent queries only
    private boolean independent(Splc.ExpressionContext e, String sum) {
        if (e.ASSIGN() != null || e.DOT() != null || e.AND() != null || e.OR() != null || e.POW() != null) return false;
        if (e.Identifier() != null) return e.LPAREN() == null && !e.getText().equals(sum);
        return e.expression().stream().allMatch(x -> independent(x, sum));
    }

    // Advance four independent searches in lockstep
    private boolean interleave(Splc.BlockContext block, Batch plan) {
        if (intervals.isEmpty() || plan.step() != 1 || block.statement().size() != 2
                || block.statement(0).expressionStatement() == null) return false;
        // Identify the outer index and accumulator write
        String i = plan.index().getText();
        var assign = block.statement(0).expressionStatement().expression();
        if (assign.ASSIGN() == null || assign.expression(0).getChildCount() != 1
                || !assigns(block.statement(1), i, i + "+1")) return false;
        // Separate the accumulator from the index
        var acc = assign.expression(0);
        String sum = acc.getText();
        // Require an additive use of the search result
        var add = inner(assign.expression(1));
        if (add.PLUS() == null || add.expression().size() != 2 || !add.expression(0).getText().equals(sum)
                || !lookup(sum).privateScalar() || !lookup(i).privateScalar()) return false;
        // Extract the search call from the added term
        var call = inner(add.expression(1));
        if (call.argumentList() == null) return false;
        // Look up the previously validated search
        Interval spec = intervals.get(call.Identifier().getText());
        if (spec == null) return false;
        var args = call.argumentList().expression();
        // Extract the key and the effective length
        var key = args.get(spec.keyArg());
        String size = spec.sizeArg() < 0 ? spec.size() : inner(args.get(spec.sizeArg())).getText();
        if (!size.matches("[1-9][0-9]{0,8}") || !independent(key, sum)) return false;
        // Resolve the table in the caller's scope
        var array = scopes.getLast().get(spec.array());
        // Resolve a formal array from the actual argument
        if (spec.arrayArg() >= 0) {
            var actual = inner(args.get(spec.arrayArg()));
            if (actual.getChildCount() != 1) return false;
            array = lookup(actual.getText());
        }
        // Bound every search by the real array size
        int n = Integer.parseInt(size);
        if (array == null || array.type().element() != INT || n < 8 || n > array.type().length()) return false;
        String batch = label("keys.four"), tail = label("keys.tail"), step = label("keys.step"), last = label("keys.last");
        // Fall back when fewer than four keys remain
        batchTest(plan, batch, tail, 4);
        startBlock(batch);
        // Save the original cursor and sum
        String origin = emitValue(plan.index()).operand(), base = emitValue(acc).operand();
        String[] keys = new String[4], lo = new String[4], hi = new String[4];
        // Compute the four independent keys up front
        for (int j = 0; j < 4; j++) {
            store(lookup(i), addConstant(origin, j));
            keys[j] = emitValue(key).operand();
        }
        // Advance the caller past these four keys
        store(lookup(i), addConstant(origin, 4));
        jump(step);
        startBlock(step);
        // Every interval remains nonempty for the common steps
        int depth = 31 - Integer.numberOfLeadingZeros(n + 1);
        String tag = "%" + step + ".";
        // Track the common depth in the loop header
        String count = temporary("phi i32 [ 0, %" + batch + " ], [ " + tag + "next, %" + step + " ]");
        for (int j = 0; j < 4; j++) {
            // Keep a distinct half-open interval for each key
            lo[j] = temporary("phi i32 [ 0, %" + batch + " ], [ " + tag + "lo" + j + ", %" + step + " ]");
            hi[j] = temporary("phi i32 [ " + n + ", %" + batch + " ], [ " + tag + "hi" + j + ", %" + step + " ]");
        }
        // Probe one midpoint per independent query
        for (int j = 0; j < 4; j++) {
            String both = temporary("add i32 " + lo[j] + ", " + hi[j]);
            String mid = temporary("lshr i32 " + both + ", 1");
            String flag = testAt(array.pointer(), mid, spec.op(), keys[j]);
            // Narrow the selected half without branching
            instruction(tag + "lo" + j + " = select i1 " + flag + ", i32 " + addConstant(mid, 1).operand() + ", i32 " + lo[j]);
            instruction(tag + "hi" + j + " = select i1 " + flag + ", i32 " + hi[j] + ", i32 " + mid);
        }
        instruction(tag + "next = add i32 " + count + ", 1");
        // Stop before any interval becomes empty too early
        branch(temporary("icmp ult i32 " + tag + "next, " + depth), step, last);
        startBlock(last);
        // At most one comparison left per query
        for (int j = 0; j < 4; j++) {
            String left = tag + "lo" + j;
            // Nonperfect trees may leave a final candidate
            if ((n & (n + 1)) != 0) {
                String more = temporary("icmp ult i32 " + left + ", " + tag + "hi" + j);
                // Use a valid address for an empty interval
                String safe = temporary("select i1 " + more + ", i32 " + left + ", i32 0");
                String flag = testAt(array.pointer(), safe, spec.op(), keys[j]);
                // Ignore that comparison when the interval is empty
                String inc = temporary("select i1 " + more + ", i1 " + flag + ", i1 false");
                left = temporary("add i32 " + left + ", " + temporary("zext i1 " + inc + " to i32"));
            }
            // Add this search's return value
            base = temporary("add i32 " + base + ", " + left);
        }
        // Commit all four results together
        store(lookup(sum), new Value(INT, base));
        batchTest(plan, batch, tail, 4);
        startBlock(tail);
        return true;
    }

    // Compare one array element with the query key
    private String testAt(String data, String offset, String op, String key) {
        String p = temporary("getelementptr i32, ptr " + data + ", i32 " + offset);
        return temporary(op + " i32 " + emitTemporary("load i32, ptr " + p) + ", " + key);
    }

    // 8.8 Detect repeating states
    // Repeat only when the full state and input phase agree
    private boolean skipCycles(Splc.WhileStatementContext ctx, Batch plan) {
        var stmts = ctx.block().statement();
        String index = plan.index().getText();
        // Require a forward scan with a unit step
        if (inner(ctx.expression()).LT() == null || !plan.op().equals("icmp slt") || plan.step() != 1
                || plan.limit().getChildCount() != 1 || stmts.size() < 2 || stmts.size() > 5
                || !assigns(stmts.get(stmts.size() - 1), index, index + "+1")) return false;
        // Save the starting index beside the modular states
        List<Splc.ExpressionContext> fields = new ArrayList<>(List.of(plan.index()));
        Splc.ExpressionContext sum = null;
        Set<String> names = new HashSet<>();
        // Inspect all assignments except the final increment
        for (var stmt : stmts.subList(0, stmts.size() - 1)) {
            if (stmt.expressionStatement() == null) return false;
            var op = laneWrite(stmt);
            if (op == null || op.expression(0).getChildCount() != 1) return false;
            // Identify the destination and its next value
            var left = op.expression(0);
            var rhs = inner(op.expression(1));
            String name = left.getText();
            // Each private state can change once per step
            if (!names.add(name) || !lookup(name).privateScalar()) return false;
            if (rhs.MOD() != null) fields.add(left);
            // Allow one sum outside the repeated state
            else if (sum == null && rhs.PLUS() != null && rhs.expression().size() == 2
                    && rhs.expression(0).getText().equals(name)) sum = left;
            else return false;
        }
        // At least one modular state is needed
        if (fields.size() < 2) return false;
        int phase = 1, sumUses = 0;
        // Check that the entire transition is repeatable
        for (var node : Trees.findAllRuleNodes(ctx.block(), Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext)node;
            // Reject memory dependencies and conditional evaluation
            if (e.LBRACK() != null || e.DOT() != null || e.AND() != null || e.OR() != null || e.POW() != null
                    || e.Identifier() != null && e.LPAREN() != null
                    || e.ASSIGN() != null && !(e.getParent() instanceof Splc.ExpressionStatementContext)) return false;
            // Allow division only by positive constants
            if ((e.MOD() != null || e.DIV() != null) && !e.expression(1).getText().matches("[1-9][0-9]{0,8}")) return false;
            if (e.getChildCount() != 1) continue;
            if (sum != null && e.getText().equals(sum.getText())) sumUses++;
            // Ignore the final cursor increment
            if (!e.getText().equals(index) || e.getSourceInterval().a >= stmts.get(stmts.size()-1).getSourceInterval().a) continue;
            // Other index reads must repeat with a known period
            if (!(e.getParent() instanceof Splc.ExpressionContext p) || p.MOD() == null
                    || !p.expression(1).getText().matches("[1-9][0-9]{0,3}")) return false;
            int m = Integer.parseInt(p.expression(1).getText());
            // Combine all input phases into one period
            phase = phase / BigInteger.valueOf(phase).gcd(BigInteger.valueOf(m)).intValue() * m;
            if (phase > 65536) return false;
        }
        // The sum cannot feed back into the transition
        if (sum != null && sumUses != 2) return false;
        int states = fields.size();
        // Save the sum separately to measure its change
        if (sum != null) fields.add(sum);
        String from = currentBlock, group = label("cycle.batch"), skip = label("cycle.skip"), tail = label("cycle.tail");
        String prefix = "%" + group + ".";
        // Probe only complete batches
        batchTest(plan, group, tail, UNROLL_FACTOR);
        startBlock(group);
        // 8.9 Skip whole cycles
        // Double the checkpoint interval
        String turn = temporary("phi i32 [ 1, %" + from + " ], [ " + prefix + "next, %" + group + " ]");
        String[] prior = new String[fields.size()], saved = new String[fields.size()];
        // Carry the last checkpoint through the back edge
        for (int j = 0; j < fields.size(); j++)
            prior[j] = temporary("phi i32 [ 0, %" + from + " ], [ " + prefix + j + ", %" + group + " ]");
        instruction(prefix + "next = add i32 " + turn + ", 1");
        // A power of two has exactly one set bit
        String bits = temporary("and i32 " + turn + ", " + addConstant(turn, -1).operand());
        String reset = temporary("icmp eq i32 " + bits + ", 0");
        // Refresh the snapshot only on those turns
        for (int j = 0; j < fields.size(); j++) {
            saved[j] = prefix + j;
            // A state may be overwritten before its first read
            String value = emitValue(fields.get(j)).typed();
            if (j != 0) value = "i32 " + temporary("freeze " + value);
            // Otherwise carry the previous snapshot forward
            instruction(saved[j] + " = select i1 " + reset + ", " + value + ", i32 " + prior[j]);
        }
        // Execute one real batch before testing for repetition
        batchIndex = emitValue(plan.index()).operand();
        for (int k = 0; k < UNROLL_FACTOR; k++) visit(ctx.block());
        batchIndex = null;
        // Measure the distance from the saved cursor
        String next = emitValue(plan.index()).operand();
        String distance = temporary("sub i32 " + next + ", " + saved[0]);
        String remaining = temporary("sub " + emitValue(plan.limit()).typed() + ", " + next);
        // Exclude negative phases and compare the full state
        String same = temporary("icmp sge i32 " + saved[0] + ", 0");
        for (int j = 1; j < states; j++) {
            String eq = temporary("icmp eq " + emitValue(fields.get(j)).typed() + ", " + saved[j]);
            same = temporary("and i1 " + same + ", " + eq);
        }
        // The next step must use the same input phase
        if (UNROLL_FACTOR % phase != 0) {
            String offset = divideByConstant(new Value(INT, distance), phase, true).operand();
            same = temporary("and i1 " + same + ", " + temporary("icmp eq i32 " + offset + ", 0"));
        }
        // Stop searching when no full batch remains
        String end = temporary("icmp ult i32 " + remaining + ", " + UNROLL_FACTOR);
        branch(temporary("or i1 " + same + ", " + end), skip, group);
        startBlock(skip);
        // Add complete cycles and leave the remainder to the scalar loop
        String times = temporary("udiv i32 " + remaining + ", " + distance);
        // Without an exact match, skip zero cycles
        times = temporary("select i1 " + same + ", i32 " + times + ", i32 0");
        if (sum != null) {
            // Measure the net sum change over one cycle
            String delta = temporary("sub " + emitValue(sum).typed() + ", " + saved[states]);
            String plus = temporary("mul i32 " + times + ", " + delta);
            // Add only the contribution of skipped cycles
            store(lookup(sum.getText()), new Value(INT, temporary("add " + emitValue(sum).typed() + ", " + plus)));
        }
        // Skip complete distances and leave the tail
        String bump = temporary("mul i32 " + times + ", " + distance);
        store(lookup(index), new Value(INT, temporary("add i32 " + next + ", " + bump)));
        // Leave any partial cycle to the ordinary loop
        jump(tail);
        startBlock(tail);
        return true;
    }

    // 9. Hardware and vector kernels
    // Store proven narrow elements as signed 16-bit words
    private static final Type SHORT = new Type("i16", null, Map.of(), 0);
    // Arrays eligible for compact storage
    private final Set<String> compact = new HashSet<>();

    // Bound absolute values without assuming a positive remainder
    private long magnitude(Splc.ExpressionContext expr) {
        var e = inner(expr);
        if (e.Number() != null && e.getText().length() <= 9) return Long.parseLong(e.getText());
        // A signed residue has magnitude below its divisor
        if (e.MOD() != null && e.expression(1).getText().matches("[1-9][0-9]{0,8}"))
            return Long.parseLong(e.expression(1).getText()) - 1;
        // Treat unknown expressions as full-width values
        if (e.PLUS() == null && e.MINUS() == null && e.MUL() == null) return Integer.MAX_VALUE;
        long a = magnitude(e.expression(0));
        if (e.expression().size() == 1) return a;
        long b = magnitude(e.expression(1));
        // Cap the estimate at the signed 32-bit limit
        return Math.min(Integer.MAX_VALUE, e.MUL() == null ? a + b : a * b);
    }

    // Private storage layout, full-width arithmetic
    private void findShortArrays(Splc.ProgramContext ctx) {
        compact.clear();
        Set<String> seen = new HashSet<>(), unsafe = new HashSet<>(), products = new HashSet<>();
        // Inspect declarations before choosing a layout
        for (var node : Trees.findAllRuleNodes(ctx, Splc.RULE_variableDecl)) {
            var decl = (Splc.VariableDeclContext)node;
            String id = decl.Identifier().getText();
            // Shadowed names make this proof ambiguous
            if (!seen.add(id)) unsafe.add(id);
            // Consider large one-dimensional global arrays
            if (decl.getParent() instanceof Splc.GlobalVarDefContext && decl.type().INT() != null
                    && decl.arrayDimension().size() == 1 && Long.parseLong(decl.arrayDimension(0).Number().getText()) >= 512)
                compact.add(id);
        }
        if (compact.isEmpty()) return;
        // Validate every use, including later writes
        for (var node : Trees.findAllRuleNodes(ctx, Splc.RULE_expression)) {
            var ref = (Splc.ExpressionContext)node;
            if (ref.Identifier() == null || ref.getChildCount() != 1 || !compact.contains(ref.getText())) continue;
            String id = ref.getText();
            // Reject escapes, whole-array uses and unknown stores
            if (!(ref.getParent() instanceof Splc.ExpressionContext at) || at.LBRACK() == null || at.expression(0) != ref
                    || !(at.getParent() instanceof Splc.ExpressionContext parent)) unsafe.add(id);
            else if (parent.ASSIGN() != null && parent.expression(0) == at) {
                // Every stored value must fit signed 16 bits
                if (magnitude(parent.expression(1)) > Short.MAX_VALUE) unsafe.add(id);
            } else if (parent.MUL() != null && at.expression(1).getChildCount() == 1) products.add(id);
            else unsafe.add(id);
        }
        // Keep only arrays used as multiplication inputs
        compact.retainAll(products);
        compact.removeAll(unsafe);
    }

    // 9.1 Read x86 feature flags
    // Clang's x86 feature flags, checked outside hot loops
    private String supports(int bits) {
        // Match the x86 runtime's feature record
        String type = "{ i32, i32, i32, [1 x i32] }";
        // Bits 15, 23, 30 flag AVX-512F, AVX-512CD and AVX-512VPOPCNTDQ
        helpers.add("@__cpu_model = external dso_local global " + type);
        // Load the first 32 feature bits
        String flags = temporary("load i32, ptr getelementptr (" + type + ", ptr @__cpu_model, i32 0, i32 3, i32 0)");
        // All requested bits must be set
        return temporary("icmp eq i32 " + temporary("and i32 " + flags + ", " + bits) + ", " + bits);
    }

    // 9.2 Recognize integer dot products
    // Full vector groups, then the original scalar tail
    private boolean shortDot(Splc.BlockContext block, Batch plan) {
        // Require compact inputs and a forward scan
        if (compact.isEmpty() || block.statement().size() != 2 || block.statement(0).expressionStatement() == null
                || plan.step() != 1 || !plan.op().equals("icmp slt")) return false;
        var op = laneWrite(block.statement(0));
        String i = plan.index().getText();
        // Match the accumulator and index increment
        if (op == null || op.expression(0).getChildCount() != 1 || !assigns(block.statement(1), i, i + "+1")) return false;
        var sum = op.expression(0);
        var add = inner(op.expression(1));
        // Look for a sum of products
        if (add.PLUS() == null || add.expression().size() != 2 || !add.expression(0).getText().equals(sum.getText())) return false;
        var mul = inner(add.expression(1));
        if (mul.MUL() == null) return false;
        List<String> sources = new ArrayList<>();
        // Both arrays must use the same cursor
        for (var term : mul.expression()) {
            if (term.LBRACK() == null || !term.expression(1).getText().equals(i)
                    || !compact.contains(term.expression(0).getText())) return false;
            // Pass both base addresses to the kernel
            sources.add(lookup(term.expression(0).getText()).pointer());
        }
        // Read the first index and the exclusive limit
        String at = emitValue(plan.index()).operand(), bound = emitValue(plan.limit()).operand();
        int fixed = at.equals("0") && bound.matches("[0-9]{1,9}") ? Integer.parseInt(bound) : 0;
        // Use 256 if its tail is shorter than 64 elements
        int group = fixed >= 256 && fixed % 256 < 64 ? 256 : 64;
        String tail = null, end;
        if (fixed >= group) {
            // Round a constant length down to a complete group
            end = Integer.toString(fixed & -group);
        } else {
            // Compute full groups at runtime for a variable length
            String span = temporary("sub i32 " + bound + ", " + at);
            String size = temporary("and i32 " + span + ", -64");
            // A signed guard excludes empty and reversed ranges
            String valid = temporary("icmp slt i32 " + at + ", " + bound);
            String bulk = label("dot.batch");
            tail = label("dot.tail");
            // Bypass the kernel if no complete group fits
            branch(temporary("and i1 " + valid + ", " + temporary("icmp ne i32 " + size + ", 0")), bulk, tail);
            startBlock(bulk);
            end = temporary("add i32 " + at + ", " + size);
        }
        // Both implementations share this call signature
        String args = "ptr " + String.join(", ptr ", sources) + ", i32 " + at + ", i32 " + end + ")";
        // 9.3 Dispatch AVX2 or AVX-512 VNNI
        helpers.add("@__cpu_features2 = external dso_local global [3 x i32]");
        String extra = temporary("load i32, ptr @__cpu_features2");
        // Bit 2 of the second feature word means AVX-512 VNNI
        String vnni = temporary("icmp ne i32 " + temporary("and i32 " + extra + ", 4") + ", 0");
        // Also require AVX-512 foundation support at bit 15
        String fast = temporary("and i1 " + supports(1 << 15) + ", " + vnni);
        // Otherwise use AVX2 pairwise multiply-add
        String kernel = temporary("select i1 " + fast + ", ptr @dot.vnni." + group + ", ptr @dot.pairs." + group);
        String subtotal = emitTemporary("call i32 " + kernel + "(" + args);
        // Accumulate once and advance to the scalar tail
        store(lookup(sum.getText()), new Value(INT, temporary("add " + emitValue(sum).typed() + ", " + subtotal)));
        store(lookup(i), new Value(INT, end));
        // Send any remaining elements to the original loop
        if (tail != null) {
            jump(tail);
            startBlock(tail);
        }
        // Emit both helpers for runtime selection
        dotKernel(false, group);
        dotKernel(true, group);
        return true;
    }

    // 9.4 Emit the dot product kernel
    // Signed word pairs, wrapping 32-bit sums
    private void dotKernel(boolean vnni, int group) {
        String name = (vnni ? "@dot.vnni." : "@dot.pairs.") + group;
        // Each output lane combines two word products
        int width = vnni ? 16 : 8, streams = group / (2 * width);
        String t = "<" + width + " x i32>", words = "<16 x i16>", load = vnni ? t : words;
        // Restrict the required features to this helper
        String feature = vnni ? "+avx512f,+avx512vnni" : "+avx2";
        String op = vnni ? "@llvm.x86.avx512.vpdpwssd.512" : "@llvm.x86.avx2.pmadd.wd";
        // Reduce all integer lanes to one scalar at exit
        String reduce = "@llvm.vector.reduce.add.v" + width + "i32";
        helpers.add("declare " + t + " " + op + "(" + (vnni ? t + ", " : "") + load + ", " + load + ")");
        helpers.add("declare i32 " + reduce + "(" + t + ")");
        // Define one helper for this width and group size
        StringBuilder fn = new StringBuilder("define internal i32 " + name + "(ptr %a, ptr %b, i32 %start, i32 %end)"
                + " \"target-features\"=\"" + feature + "\" {\nentry:\n");
        // Widen indices before computing addresses
        fn.append("  %lo = sext i32 %start to i64\n  %hi = sext i32 %end to i64\n  br label %loop\nloop:\n");
        fn.append("  %i = phi i64 [ %lo, %entry ], [ %next, %loop ]\n");
        // Carry the packed sum between groups
        fn.append("  %s = phi " + t + " [ zeroinitializer, %entry ], [ %r" + (streams - 1) + ", %loop ]\n");
        // Compute each array's group base once
        for (String p : List.of("a", "b"))
            fn.append("  %base" + p + " = getelementptr i16, ptr %" + p + ", i64 %i\n");
        String sum = "%s";
        for (int j = 0; j < streams; j++) {
            // Load matching word pairs from both arrays
            for (String p : List.of("a", "b")) {
                fn.append("  %ptr" + p + j + " = getelementptr i16, ptr %base" + p + ", i32 " + j * 2 * width + "\n");
                fn.append("  %" + p + j + " = load " + load + ", ptr %ptr" + p + j + ", align 2\n");
            }
            // VNNI adds the products to the running sum directly
            String first = vnni ? t + " " + sum + ", " : "";
            fn.append("  %" + (vnni ? "r" : "m") + j + " = call " + t + " " + op + "(" + first
                    + load + " %a" + j + ", " + load + " %b" + j + ")\n");
            // AVX2 needs a separate vector addition
            if (!vnni) fn.append("  %r" + j + " = add " + t + " " + sum + ", %m" + j + "\n");
            sum = "%r" + j;
        }
        // Advance by the number of input elements
        fn.append("  %next = add i64 %i, " + group + "\n  %more = icmp ne i64 %next, %hi\n");
        fn.append("  br i1 %more, label %loop, label %done\ndone:\n");
        // Return one partial dot product
        fn.append("  %result = call i32 " + reduce + "(" + t + " " + sum + ")\n  ret i32 %result\n}");
        helpers.add(fn.toString());
    }

    // 9.5 Recognize a filter or count
    // Count matches or append matching values in input order
    private void compareScan(Splc.BlockContext block, Batch plan) {
        // Require a two-statement unit-stride loop
        if (plan.step() != 1 || !plan.op().equals("icmp slt") || block.statement().size() != 2) return;
        String i = plan.index().getText();
        if (!assigns(block.statement(1), i, i + "+1")) return;
        // Distinguish a guarded count from adding a Boolean
        var test = block.statement(0).ifStatement();
        Splc.ExpressionContext count, cmp, pack = null;
        if (test != null && test.ELSE() == null) {
            // Allow one optional write before the increment
            var selected = test.block(0).statement();
            if (selected.size() < 1 || selected.size() > 2) return;
            var last = selected.get(selected.size() - 1);
            if (last.expressionStatement() == null || laneWrite(last) == null) return;
            // Recover the count from the last assignment
            count = laneWrite(last).expression(0);
            if (!assigns(last, count.getText(), count.getText() + "+1")) return;
            // A second action means values are also copied
            if (selected.size() == 2) {
                if (selected.get(0).expressionStatement() == null || (pack = laneWrite(selected.get(0))) == null) return;
            }
            cmp = inner(test.expression());
        } else if (block.statement(0).expressionStatement() != null) {
            // Check the branch-free counting form
            var op = laneWrite(block.statement(0));
            if (op == null) return;
            count = op.expression(0);
            var update = inner(op.expression(1));
            // Match count plus one comparison result
            if (update.PLUS() == null || update.expression().size() != 2
                    || !update.expression(0).getText().equals(count.getText())) return;
            cmp = inner(update.expression(1));
        } else return;
        String sum = count.getText();
        // Keep the private count separate from the index
        if (!comparison(cmp) || count.getChildCount() != 1 || i.equals(sum) || !lookup(sum).privateScalar()) return;
        var item = inner(cmp.expression(0));
        var key = inner(cmp.expression(1));
        // Require a stable key and a consecutive input stream
        if (item.LBRACK() == null || item.expression(0).getChildCount() != 1 || !item.expression(1).getText().equals(i)
                || key.getChildCount() != 1 || key.getText().equals(i) || key.getText().equals(sum)) return;
        var source = lookup(item.expression(0).getText());
        // Only 32-bit integer elements fit this kernel
        if (source.type().element() != INT) return;
        String out = "";
        if (pack != null) {
            var dest = pack.expression(0);
            // Write the matched element at the current count
            if (dest.LBRACK() == null || dest.expression(0).getChildCount() != 1
                    || !dest.expression(1).getText().equals(sum) || !pack.expression(1).getText().equals(item.getText())) return;
            var target = lookup(dest.expression(0).getText());
            // Reject source and destination overlap
            if (target.equals(source) || target.type().element() != INT
                    || source.pointer().startsWith("%arg") || target.pointer().startsWith("%arg")) return;
            out = ", ptr " + target.pointer();
        }
        // Measure the remaining range before entering
        String start = emitValue(plan.index()).operand(), limit = emitValue(plan.limit()).operand();
        String size = temporary("sub i32 " + limit + ", " + start);
        // Round down to groups of four 16-lane vectors
        String whole = temporary("and i32 " + size + ", -64");
        String enough = temporary("icmp sge i32 " + size + ", 64");
        enough = temporary("and i1 " + enough + ", " + temporary("icmp slt i32 " + start + ", " + limit));
        // Check AVX-512F and scalar POPCNT (bit 2)
        String ok = temporary("and i1 " + enough + ", " + supports((1 << 15) | 4));
        String wide = label("match.wide"), next = label("match.rest");
        // Otherwise leave the index for the ordinary loop
        branch(ok, wide, next);
        startBlock(wide);
        String stop = temporary("add i32 " + start + ", " + whole);
        // Reuse the signed predicate chosen for scalar code
        String predicate = binaryOpcode(cmp.getChild(1).getText()).substring(5);
        String fn = matchKernel(predicate, pack != null);
        // Pass the input, bounds, key and running count
        String result = emitTemporary("call i32 " + fn + "(ptr " + source.pointer() + ", i32 " + start + ", i32 "
                + stop + ", " + emitValue(key).typed() + ", " + emitValue(count).typed() + out + ")");
        // Restore both live variables before the tail
        store(lookup(sum), new Value(INT, result));
        store(lookup(i), new Value(INT, stop));
        jump(next);
        startBlock(next);
    }

    // 9.6 Count and pack matches
    // Sixteen comparisons per mask
    private String matchKernel(String predicate, boolean pack) {
        String name = (pack ? "@pack." : "@count.") + predicate;
        // Population count turns a bit mask into a match count
        helpers.add("declare i32 @llvm.ctpop.i32(i32)");
        if (pack) {
            // Only the packing path writes to an output array
            helpers.add("declare <16 x i32> @llvm.x86.avx512.mask.compress.v16i32(<16 x i32>, <16 x i32>, <16 x i1>)");
            helpers.add("declare void @llvm.masked.store.v16i32.p0(<16 x i32>, ptr, i32 immarg, <16 x i1>)");
        }
        // Share the loop body across comparison predicates
        StringBuilder fn = new StringBuilder("define internal i32 " + name + "(ptr %a, i32 %start, i32 %end, i32 %key, i32 %initial"
                + (pack ? ", ptr %out" : "") + ") \"target-features\"=\"+avx512f,+popcnt\" {\n");
        // Broadcast the key and carry the cursor and sum via phi
        fn.append("""
                entry:
                  %one = insertelement <16 x i32> poison, i32 %key, i32 0
                  %keys = shufflevector <16 x i32> %one, <16 x i32> poison, <16 x i32> zeroinitializer
                  br label %loop
                loop:
                  %base = phi i32 [ %start, %entry ], [ %next, %loop ]
                  %sum = phi i32 [ %initial, %entry ], [ %sum4, %loop ]
                """);
        String sum = "%sum";
        // Process four vectors per iteration
        for (int j = 1; j <= 4; j++) {
            fn.append("  %i" + j + " = add i32 %base, " + (j - 1) * 16 + "\n");
            // Read the next sixteen consecutive integers
            fn.append("  %p" + j + " = getelementptr i32, ptr %a, i32 %i" + j + "\n");
            fn.append("  %v" + j + " = load <16 x i32>, ptr %p" + j + ", align 4\n");
            // Each true comparison contributes one mask bit
            fn.append("  %mask" + j + " = icmp " + predicate + " <16 x i32> %v" + j + ", %keys\n");
            fn.append("  %bits" + j + " = bitcast <16 x i1> %mask" + j + " to i16\n");
            // Zero-extend before counting the set bits
            fn.append("  %wide" + j + " = zext i16 %bits" + j + " to i32\n");
            fn.append("  %n" + j + " = call i32 @llvm.ctpop.i32(i32 %wide" + j + ")\n");
            if (pack) {
                // Compress in registers, store exactly the live prefix
                fn.append("  %packed" + j + " = call <16 x i32> @llvm.x86.avx512.mask.compress.v16i32(<16 x i32> %v"
                        + j + ", <16 x i32> zeroinitializer, <16 x i1> %mask" + j + ")\n");
                // Build a mask with exactly n low bits set
                fn.append("  %power" + j + " = shl i32 1, %n" + j + "\n");
                fn.append("  %used" + j + " = sub i32 %power" + j + ", 1\n");
                // Convert those bits into sixteen write enables
                fn.append("  %low" + j + " = trunc i32 %used" + j + " to i16\n");
                fn.append("  %live" + j + " = bitcast i16 %low" + j + " to <16 x i1>\n");
                // Append at the previous match count
                fn.append("  %dest" + j + " = getelementptr i32, ptr %out, i32 " + sum + "\n");
                // Preserve every output element after the live prefix
                fn.append("  call void @llvm.masked.store.v16i32.p0(<16 x i32> %packed" + j + ", ptr %dest" + j
                        + ", i32 4, <16 x i1> %live" + j + ")\n");
            }
            // Advance the output by the number of matches
            fn.append("  %sum" + j + " = add i32 " + sum + ", %n" + j + "\n");
            sum = "%sum" + j;
        }
        // Test the next group of 64 elements
        fn.append("  %next = add i32 %base, 64\n  %more = icmp ne i32 %next, %end\n");
        fn.append("  br i1 %more, label %loop, label %done\ndone:\n  ret i32 %sum4\n}");
        helpers.add(fn.toString());
        return name;
    }

    // 9.7 Resolve repeated bin indices
    // Only the last lane for each key writes its full count
    private void conflictBins(Address bins, Address source, Address index, int size) {
        String fast = label("bins.wide"), rest = label("bins.rest");
        // Require AVX-512F, conflict detection and vector popcount
        branch(supports((1 << 15) | (1 << 23) | (1 << 30)), fast, rest);
        startBlock(fast);
        // Merge full groups of sixteen keys
        instruction("call void @bins.merge(ptr " + bins.pointer() + ", ptr " + source.pointer() + ", i32 " + size + ")");
        store(index, new Value(INT, Integer.toString(size)));
        jump(rest);
        // Unsupported CPUs resume with the original index
        startBlock(rest);
        // Each lane records earlier equal keys as a bit mask
        helpers.add("declare <16 x i32> @llvm.x86.avx512.conflict.d.512(<16 x i32>)");
        helpers.add("declare <16 x i32> @llvm.ctpop.v16i32(<16 x i32>)");
        // OR the masks to identify lanes repeated later
        helpers.add("declare i32 @llvm.vector.reduce.or.v16i32(<16 x i32>)");
        // Gather and scatter only the last occurrence per key
        helpers.add("declare <16 x i32> @llvm.x86.avx512.mask.gather.dpi.512(<16 x i32>, ptr, <16 x i32>, <16 x i1>, i32 immarg)");
        helpers.add("declare void @llvm.x86.avx512.mask.scatter.dpi.512(ptr, <16 x i1>, <16 x i32>, <16 x i32>, i32 immarg)");
        // Add one plus the count of earlier equal lanes
        helpers.add("""
                define internal void @bins.merge(ptr %bins, ptr %keys, i32 %end) "target-features"="+avx512f,+avx512cd,+avx512vpopcntdq" {
                entry:
                  %one = insertelement <16 x i32> poison, i32 1, i32 0
                  %ones = shufflevector <16 x i32> %one, <16 x i32> poison, <16 x i32> zeroinitializer
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %p = getelementptr i32, ptr %keys, i32 %i
                  %idx = load <16 x i32>, ptr %p, align 4
                  %earlier = call <16 x i32> @llvm.x86.avx512.conflict.d.512(<16 x i32> %idx)
                  %used = call i32 @llvm.vector.reduce.or.v16i32(<16 x i32> %earlier)
                  %later = trunc i32 %used to i16
                  %last = xor i16 %later, -1
                  %mask = bitcast i16 %last to <16 x i1>
                  %old = call <16 x i32> @llvm.x86.avx512.mask.gather.dpi.512(<16 x i32> zeroinitializer, ptr %bins, <16 x i32> %idx, <16 x i1> %mask, i32 4)
                  %duplicates = call <16 x i32> @llvm.ctpop.v16i32(<16 x i32> %earlier)
                  %count = add <16 x i32> %duplicates, %ones
                  %new = add <16 x i32> %old, %count
                  call void @llvm.x86.avx512.mask.scatter.dpi.512(ptr %bins, <16 x i1> %mask, <16 x i32> %idx, <16 x i32> %new, i32 4)
                  %next = add i32 %i, 16
                  %again = icmp ne i32 %next, %end
                  br i1 %again, label %loop, label %done
                done:
                  ret void
                }""");
    }

    // 9.8 Prepare a shared reciprocal
    // Retain sign, magnitude and unsigned reciprocal
    private record Scale(String sign, String divisor, String reciprocal) {}
    // Loop-invariant divisors discovered during analysis
    private final Map<String, Splc.ExpressionContext> divisors = new LinkedHashMap<>();
    // Prepared values shared across vector groups
    private final Map<String, Scale> scales = new HashMap<>();

    // One reciprocal per invariant runtime divisor
    private void prepareDivisor(String name, Splc.ExpressionContext expr) {
        // Evaluate the divisor once outside the loop
        String d = temporary("freeze " + emitValue(expr).typed());
        String sign = temporary("ashr i32 " + d + ", 31");
        // Form its unsigned magnitude with the sign mask
        String abs = temporary("sub i32 " + temporary("xor i32 " + d + ", " + sign) + ", " + sign);
        // A zero-trip loop may have a zero divisor
        String safe = temporary("select i1 " + temporary("icmp eq i32 " + abs + ", 0") + ", i32 1, i32 " + abs);
        // Divide the unsigned 32-bit maximum by the safe value
        String reciprocal = temporary("udiv i32 -1, " + safe);
        scales.put(name, new Scale(sign, abs, reciprocal));
    }

    // 9.9 Divide eight lanes at once
    // High product gives the quotient or one less
    private String laneDivide(String x, Scale scale, boolean remainder) {
        // Save the dividend sign for each remainder
        String sign = temporary("ashr " + LANES + x + ", " + splat("31"));
        String abs = temporary("sub " + LANES + temporary("xor " + LANES + x + ", " + sign) + ", " + sign);
        // Broadcast the divisor and reciprocal to every lane
        String divisor = broadcast(new Value(INT, scale.divisor()));
        String factor = broadcast(new Value(INT, scale.reciprocal()));
        // Widen both factors before multiplying
        String a = temporary("zext " + LANES + abs + " to <8 x i64>");
        String b = temporary("zext " + LANES + factor + " to <8 x i64>");
        String product = temporary("mul <8 x i64> " + a + ", " + b);
        // Use the high 32 bits as the quotient estimate
        String high = temporary("lshr <8 x i64> " + product + ", <i64 32" + ", i64 32".repeat(7) + ">");
        String q = temporary("trunc <8 x i64> " + high + " to <8 x i32>");
        // A residual at least d means the estimate is one low
        String left = temporary("sub " + LANES + abs + ", " + temporary("mul " + LANES + q + ", " + divisor));
        String fix = temporary("icmp uge " + LANES + left + ", " + divisor);
        String raw;
        if (remainder) {
            // Subtract d only from oversized remainders
            String correction = temporary("select <8 x i1> " + fix + ", " + LANES + divisor + ", " + LANES + "zeroinitializer");
            raw = temporary("sub " + LANES + left + ", " + correction);
        } else {
            // Subtracting a sign-extended true bit adds one
            raw = temporary("sub " + LANES + q + ", " + temporary("sext <8 x i1> " + fix + " to <8 x i32>"));
            // Opposite signs produce a negative quotient
            sign = temporary("xor " + LANES + sign + ", " + broadcast(new Value(INT, scale.sign())));
        }
        // Reapply each lane's sign
        return temporary("sub " + LANES + temporary("xor " + LANES + raw + ", " + sign) + ", " + sign);
    }

    // 10. Array layout and scan reuse
    // One range per private array or integer field
    private final Map<String, Long> arrayBounds = new HashMap<>();
    // Absolute bounds include negative remainders
    private final Map<String, Long> arraySizes = new HashMap<>();
    // Remember valid lengths and split records
    private final Map<String, Long> lengths = new HashMap<>();
    private final Set<String> splitRecords = new HashSet<>();
    // Track scalar copies and their size bounds
    private final Map<String, String> aliases = new HashMap<>();
    private final Map<String, Long> scalarSizes = new HashMap<>();

    // Track a[i] and a[i].field separately
    private String column(Splc.ExpressionContext e) {
        var a = e.DOT() == null ? e : e.expression(0);
        if (a.LBRACK() == null || a.expression(0).getChildCount() != 1) return "";
        return a.expression(0).getText() + (a == e ? "" : "." + e.Identifier().getText());
    }

    // Accept only unique scalars and private one-dimensional arrays
    private long maxAbs(Splc.ExpressionContext expr) {
        var e = inner(expr);
        if (e.Identifier() != null && e.getChildCount() == 1)
            return scalarSizes.getOrDefault(e.getText(), 1L << 31);
        if (e.LBRACK() != null && e.expression(0).getChildCount() == 1)
            return arraySizes.getOrDefault(e.expression(0).getText(), 1L << 31);
        return magnitude(e);
    }

    // 10.1 Bound stored values
    // A valid store to a[i] bounds i
    private long range(Splc.ExpressionContext expr, String index, long last) {
        var e = inner(expr);
        // Use the literal or the largest valid index
        if (e.Number() != null) return upper(e.getText());
        if (e.getChildCount() == 1 && e.getText().equals(index)) return last;
        // Look up the source column of a scalar copy
        if (e.getChildCount() == 1 || e.LBRACK() != null || e.DOT() != null)
            return arrayBounds.getOrDefault(e.getChildCount() == 1 ? aliases.get(e.getText()) : column(e), -1L);
        // Limit inference to addition, product and remainder
        if (e.expression().size() != 2 || e.MUL() == null && e.PLUS() == null && e.MOD() == null) return -1;
        long a = range(e.expression(0), index, last), b = range(e.expression(1), index, last);
        if (a < 0 || b < 0 || a > Integer.MAX_VALUE || b > Integer.MAX_VALUE) return -1;
        // A nonnegative remainder stays below its divisor
        if (e.MOD() != null) return b - 1;
        // Drop the bound on possible signed overflow
        long bound = e.MUL() != null ? a * b : a + b;
        return bound > Integer.MAX_VALUE ? -1 : bound;
    }

    // Bound a stored value using its array length
    private long storeRange(Splc.ExpressionContext store) {
        // Find the array behind the optional field access
        var lhs = inner(store.expression(0));
        var a = lhs.DOT() == null ? lhs : lhs.expression(0);
        var sub = a.expression(1);
        // Bound a plain index by the destination length
        String index = sub.Identifier() != null && sub.getChildCount() == 1 ? sub.getText() : "";
        return range(store.expression(1), index, lengths.get(a.expression(0).getText()) - 1);
    }

    // 10.2 Choose a column layout
    // Prove bounds only for private arrays and fields
    private void storageFacts(Splc.ProgramContext program) {
        // Forget facts from earlier programs
        lengths.clear();
        splitRecords.clear();
        aliases.clear();
        scalarSizes.clear();
        arrayBounds.clear();
        arraySizes.clear();
        // Gather candidate arrays and unsafe names
        Set<String> seen = new HashSet<>(), excluded = new HashSet<>(), narrow = new HashSet<>();
        for (var node : Trees.findAllRuleNodes(program, Splc.RULE_variableDecl)) {
            var v = (Splc.VariableDeclContext) node;
            // Member declarations belong to the enclosing record
            if (v.getParent() instanceof Splc.FieldDefContext) continue;
            String name = v.Identifier().getText();
            // Exclude parameters, shadowing and whole-array initializers
            if (!seen.add(name) || v.getParent() instanceof Splc.ParameterContext) excluded.add(name);
            if (v.getParent() instanceof Splc.LocalVarDefContext local && local.expression() != null) {
                if (!v.arrayDimension().isEmpty()) excluded.add(name);
                else {
                    // Record the source field and initial magnitude
                    aliases.put(name, column(inner(local.expression())));
                    scalarSizes.put(name, magnitude(local.expression()));
                }
            }
            // Consider one-dimensional arrays of known length
            if (v.arrayDimension().size() != 1) continue;
            long n = Long.parseLong(v.arrayDimension(0).Number().getText());
            if (n < 1 || n > Integer.MAX_VALUE) continue;
            lengths.put(name, n);
            // Require integer fields throughout the record
            if (v.type().STRUCT() != null) {
                Type t = typeOf(v.type());
                if (t.fields().values().stream().anyMatch(f -> f.type() != INT)) excluded.add(name);
                else splitRecords.add(name);
                // Keep small arrays and short records together
                if (t.fields().size() < 4 || n < 512) narrow.add(name);
            }
        }
        Set<String> scanned = new HashSet<>();
        // Only split columns with a read-only scan
        for (var node : Trees.findAllRuleNodes(program, Splc.RULE_whileStatement)) {
            if (splitRecords.isEmpty()) break;
            var body = ((Splc.WhileStatementContext) node).block();
            // Inspect the innermost loop only
            if (!Trees.findAllRuleNodes(body, Splc.RULE_whileStatement).isEmpty()) continue;
            Set<String> read = new HashSet<>();
            for (var item : Trees.findAllRuleNodes(body, Splc.RULE_expression)) {
                var e = (Splc.ExpressionContext) item;
                // A write through an address rules out a read-only scan
                if (e.ASSIGN() != null && e.expression(0).getChildCount() != 1) {
                    read.clear();
                    break;
                }
                if (e.DOT() != null && !column(e).isEmpty()) read.add(column(e));
            }
            // Favor scans that read at most two columns
            if (read.size() <= 2) for (String field : read) scanned.add(field.split("\\.")[0]);
        }
        // 10.3 Validate every store
        List<Splc.ExpressionContext> stores = new ArrayList<>();
        for (var node : Trees.findAllRuleNodes(program, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            // A passed array or a copied record keeps its original layout
            if (e.Identifier() != null && e.getChildCount() == 1 && lengths.containsKey(e.getText())) {
                if (!(e.getParent() instanceof Splc.ExpressionContext a) || a.LBRACK() == null || a.expression(0) != e
                        || splitRecords.contains(e.getText()) && (!(a.getParent() instanceof Splc.ExpressionContext field)
                        || field.DOT() == null)) excluded.add(e.getText());
            }
            // Handle assignments after checking array uses
            if (e.ASSIGN() == null) continue;
            var dest = inner(e.expression(0));
            if (dest.getChildCount() == 1) {
                // Invalidate the copy and widen its magnitude
                aliases.remove(dest.getText());
                scalarSizes.merge(dest.getText(), magnitude(e.expression(1)), Math::max);
            } else if (!column(dest).isEmpty()) {
                // Keep direct stores for the range check
                stores.add(e);
                // Exclude calls and assignments with side effects
                if (Trees.findAllRuleNodes(e.expression(1), Splc.RULE_expression).stream().anyMatch(n -> {
                    var part = (Splc.ExpressionContext) n;
                    return part.ASSIGN() != null || part.Identifier() != null && part.LPAREN() != null;
                })) excluded.add(column(dest).split("\\.")[0]);
            }
        }
        // Discard facts for unsafe names
        excluded.forEach(lengths::remove);
        excluded.forEach(aliases::remove);
        excluded.forEach(scalarSizes::remove);
        // Split only large records with a qualifying scan
        splitRecords.retainAll(lengths.keySet());
        splitRecords.removeAll(narrow);
        splitRecords.retainAll(scanned);
        // Keep writes to eligible arrays
        stores.removeIf(s -> !lengths.containsKey(column(inner(s.expression(0))).split("\\.")[0]));
        // Propose bounds from the stores, then prove every update
        for (var s : stores) {
            var rhs = inner(s.expression(1));
            // Seed each bound with the largest incoming value
            long max = rhs.MOD() != null ? magnitude(rhs) : storeRange(s);
            arrayBounds.merge(column(inner(s.expression(0))), max < 0 ? Long.MAX_VALUE : max, Math::max);
            arraySizes.merge(column(inner(s.expression(0))), magnitude(rhs), Math::max);
        }
        // Drop unknown or excessive bounds
        arrayBounds.values().removeIf(n -> n >= Integer.MAX_VALUE);
        int count;
        // Repeat when a bound loses its supporting facts
        do {
            count = arrayBounds.size();
            // Recheck stores whose columns still have a bound
            for (var s : stores) {
                String name = column(inner(s.expression(0)));
                if (!arrayBounds.containsKey(name)) continue;
                // Check the store again with the remaining bounds
                long bound = storeRange(s);
                if (bound < 0 || bound > arrayBounds.get(name)) arrayBounds.remove(name);
            }
        } while (count != arrayBounds.size());
    }

    // 10.4 Group modular sums
    // Reassociate only independent additions to a private sum
    private boolean groupSum(Splc.BlockContext block, Batch plan, int width) {
        var stmts = block.statement();
        // Require a straight-line loop body
        if (stmts.size() < 2 || stmts.stream().anyMatch(s -> s.localVarDef() == null && s.expressionStatement() == null))
            return false;
        // Reject short circuits, calls and nested writes
        for (var node : Trees.findAllRuleNodes(block, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.AND() != null || e.OR() != null || e.Identifier() != null && e.LPAREN() != null
                    || e.ASSIGN() != null && !(e.getParent() instanceof Splc.ExpressionStatementContext)) return false;
        }
        // Find a scalar update other than the counter
        for (var stmt : stmts) {
            var write = laneWrite(stmt);
            if (write == null || write.expression(0).getChildCount() != 1) continue;
            // Ignore updates of the induction variable
            var target = write.expression(0);
            String name = target.getText();
            if (name.equals(plan.index().getText())) continue;
            // Match a positive constant modulus
            var rhs = inner(write.expression(1));
            if (rhs.MOD() == null || !rhs.expression(1).getText().matches("[1-9][0-9]{0,8}")) continue;
            int mod = Integer.parseInt(rhs.expression(1).getText());
            rhs = inner(rhs.expression(0));
            // Require one read and one write of the same sum
            if (rhs.PLUS() == null || rhs.expression().size() != 2 || !rhs.expression(0).getText().equals(name)
                    || Trees.findAllTokenNodes(block, Splc.Identifier).stream().filter(t -> t.getText().equals(name)).count() != 2
                    || !lookup(name).privateScalar()) continue;
            // The signed remainder can move past nonnegative terms if nothing overflows
            if (scalarSizes.getOrDefault(name, Long.MAX_VALUE) >= mod) continue;
            if (chainRead == null && range(rhs.expression(1), plan.index().getText(), Integer.MAX_VALUE) < 0) continue;
            // Save the starting value once
            Value total = emitValue(target);
            List<Value> parts = new ArrayList<>();
            // Reserve space for the running sum
            long room = Integer.MAX_VALUE - (long) mod;
            for (int k = 0; k < width; k++) {
                // Give each unrolled copy its own locals
                scopes.push(new HashMap<>());
                for (var s : stmts) {
                    if (s != stmt) visit(s);
                    else {
                        // Collect the term without changing the sum
                        Value term = emitValue(rhs.expression(1));
                        parts.add(term);
                        // Deduct its upper bound from the available range
                        long bound = upper(term.operand());
                        if (bound < 0) room = -1;
                        else room -= bound;
                    }
                }
                // Drop writes to expired locals
                for (Address local : scopes.pop().values()) pending.remove(local.pointer());
            }
            // Keep the original order for mixed signs and uncertain bounds
            if (room < 0) {
                for (Value part : parts)
                    total = divideByConstant(new Value(INT, temporary("add " + total.typed() + ", " + part.operand())), mod, true);
            } else {
                // Combine a balanced tree and take one remainder
                for (int gap = 1; gap < width; gap *= 2)
                    for (int i = 0; i + gap < width; i += 2 * gap)
                        parts.set(i, new Value(INT, temporary("add " + parts.get(i).typed() + ", " + parts.get(i + gap).operand())));
                // Include the starting value before reducing
                total = new Value(INT, temporary("add " + total.typed() + ", " + parts.get(0).operand()));
                total = divideByConstant(total, mod, true);
            }
            // Publish the final sum
            store(lookup(name), total);
            return true;
        }
        return false;
    }

    // 10.5 Reuse stable scans
    // A local threshold, an idempotent write or a periodic update
    private boolean reuseScan(Splc.WhileStatementContext outer, List<Splc.StatementContext> code) {
        // Require a simple outer loop test
        if (code.size() < 3 || !comparison(outer.expression())
                || !outer.expression().expression().stream().allMatch(this::simpleValue)) return false;
        // Locate the scan after the optional key and reset
        var local = code.get(0).localVarDef();
        int rest = local == null ? 2 : 3;
        if (code.size() <= rest) return false;
        // Require a scan controlled by a strict upper bound
        var scan = code.get(rest - 1).whileStatement();
        if (scan == null || scan.expression().LT() == null) return false;
        // Check the expected updates and counter step
        var body = scan.block().statement();
        if (body.size() != (local == null ? 3 : 2)) return false;
        String key = null;
        // Accept a fresh integer key with a simple initializer
        if (local != null) {
            if (local.expression() == null || !simpleValue(local.expression()) || local.variableDecl().type().INT() == null
                    || !local.variableDecl().arrayDimension().isEmpty()) return false;
            key = local.variableDecl().Identifier().getText();
            if (scopes.stream().anyMatch(m -> m.containsKey(local.variableDecl().Identifier().getText()))) return false;
        }
        // Separate the scan counter from the limit
        var idx = scan.expression().expression(0);
        var limit = scan.expression().expression(1);
        String i = idx.getText();
        // Require a private counter that runs from zero by ones
        if (idx.Identifier() == null || idx.getChildCount() != 1 || limit.getChildCount() != 1
                || i.equals(key) || limit.getText().equals(key) || i.equals(limit.getText())
                || !assigns(code.get(rest - 2), i, "0") || !assigns(body.get(body.size()-1), i, i + "+1")
                || !lookup(i).privateScalar()) return false;
        // A row scan resets its column index each time
        var grid = local == null ? body.get(1).whileStatement() : null;
        String j = null;
        Batch plan;
        if (grid != null) {
            // Require constant bounds for both grid dimensions
            var test = grid.expression();
            if (test.LT() == null || test.expression(0).getChildCount() != 1
                    || !test.expression(1).getText().matches("[1-9][0-9]{0,7}")
                    || !limit.getText().matches("[1-9][0-9]{0,7}")) return false;
            // Check the inner reset and increment
            j = test.expression(0).getText();
            if (i.equals(j) || !assigns(body.get(0), j, "0") || !lookup(j).privateScalar()) return false;
            // Check the inner body and its unit step
            body = grid.block().statement();
            if (body.size() != 2 || !assigns(body.get(1), j, j + "+1")) return false;
            plan = new Batch(idx, limit, "icmp slt", 1);
        } else {
            // Use the ordinary unit-step plan for a flat scan
            plan = batchPlan(scan);
            if (plan == null || plan.step() != 1) return false;
        }

        // Locate the optional leading array write
        var first = laneWrite(body.get(0));
        if (first == null) return false;
        boolean overwrite = first.expression(0).getChildCount() != 1;
        if (overwrite && (local != null || grid != null)) return false;
        // Find the accumulation with or without a guard
        var sumLine = body.get(overwrite ? 1 : 0);
        var acc = laneWrite(sumLine);
        if (acc == null || acc.expression(0).getChildCount() != 1) return false;
        // Allow a single guarded update
        var cond = sumLine.ifStatement();
        if (cond != null && (cond.ELSE() != null || cond.block(0).statement().size() != 1)) return false;
        // Match a private sum updated by addition
        var sum = acc.expression(0);
        var add = inner(acc.expression(1));
        String name = sum.getText();
        if (name.equals(i) || name.equals(key) || !lookup(name).privateScalar()
                || add.PLUS() == null || add.expression().size() != 2 || !add.expression(0).getText().equals(name)) return false;
        // No other read may observe a partial sum
        var read = Trees.findAllTokenNodes(scan, Splc.Identifier);
        if (read.stream().filter(x -> x.getText().equals(name)).count() != 2) return false;
        // Count every input changed between scans
        for (var stmt : code.subList(rest, code.size())) {
            // Allow simple scalar updates after the scan
            var update = laneWrite(stmt);
            if (stmt.expressionStatement() == null || update == null || update.expression(0).getChildCount() != 1
                    || !simpleValue(update.expression(1))) return false;
            String id = update.expression(0).getText();
            // A cached grid leaves the column index at its last value
            if (id.equals(j) || id.equals(key) || id.equals(limit.getText()) || !lookup(id).privateScalar()) return false;
            // Track at most one changing input as the cache key
            if (id.equals(i) || id.equals(name) || read.stream().noneMatch(t -> t.getText().equals(id))) continue;
            if (key != null) return false;
            key = id;
        }
        // Check nested writes and helper calls
        for (var node : Trees.findAllRuleNodes(scan.block(), Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.ASSIGN() != null && !(e.getParent() instanceof Splc.ExpressionStatementContext)
                    || e.Identifier() != null && e.LPAREN() != null && (e.argumentList() == null
                    || !scalarHelper(smallFunctions.get(e.Identifier().getText()), false))) return false;
            // Flat scans access the current element directly
            if (grid == null && e.LBRACK() != null
                    && (e.expression(0).getChildCount() != 1 || !e.expression(1).getText().equals(i))) return false;
        }
        Rotation rotation = null;
        if (local == null && grid == null) {
            // Locate the array update before or after the sum
            var line = body.get(overwrite ? 0 : 1);
            var effect = laneWrite(line);
            if (line.expressionStatement() == null || effect == null || !limit.getText().matches("[1-9][0-9]{1,7}")) return false;
            var left = effect.expression(0);
            // Require a known column independent of the key
            String cell = column(left);
            if (cell.isEmpty() || !lengths.containsKey(cell.split("\\.")[0])) return false;
            if (key != null) for (var ref : Trees.findAllTokenNodes(effect, Splc.Identifier))
                if (ref.getText().equals(key)) return false;
            var rhs = inner(effect.expression(1));
            // Distinguish an overwrite from a periodic increment
            if (overwrite) {
                // Repeating this assignment has no further effect
                for (var n : Trees.findAllRuleNodes(rhs, Splc.RULE_expression))
                    if (column((Splc.ExpressionContext) n).equals(cell)) return false;
            } else {
                // Recognize a periodic update after the sum
                rotation = rotation(effect, i, Integer.parseInt(limit.getText()));
                if (rotation == null) return false;
            }
        }
        // Use fewer cache slots for periodic states
        int slots = key == null ? 1 : rotation == null ? 2048 : 256;
        Query q = new Query(key, sum, plan, slots, null, rotation, null);
        // Clear cached entries and register the scan
        instruction("call void @llvm.memset.p0.i64(ptr @scan.cache, i8 0, i64 " + (16 * q.rows()) + ", i1 false)");
        queries.put(scan, q);
        return true;
    }

    // 10.6 Track the phase and pending steps
    // (state + fixed step) % m repeats after m passes
    private Rotation rotation(Splc.ExpressionContext update, String i, int size) {
        var lhs = update.expression(0);
        var rhs = inner(update.expression(1));
        // Limit the modulus to 2 through 16
        if (rhs.MOD() == null || !rhs.expression(1).getText().matches("[2-9]|1[0-6]")) return null;
        int m = Integer.parseInt(rhs.expression(1).getText());
        // Require a normalized starting value
        if (arrayBounds.getOrDefault(column(lhs), Long.MAX_VALUE) >= m) return null;
        var part = inner(rhs.expression(0));
        // Leave room for one period of skipped steps
        long max = range(part, i, size - 1);
        if (max < 0 || max * m > Integer.MAX_VALUE) return null;
        // Peel fixed additions from the update
        while (part.PLUS() != null && part.expression().size() == 2) {
            var step = part.expression(1);
            if (step.Number() == null && !step.getText().equals(i) && column(step).isEmpty()
                    || step.getText().equals(lhs.getText())) return null;
            part = inner(part.expression(0));
        }
        // The remaining term must be the original cell
        if (!part.getText().equals(lhs.getText())) return null;
        Address phase = allocate(INT), lag = allocate(INT);
        // Start at phase zero with no skipped writes
        store(phase, new Value(INT, "0"));
        store(lag, new Value(INT, "0"));
        return new Rotation(update, m, phase, lag);
    }

    // Return the current phase and advance it modulo the period
    private String advance(Address address, int period) {
        // Keep the old phase as the current lookup key
        String old = emitTemporary("load i32, ptr " + address.pointer());
        String end = temporary("icmp eq i32 " + old + ", " + (period - 1));
        // Wrap the next phase to zero at the end
        store(address, select(end, new Value(INT, "0"), addConstant(old, 1)));
        return old;
    }

    // 10.7 Apply skipped updates
    // Materialize deferred writes before a miss and before leaving the loop
    private void applySkipped(Query q) {
        var cycle = q.rotation();
        String lag = emitTemporary("load i32, ptr " + cycle.lag().pointer());
        // Skip the pass when all updates are visible
        String from = currentBlock, body = label("phase.apply"), done = label("phase.done");
        branch(temporary("icmp ne i32 " + lag + ", 0"), body, done);
        startBlock(body);
        // Bind the scan index to the loop counter
        String index = temporary("phi i32 [0, %" + from + "], [%" + body + ".next, %" + body + "]");
        blockValues.put(lookup(q.plan().index().getText()).pointer(), new Value(INT, index));
        var write = cycle.update();
        // Recover one step before the remainder
        Value state = emitValue(write.expression(0));
        Value next = emitValue(inner(write.expression(1)).expression(0));
        String step = temporary("sub " + next.typed() + ", " + state.operand());
        // Combine all skipped steps into one update
        String delta = temporary("mul i32 " + lag + ", " + step);
        Value sum = new Value(INT, temporary("add " + state.typed() + ", " + delta));
        store(emitAddress(write.expression(0)), divideByConstant(sum, cycle.period(), true));
        // Move to the next cell
        instruction("%" + body + ".next = add i32 " + index + ", 1");
        branch(temporary("icmp slt i32 %" + body + ".next, " + q.plan().limit().getText()), body, done);
        startBlock(done);
        // Mark memory as current
        store(cycle.lag(), new Value(INT, "0"));
    }

    // 10.8 Cache four pointer hops
    // Cache every fourth successor of a read-only index chain
    private static final int HOPS = 4;
    private Splc.ExpressionContext chainRead;
    // Store the jump table and current position
    private static final String JUMP_TABLE = "@chain.jump";
    private String ahead;
    private int hop;

    // Build a jump table for long, read-only index chains
    private void prepareChain(Splc.BlockContext block, Batch plan, String tail) {
        // Reject early exits
        if (!Trees.findAllRuleNodes(block, Splc.RULE_returnStatement).isEmpty()) return;
        Set<String> stores = new HashSet<>();
        Map<String, Integer> writes = new HashMap<>();
        // Count writes and collect modified columns
        for (var node : Trees.findAllRuleNodes(block, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.Identifier() != null && e.LPAREN() != null || e.AND() != null || e.OR() != null) return;
            if (e.ASSIGN() != null) {
                // Accept only standalone assignments
                if (!(e.getParent() instanceof Splc.ExpressionStatementContext)) return;
                var dest = inner(e.expression(0));
                if (dest.getChildCount() == 1) writes.merge(dest.getText(), 1, Integer::sum);
                else stores.add(column(dest));
            }
        }
        // Find a transition of the form x = a[x]
        for (var s : block.statement()) {
            if (s.expressionStatement() == null) continue;
            var write = laneWrite(s);
            if (write == null || write.expression(0).getChildCount() != 1) continue;
            // Extract the updated index and its source array
            var src = inner(write.expression(1));
            String x = write.expression(0).getText();
            String name = column(src);
            // Require an unchanged array with a known length
            if (src.LBRACK() == null || !src.expression(1).getText().equals(x)
                    || !lengths.containsKey(name) || stores.contains(name)) continue;
            long n = lengths.get(name);
            // Limit table size and require one update of x
            if (n < 16 || n > 32768 || lookup(name).type().element() != INT || writes.get(x) != 1
                    || block.statement().stream().anyMatch(t -> t.localVarDef() != null
                    && t.localVarDef().variableDecl().Identifier().getText().equals(x)) || !lookup(x).privateScalar()) continue;
            // Short traversals use the scalar loop
            String setup = label("jump.init"), fill = label("jump.fill"), ready = label("jump.ready");
            batchTest(plan, setup, tail, (int)n * 4);
            startBlock(setup);
            // No calls or nested loops can overwrite this scratch space
            helpers.add(JUMP_TABLE + " = private global [32768 x i32] zeroinitializer");
            jump(fill);
            startBlock(fill);
            // Start a chain at each array index
            String index = temporary("phi i32 [0, %" + setup + "], [%" + fill + ".next, %" + fill + "]");
            String next = index;
            // Freeze each loaded index before following the next link
            for (int j = 0; j < HOPS; j++) {
                String p = temporary("getelementptr i32, ptr " + lookup(name).pointer() + ", i32 " + next);
                next = temporary("freeze i32 " + emitTemporary("load i32, ptr " + p));
                // Unvisited entries may be uninitialized
                if (j + 1 == HOPS) break;
                // Keep intermediate indices in bounds
                if (Long.bitCount(n) == 1) next = temporary("and i32 " + next + ", " + (n - 1));
                else next = temporary("select i1 " + temporary("icmp ult i32 " + next + ", " + n)
                        + ", i32 " + next + ", i32 0");
            }
            // Store the fourth successor for this starting index
            String slot = temporary("getelementptr i32, ptr " + JUMP_TABLE + ", i32 " + index);
            instruction("store i32 " + next + ", ptr " + slot);
            instruction("%" + fill + ".next = add i32 " + index + ", 1");
            branch(temporary("icmp ult i32 %" + fill + ".next, " + n), fill, ready);
            // Enable lookahead in the unrolled loop
            startBlock(ready);
            chainRead = src;
            hop = 0;
            return;
        }
    }

    // 10.9 Fold repeated signed remainders
    // Sum a repeated read-only pass once when signs agree
    private void repeatedRemainder(Splc.WhileStatementContext loop) {
        var guard = inner(loop.expression());
        var code = loop.block().statement();
        // Match a countdown around a single scan
        if (code.size() != 3 || code.get(1).whileStatement() == null || guard.GT() == null
                || guard.expression(0).Identifier() == null || guard.expression(0).getChildCount() != 1
                || !guard.expression(1).getText().equals("0")) return;
        // Inspect the inner scan
        var scan = code.get(1).whileStatement();
        var cond = inner(scan.expression());
        var work = scan.block().statement();
        // Require an addition and index step with a fixed bound
        if (work.size() != 2 || work.get(0).expressionStatement() == null || cond.LT() == null
                || cond.expression(0).Identifier() == null || cond.expression(0).getChildCount() != 1
                || !cond.expression(1).getText().matches("[1-9][0-9]{1,7}")) return;
        // Require a scalar destination
        var op = laneWrite(work.get(0));
        if (op == null || op.expression(0).getChildCount() != 1) return;
        // Identify the index, repeat count and private sum
        String i = cond.expression(0).getText(), rounds = guard.expression(0).getText(), sum = op.expression(0).getText();
        var rhs = inner(op.expression(1));
        // Check the modulus, reset and both counter steps
        if (rhs.MOD() == null || !rhs.expression(1).getText().matches("[1-9][0-9]{0,8}")
                || !assigns(code.get(0), i, "0") || !assigns(code.get(2), rounds, rounds+"-1")
                || !assigns(work.get(1), i, i+"+1") || new HashSet<>(List.of(sum, i, rounds)).size() != 3
                || !lookup(sum).privateScalar() || !lookup(i).privateScalar() || !lookup(rounds).privateScalar()) return;
        // Match sum = (sum + term) % m
        var add = inner(rhs.expression(0));
        if (add.PLUS() == null || add.expression().size() != 2 || !add.expression(0).getText().equals(sum)) return;
        var term = add.expression(1);
        // Require the same side-effect-free term on every pass
        for (var node : Trees.findAllRuleNodes(term, Splc.RULE_expression)) {
            var e = (Splc.ExpressionContext) node;
            if (e.ASSIGN() != null || e.AND() != null || e.OR() != null || e.POW() != null
                    || e.Identifier() != null && e.LPAREN() != null
                    || e.getText().equals(sum) || e.getText().equals(rounds)) return;
        }
        // Read the invariant scan dimensions
        int m = Integer.parseInt(rhs.expression(1).getText());
        String length = cond.expression(1).getText();
        Value repeats = emitValue(guard.expression(0));
        String init = label("reduce.init"), pass = label("reduce.scan"), fast = label("reduce.fast"), end = label("reduce.end");
        // Keep short runs on the original path
        branch(temporary("icmp sge " + repeats.typed() + ", 4"), init, end);
        startBlock(init);
        // Test the initial sum against both signed ranges
        String seed = temporary("sext " + emitValue(op.expression(0)).typed() + " to i64");
        String positive = temporary("icmp ult i64 " + seed + ", " + m);
        String negative = temporary("icmp ult i64 " + temporary("sub i64 0, " + seed) + ", " + m);
        // Enter the scan with the initial sign checks
        jump(pass);
        startBlock(pass);
        String id = "%" + pass + ".";
        // Carry the index and a wide sum through the scan
        String j = temporary("phi i32 [0, %" + init + "], [" + id + "next, %" + pass + "]");
        String acc = temporary("phi i64 [0, %" + init + "], [" + id + "delta, %" + pass + "]");
        // Track both possible signs across the scan
        String pos = temporary("phi i1 [" + positive + ", %" + init + "], [" + id + "pos, %" + pass + "]");
        String neg = temporary("phi i1 [" + negative + ", %" + init + "], [" + id + "neg, %" + pass + "]");
        // Evaluate the term at the current index
        blockValues.put(lookup(i).pointer(), new Value(INT, j));
        Value x = emitValue(term);
        // Each original 32-bit addition must fit
        int cap = Integer.MAX_VALUE - m + 1;
        String p = temporary("icmp ule " + x.typed() + ", " + cap);
        String n = temporary("icmp ule i32 " + temporary("sub i32 0, " + x.operand()) + ", " + cap);
        // Rule out each sign as soon as a term fails
        instruction(id + "pos = and i1 " + pos + ", " + p);
        instruction(id + "neg = and i1 " + neg + ", " + n);
        // Accumulate one full pass in 64 bits
        instruction(id + "delta = add i64 " + acc + ", " + temporary("sext " + x.typed() + " to i64"));
        instruction(id + "next = add i32 " + j + ", 1");
        // Test the completed pass before scaling it
        String last = label("reduce.check");
        branch(temporary("icmp ult i32 " + id + "next, " + length), pass, last);
        startBlock(last);
        // Fall back for mixed signs or possible overflow
        branch(temporary("or i1 " + id + "pos, " + id + "neg"), fast, end);
        startBlock(fast);
        // Scale one reduced pass by the repeat count
        String part = temporary("srem i64 " + id + "delta, " + m);
        String all = temporary("mul i64 " + part + ", " + temporary("zext " + repeats.typed() + " to i64"));
        // Include the initial sum, then narrow the result
        String reduced = temporary("srem i64 " + temporary("add i64 " + seed + ", " + all) + ", " + m);
        store(lookup(sum), new Value(INT, temporary("trunc i64 " + reduced + " to i32")));
        // Restore both counters as at loop exit
        store(lookup(i), new Value(INT, length));
        store(lookup(rounds), new Value(INT, "0"));
        jump(end);
        startBlock(end);
    }
}
