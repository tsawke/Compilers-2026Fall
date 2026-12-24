# Compilers - 2026Fall - Assignment - IV

**Name:** ***

**Student ID:** ***

**Date:** Nov 3, 2026

---

## 1.

![Given grammar](./assets/cs323-assignment4-grammar.png)

![Question 1](./assets/cs323-assignment4-q1.png)

Sol:

### (a)

For SLR (simple LR) parsing, first augment the grammar with $S'\to S$. Number the productions as follows:

$$
\begin{aligned}
(0)\quad S'&\to S,\\
(1)\quad S&\to\mathrm{id}(A),\\
(2)\quad A&\to ER,\\
(3)\quad A&\to\varepsilon,\\
(4)\quad R&\to\texttt{,}\ ER,\\
(5)\quad R&\to\varepsilon,\\
(6)\quad E&\to TQ,\\
(7)\quad Q&\to\texttt{+}\ TQ,\\
(8)\quad Q&\to\varepsilon,\\
(9)\quad T&\to\mathrm{id},\\
(10)\quad T&\to\mathrm{num},\\
(11)\quad T&\to(E).
\end{aligned}
$$

Here, LR means scanning left to right and building a rightmost derivation in reverse. `id` and `num` are single tokens, and `$` marks the end of input.

The FIRST and FOLLOW sets are:

| Non-terminal | FIRST | FOLLOW |
| --- | --- | --- |
| $S$ | `{id}` | `{$}` |
| $A$ | `{id, num, '(', ε}` | `{')'}` |
| $R$ | `{',', ε}` | `{')'}` |
| $E$ | `{id, num, '('}` | `{',', ')'}` |
| $Q$ | `{'+', ε}` | `{',', ')'}` |
| $T$ | `{id, num, '('}` | `{'+', ',', ')'}` |

Start with $I_0=\operatorname{CLOSURE}(\{S'\to\cdot S\})$. If the dot is before a non-terminal, add its productions with the dot at the start. Repeat until no new items appear.

For GOTO, move the dot past the chosen symbol and take closure again. For example, $\operatorname{GOTO}(I_2,\texttt{(})$ starts with $S\to\mathrm{id}(\cdot A)$. Closure adds the productions of $A$, then $E$, then $T$.

The complete LR(0) item sets are listed below. Each heading shows how that set is first reached. An empty production is written as `A -> ·`, `R -> ·`, or `Q -> ·`; its dot is already at the end.

```text
I0 = CLOSURE({[S' -> · S]})
  S' -> · S
  S -> · id ( A )
```

```text
I1 = GOTO(I0, 'S')
  S' -> S ·
```

```text
I2 = GOTO(I0, 'id')
  S -> id · ( A )
```

```text
I3 = GOTO(I2, '(')
  S -> id ( · A )
  A -> · E R
  A -> ·
  E -> · T Q
  T -> · id
  T -> · num
  T -> · ( E )
```

```text
I4 = GOTO(I3, 'A')
  S -> id ( A · )
```

```text
I5 = GOTO(I3, 'E')
  A -> E · R
  R -> · , E R
  R -> ·
```

```text
I6 = GOTO(I3, 'T')
  E -> T · Q
  Q -> · + T Q
  Q -> ·
```

```text
I7 = GOTO(I3, 'id')
  T -> id ·
```

```text
I8 = GOTO(I3, 'num')
  T -> num ·
```

```text
I9 = GOTO(I3, '(')
  E -> · T Q
  T -> · id
  T -> · num
  T -> · ( E )
  T -> ( · E )
```

```text
I10 = GOTO(I4, ')')
  S -> id ( A ) ·
```

```text
I11 = GOTO(I5, 'R')
  A -> E R ·
```

```text
I12 = GOTO(I5, ',')
  R -> , · E R
  E -> · T Q
  T -> · id
  T -> · num
  T -> · ( E )
```

```text
I13 = GOTO(I6, 'Q')
  E -> T Q ·
```

```text
I14 = GOTO(I6, '+')
  Q -> + · T Q
  T -> · id
  T -> · num
  T -> · ( E )
```

```text
I15 = GOTO(I9, 'E')
  T -> ( E · )
```

```text
I16 = GOTO(I12, 'E')
  R -> · , E R
  R -> , E · R
  R -> ·
```

```text
I17 = GOTO(I14, 'T')
  Q -> · + T Q
  Q -> + T · Q
  Q -> ·
```

```text
I18 = GOTO(I15, ')')
  T -> ( E ) ·
```

```text
I19 = GOTO(I16, 'R')
  R -> , E R ·
```

```text
I20 = GOTO(I17, 'Q')
  Q -> + T Q ·
```

This gives $21$ states, $I_0$ through $I_{20}$. The table below also includes transitions that return to an existing state.

For a terminal transition $\operatorname{GOTO}(I_i,a)=I_j$, put `sj` in ACTION($i,a$). For a completed item $B\to\alpha\cdot$, put `rk` on every token in FOLLOW($B$), where $k$ is its production number. The item $S'\to S\cdot$ gives `acc` on `$`.

For example, $I_6$ contains $Q\to\cdot+TQ$ and $Q\to\cdot$. So `+` shifts to state $14$, while `,` and `)` reduce by production $8$.

In both tables, `sj` means shift to state $j$, `rk` means reduce by production $k$, and `acc` means accept. A dash marks an undefined entry. An undefined ACTION entry is an error.

The ACTION table is:

| State | `id` | `num` | `(` | `)` | `,` | `+` | `$` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 0 | `s2` | - | - | - | - | - | - |
| 1 | - | - | - | - | - | - | `acc` |
| 2 | - | - | `s3` | - | - | - | - |
| 3 | `s7` | `s8` | `s9` | `r3` | - | - | - |
| 4 | - | - | - | `s10` | - | - | - |
| 5 | - | - | - | `r5` | `s12` | - | - |
| 6 | - | - | - | `r8` | `r8` | `s14` | - |
| 7 | - | - | - | `r9` | `r9` | `r9` | - |
| 8 | - | - | - | `r10` | `r10` | `r10` | - |
| 9 | `s7` | `s8` | `s9` | - | - | - | - |
| 10 | - | - | - | - | - | - | `r1` |
| 11 | - | - | - | `r2` | - | - | - |
| 12 | `s7` | `s8` | `s9` | - | - | - | - |
| 13 | - | - | - | `r6` | `r6` | - | - |
| 14 | `s7` | `s8` | `s9` | - | - | - | - |
| 15 | - | - | - | `s18` | - | - | - |
| 16 | - | - | - | `r5` | `s12` | - | - |
| 17 | - | - | - | `r8` | `r8` | `s14` | - |
| 18 | - | - | - | `r11` | `r11` | `r11` | - |
| 19 | - | - | - | `r4` | - | - | - |
| 20 | - | - | - | `r7` | `r7` | - | - |

The GOTO table is:

| State | $S$ | $A$ | $R$ | $E$ | $Q$ | $T$ |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | 1 | - | - | - | - | - |
| 1 | - | - | - | - | - | - |
| 2 | - | - | - | - | - | - |
| 3 | - | 4 | - | 5 | - | 6 |
| 4 | - | - | - | - | - | - |
| 5 | - | - | 11 | - | - | - |
| 6 | - | - | - | - | 13 | - |
| 7 | - | - | - | - | - | - |
| 8 | - | - | - | - | - | - |
| 9 | - | - | - | 15 | - | 6 |
| 10 | - | - | - | - | - | - |
| 11 | - | - | - | - | - | - |
| 12 | - | - | - | 16 | - | 6 |
| 13 | - | - | - | - | - | - |
| 14 | - | - | - | - | - | 17 |
| 15 | - | - | - | - | - | - |
| 16 | - | - | 19 | - | - | - |
| 17 | - | - | - | - | 20 | - |
| 18 | - | - | - | - | - | - |
| 19 | - | - | - | - | - | - |
| 20 | - | - | - | - | - | - |

### (b)

Every ACTION entry contains at most one action. There are no shift/reduce or reduce/reduce conflicts.

Therefore, the grammar is SLR(1). No conflict resolution is needed.

### (c)

Append the end marker to the input:

```text
id ( id + num , id ) $
```

The stack alternates between states and grammar symbols. Its top is on the right. Each row shows the stack and remaining input before the action. For an $\varepsilon$ reduction, pop nothing and use GOTO from the current state.

| Step | Stack | Remaining input | Action |
| --- | --- | --- | --- |
| 1 | `0` | `id ( id + num , id ) $` | `s2`: shift `id` |
| 2 | `0 id 2` | `( id + num , id ) $` | `s3`: shift `(` |
| 3 | `0 id 2 ( 3` | `id + num , id ) $` | `s7`: shift `id` |
| 4 | `0 id 2 ( 3 id 7` | `+ num , id ) $` | `r9`: `T -> id` |
| 5 | `0 id 2 ( 3 T 6` | `+ num , id ) $` | `s14`: shift `+` |
| 6 | `0 id 2 ( 3 T 6 + 14` | `num , id ) $` | `s8`: shift `num` |
| 7 | `0 id 2 ( 3 T 6 + 14 num 8` | `, id ) $` | `r10`: `T -> num` |
| 8 | `0 id 2 ( 3 T 6 + 14 T 17` | `, id ) $` | `r8`: `Q -> ε` |
| 9 | `0 id 2 ( 3 T 6 + 14 T 17 Q 20` | `, id ) $` | `r7`: `Q -> + T Q` |
| 10 | `0 id 2 ( 3 T 6 Q 13` | `, id ) $` | `r6`: `E -> T Q` |
| 11 | `0 id 2 ( 3 E 5` | `, id ) $` | `s12`: shift `,` |
| 12 | `0 id 2 ( 3 E 5 , 12` | `id ) $` | `s7`: shift `id` |
| 13 | `0 id 2 ( 3 E 5 , 12 id 7` | `) $` | `r9`: `T -> id` |
| 14 | `0 id 2 ( 3 E 5 , 12 T 6` | `) $` | `r8`: `Q -> ε` |
| 15 | `0 id 2 ( 3 E 5 , 12 T 6 Q 13` | `) $` | `r6`: `E -> T Q` |
| 16 | `0 id 2 ( 3 E 5 , 12 E 16` | `) $` | `r5`: `R -> ε` |
| 17 | `0 id 2 ( 3 E 5 , 12 E 16 R 19` | `) $` | `r4`: `R -> , E R` |
| 18 | `0 id 2 ( 3 E 5 R 11` | `) $` | `r2`: `A -> E R` |
| 19 | `0 id 2 ( 3 A 4` | `) $` | `s10`: shift `)` |
| 20 | `0 id 2 ( 3 A 4 ) 10` | `$` | `r1`: `S -> id ( A )` |
| 21 | `0 S 1` | `$` | Accept |

The parser reaches state $1$ with only `$` left in the input. Therefore, the SLR parser accepts the string.

---

## 2.

![Question 2](./assets/cs323-assignment4-q2.png)

Sol:

### (a)

Use the same augmented grammar, production numbers, and FIRST sets as in Question 1. CLR means canonical LR. Here, each LR(1) item has one lookahead token.

For an item $[B\to\alpha\cdot C\beta,a]$, closure adds $[C\to\cdot\gamma,b]$ for every production $C\to\gamma$ and every $b\in\operatorname{FIRST}(\beta a)$. Repeat until no new items appear.

Use $J_0,J_1,\ldots$ for the LR(1) states. To keep the list short, `[B -> α · β, L]` stands for one item for each lookahead in $L$. This only groups items inside one state. States with different lookaheads are kept separate.

For example, $J_3$ contains $[A\to\cdot ER,\texttt{)}]$. Since $R$ can start with `,` or be empty, closure gives $E\to\cdot TQ$ with lookaheads `,` and `)`. Since $Q$ can start with `+` or be empty, the $T$ items also get `+`.

Inside $T\to(\cdot E)$, the terminal `)` follows $E$ directly. Thus the closure items for $E$ have only `)` as their lookahead.

The complete canonical LR(1) item sets are:

```text
J0 = CLOSURE({[S' -> · S, {$}]})
  [S' -> · S, {$}]
  [S -> · id ( A ), {$}]
```

```text
J1 = GOTO(J0, 'S')
  [S' -> S ·, {$}]
```

```text
J2 = GOTO(J0, 'id')
  [S -> id · ( A ), {$}]
```

```text
J3 = GOTO(J2, '(')
  [S -> id ( · A ), {$}]
  [A -> · E R, {')'}]
  [A -> ·, {')'}]
  [E -> · T Q, {',', ')'}]
  [T -> · id, {'+', ',', ')'}]
  [T -> · num, {'+', ',', ')'}]
  [T -> · ( E ), {'+', ',', ')'}]
```

```text
J4 = GOTO(J3, 'A')
  [S -> id ( A · ), {$}]
```

```text
J5 = GOTO(J3, 'E')
  [A -> E · R, {')'}]
  [R -> · , E R, {')'}]
  [R -> ·, {')'}]
```

```text
J6 = GOTO(J3, 'T')
  [E -> T · Q, {',', ')'}]
  [Q -> · + T Q, {',', ')'}]
  [Q -> ·, {',', ')'}]
```

```text
J7 = GOTO(J3, 'id')
  [T -> id ·, {'+', ',', ')'}]
```

```text
J8 = GOTO(J3, 'num')
  [T -> num ·, {'+', ',', ')'}]
```

```text
J9 = GOTO(J3, '(')
  [E -> · T Q, {')'}]
  [T -> · id, {'+', ')'}]
  [T -> · num, {'+', ')'}]
  [T -> · ( E ), {'+', ')'}]
  [T -> ( · E ), {'+', ',', ')'}]
```

```text
J10 = GOTO(J4, ')')
  [S -> id ( A ) ·, {$}]
```

```text
J11 = GOTO(J5, 'R')
  [A -> E R ·, {')'}]
```

```text
J12 = GOTO(J5, ',')
  [R -> , · E R, {')'}]
  [E -> · T Q, {',', ')'}]
  [T -> · id, {'+', ',', ')'}]
  [T -> · num, {'+', ',', ')'}]
  [T -> · ( E ), {'+', ',', ')'}]
```

```text
J13 = GOTO(J6, 'Q')
  [E -> T Q ·, {',', ')'}]
```

```text
J14 = GOTO(J6, '+')
  [Q -> + · T Q, {',', ')'}]
  [T -> · id, {'+', ',', ')'}]
  [T -> · num, {'+', ',', ')'}]
  [T -> · ( E ), {'+', ',', ')'}]
```

```text
J15 = GOTO(J9, 'E')
  [T -> ( E · ), {'+', ',', ')'}]
```

```text
J16 = GOTO(J9, 'T')
  [E -> T · Q, {')'}]
  [Q -> · + T Q, {')'}]
  [Q -> ·, {')'}]
```

```text
J17 = GOTO(J9, 'id')
  [T -> id ·, {'+', ')'}]
```

```text
J18 = GOTO(J9, 'num')
  [T -> num ·, {'+', ')'}]
```

```text
J19 = GOTO(J9, '(')
  [E -> · T Q, {')'}]
  [T -> · id, {'+', ')'}]
  [T -> · num, {'+', ')'}]
  [T -> · ( E ), {'+', ')'}]
  [T -> ( · E ), {'+', ')'}]
```

```text
J20 = GOTO(J12, 'E')
  [R -> · , E R, {')'}]
  [R -> , E · R, {')'}]
  [R -> ·, {')'}]
```

```text
J21 = GOTO(J14, 'T')
  [Q -> · + T Q, {',', ')'}]
  [Q -> + T · Q, {',', ')'}]
  [Q -> ·, {',', ')'}]
```

```text
J22 = GOTO(J15, ')')
  [T -> ( E ) ·, {'+', ',', ')'}]
```

```text
J23 = GOTO(J16, 'Q')
  [E -> T Q ·, {')'}]
```

```text
J24 = GOTO(J16, '+')
  [Q -> + · T Q, {')'}]
  [T -> · id, {'+', ')'}]
  [T -> · num, {'+', ')'}]
  [T -> · ( E ), {'+', ')'}]
```

```text
J25 = GOTO(J19, 'E')
  [T -> ( E · ), {'+', ')'}]
```

```text
J26 = GOTO(J20, 'R')
  [R -> , E R ·, {')'}]
```

```text
J27 = GOTO(J21, 'Q')
  [Q -> + T Q ·, {',', ')'}]
```

```text
J28 = GOTO(J24, 'T')
  [Q -> · + T Q, {')'}]
  [Q -> + T · Q, {')'}]
  [Q -> ·, {')'}]
```

```text
J29 = GOTO(J25, ')')
  [T -> ( E ) ·, {'+', ')'}]
```

```text
J30 = GOTO(J28, 'Q')
  [Q -> + T Q ·, {')'}]
```

This gives $31$ states, $J_0$ through $J_{30}$. For example, $J_7$ and $J_{17}$ have the same LR(0) core, but only $J_7$ allows `,` as a lookahead. They remain separate states.

Shift and GOTO entries come from the transitions as before. A completed item $[B\to\alpha\cdot,a]$ gives a reduction only on its own lookahead $a$. The item $[S'\to S\cdot,\texttt{\$}]$ gives `acc` on `$`.

For example, $J_7$ reduces by $T\to\mathrm{id}$ on `+`, `,`, and `)`. State $J_{17}$ uses the same reduction on `+` and `)` only.

The notation `sj`, `rk`, `acc`, and `-` is the same as in Question 1. State numbers in these tables refer to the $J$ states.

The ACTION table is:

| State | `id` | `num` | `(` | `)` | `,` | `+` | `$` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 0 | `s2` | - | - | - | - | - | - |
| 1 | - | - | - | - | - | - | `acc` |
| 2 | - | - | `s3` | - | - | - | - |
| 3 | `s7` | `s8` | `s9` | `r3` | - | - | - |
| 4 | - | - | - | `s10` | - | - | - |
| 5 | - | - | - | `r5` | `s12` | - | - |
| 6 | - | - | - | `r8` | `r8` | `s14` | - |
| 7 | - | - | - | `r9` | `r9` | `r9` | - |
| 8 | - | - | - | `r10` | `r10` | `r10` | - |
| 9 | `s17` | `s18` | `s19` | - | - | - | - |
| 10 | - | - | - | - | - | - | `r1` |
| 11 | - | - | - | `r2` | - | - | - |
| 12 | `s7` | `s8` | `s9` | - | - | - | - |
| 13 | - | - | - | `r6` | `r6` | - | - |
| 14 | `s7` | `s8` | `s9` | - | - | - | - |
| 15 | - | - | - | `s22` | - | - | - |
| 16 | - | - | - | `r8` | - | `s24` | - |
| 17 | - | - | - | `r9` | - | `r9` | - |
| 18 | - | - | - | `r10` | - | `r10` | - |
| 19 | `s17` | `s18` | `s19` | - | - | - | - |
| 20 | - | - | - | `r5` | `s12` | - | - |
| 21 | - | - | - | `r8` | `r8` | `s14` | - |
| 22 | - | - | - | `r11` | `r11` | `r11` | - |
| 23 | - | - | - | `r6` | - | - | - |
| 24 | `s17` | `s18` | `s19` | - | - | - | - |
| 25 | - | - | - | `s29` | - | - | - |
| 26 | - | - | - | `r4` | - | - | - |
| 27 | - | - | - | `r7` | `r7` | - | - |
| 28 | - | - | - | `r8` | - | `s24` | - |
| 29 | - | - | - | `r11` | - | `r11` | - |
| 30 | - | - | - | `r7` | - | - | - |

The GOTO table is:

| State | $S$ | $A$ | $R$ | $E$ | $Q$ | $T$ |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | 1 | - | - | - | - | - |
| 1 | - | - | - | - | - | - |
| 2 | - | - | - | - | - | - |
| 3 | - | 4 | - | 5 | - | 6 |
| 4 | - | - | - | - | - | - |
| 5 | - | - | 11 | - | - | - |
| 6 | - | - | - | - | 13 | - |
| 7 | - | - | - | - | - | - |
| 8 | - | - | - | - | - | - |
| 9 | - | - | - | 15 | - | 16 |
| 10 | - | - | - | - | - | - |
| 11 | - | - | - | - | - | - |
| 12 | - | - | - | 20 | - | 6 |
| 13 | - | - | - | - | - | - |
| 14 | - | - | - | - | - | 21 |
| 15 | - | - | - | - | - | - |
| 16 | - | - | - | - | 23 | - |
| 17 | - | - | - | - | - | - |
| 18 | - | - | - | - | - | - |
| 19 | - | - | - | 25 | - | 16 |
| 20 | - | - | 26 | - | - | - |
| 21 | - | - | - | - | 27 | - |
| 22 | - | - | - | - | - | - |
| 23 | - | - | - | - | - | - |
| 24 | - | - | - | - | - | 28 |
| 25 | - | - | - | - | - | - |
| 26 | - | - | - | - | - | - |
| 27 | - | - | - | - | - | - |
| 28 | - | - | - | - | 30 | - |
| 29 | - | - | - | - | - | - |
| 30 | - | - | - | - | - | - |

### (b)

Every ACTION entry contains at most one action. There are no shift/reduce or reduce/reduce conflicts.

Therefore, the grammar is LR(1). No conflict resolution is needed.

### (c)

Use the same input:

```text
id ( id + num , id ) $
```

The stack alternates between states and grammar symbols. Its top is on the right. Each row shows the stack and remaining input before the action. For an $\varepsilon$ reduction, pop nothing and use GOTO from the current state.

| Step | Stack | Remaining input | Action |
| --- | --- | --- | --- |
| 1 | `0` | `id ( id + num , id ) $` | `s2`: shift `id` |
| 2 | `0 id 2` | `( id + num , id ) $` | `s3`: shift `(` |
| 3 | `0 id 2 ( 3` | `id + num , id ) $` | `s7`: shift `id` |
| 4 | `0 id 2 ( 3 id 7` | `+ num , id ) $` | `r9`: `T -> id` |
| 5 | `0 id 2 ( 3 T 6` | `+ num , id ) $` | `s14`: shift `+` |
| 6 | `0 id 2 ( 3 T 6 + 14` | `num , id ) $` | `s8`: shift `num` |
| 7 | `0 id 2 ( 3 T 6 + 14 num 8` | `, id ) $` | `r10`: `T -> num` |
| 8 | `0 id 2 ( 3 T 6 + 14 T 21` | `, id ) $` | `r8`: `Q -> ε` |
| 9 | `0 id 2 ( 3 T 6 + 14 T 21 Q 27` | `, id ) $` | `r7`: `Q -> + T Q` |
| 10 | `0 id 2 ( 3 T 6 Q 13` | `, id ) $` | `r6`: `E -> T Q` |
| 11 | `0 id 2 ( 3 E 5` | `, id ) $` | `s12`: shift `,` |
| 12 | `0 id 2 ( 3 E 5 , 12` | `id ) $` | `s7`: shift `id` |
| 13 | `0 id 2 ( 3 E 5 , 12 id 7` | `) $` | `r9`: `T -> id` |
| 14 | `0 id 2 ( 3 E 5 , 12 T 6` | `) $` | `r8`: `Q -> ε` |
| 15 | `0 id 2 ( 3 E 5 , 12 T 6 Q 13` | `) $` | `r6`: `E -> T Q` |
| 16 | `0 id 2 ( 3 E 5 , 12 E 20` | `) $` | `r5`: `R -> ε` |
| 17 | `0 id 2 ( 3 E 5 , 12 E 20 R 26` | `) $` | `r4`: `R -> , E R` |
| 18 | `0 id 2 ( 3 E 5 R 11` | `) $` | `r2`: `A -> E R` |
| 19 | `0 id 2 ( 3 A 4` | `) $` | `s10`: shift `)` |
| 20 | `0 id 2 ( 3 A 4 ) 10` | `$` | `r1`: `S -> id ( A )` |
| 21 | `0 S 1` | `$` | Accept |

The parser reaches state $1$ with only `$` left in the input. Therefore, the CLR parser accepts the string.
