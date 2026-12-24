# Compilers - 2026Fall - Assignment - III

**Name:** ***

**Student ID:** ***

**Date:** Oct 27, 2026

---

## 1.

![Question 1](./assets/cs323-assignment3-q1.png)

Sol:

$$
L=\{a^m b^n c^n\mid m\ge1,\ n\ge0\}.
$$

### (a)

Use non-terminals $S,A,B$, with start symbol $S$. The productions are:

$$
\begin{aligned}
S&\to AB,\\
A&\to aA\mid a,\\
B&\to bBc\mid\varepsilon.
\end{aligned}
$$

$A$ produces $a^m$ for any $m\ge1$. Each use of $B\to bBc$ adds one $b$ at the front and one $c$ at the end. Ending with $B\to\varepsilon$ gives $b^n c^n$ for any $n\ge0$.

Therefore, $S\to AB$ produces exactly the strings in $L$.

### (b)

For the leftmost derivation, always replace the leftmost non-terminal:

$$
\begin{aligned}
S&\Rightarrow AB
\Rightarrow aAB
\Rightarrow aaB\\
&\Rightarrow aabBc
\Rightarrow aabbBcc
\Rightarrow aabbcc.
\end{aligned}
$$

For the rightmost derivation, always replace the rightmost non-terminal:

$$
\begin{aligned}
S&\Rightarrow AB
\Rightarrow AbBc
\Rightarrow AbbBcc\\
&\Rightarrow Abbcc
\Rightarrow aAbbcc
\Rightarrow aabbcc.
\end{aligned}
$$

### (c)

The parse tree is:

![Parse tree for aabbcc](./assets/cs323-assignment3-q1-tree.png)

The leaves from left to right are $a,a,b,b,\varepsilon,c,c$. Omitting $\varepsilon$ gives $aabbcc$.

---

## 2.

![Question 2](./assets/cs323-assignment3-q2.png)

Sol:

In the first tree, the `else` belongs to the inner `if`. The outer statement uses $S\to\mathrm{if}\ E\ \mathrm{then}\ S$:

![Parse tree with else attached to the inner if](./assets/cs323-assignment3-q2-inner-else.png)

In the second tree, the `else` belongs to the outer `if`. The outer statement uses $S\to\mathrm{if}\ E\ \mathrm{then}\ S\ \mathrm{else}\ S$:

![Parse tree with else attached to the outer if](./assets/cs323-assignment3-q2-outer-else.png)

Both trees give the same terminal string:

```text
if id then if id then other else other
```

Therefore, the string has two different parse trees, and the grammar is ambiguous.

---

## 3.

![Question 3](./assets/cs323-assignment3-q3.png)

Sol:

Use $S$ as the start symbol, with productions:

$$
S\to0S0\mid1S1\mid0\mid1.
$$

The base rules $S\to0$ and $S\to1$ produce a single center symbol. Each recursive rule adds the same symbol at both ends, so the string stays a palindrome.

Each step adds two symbols. Therefore, every generated string has length $1+2k$ for some $k\ge0$, which is odd and positive.

Conversely, take any odd-length binary palindrome. Its first and last symbols match. Remove them and repeat until only the center symbol remains. The grammar can rebuild the string using these same pairs.

Therefore, the grammar generates exactly all odd-length palindromes over $\{0,1\}$, with $\varepsilon$ excluded.

---

## 4.

![Question 4](./assets/cs323-assignment3-q4.png)

Sol:

The given productions are:

$$
\begin{aligned}
S&\to\mathrm{id}(A),\\
A&\to ER\mid\varepsilon,\\
R&\to\texttt{,}\ ER\mid\varepsilon,\\
E&\to TQ,\\
Q&\to\texttt{+}\ TQ\mid\varepsilon,\\
T&\to\mathrm{id}\mid\mathrm{num}\mid(E).
\end{aligned}
$$

### (a)

The non-terminals are:

$$
\{S,A,R,E,Q,T\}.
$$

The start symbol is $S$. The nullable non-terminals are $A,R,Q$, since each has an $\varepsilon$ production.

FIRST gives the possible first terminals. It also includes $\varepsilon$ when the non-terminal can derive the empty string. FOLLOW gives the terminals that can appear immediately after a non-terminal. Quotes in the table mark punctuation tokens, and `$` is the input end marker.

| Non-terminal | FIRST | FOLLOW |
| --- | --- | --- |
| $S$ | `{id}` | `{$}` |
| $A$ | `{id, num, '(', ε}` | `{')'}` |
| $R$ | `{',', ε}` | `{')'}` |
| $E$ | `{id, num, '('}` | `{',', ')'}` |
| $Q$ | `{'+', ε}` | `{',', ')'}` |
| $T$ | `{id, num, '('}` | `{'+', ',', ')'}` |

$T$ can start with `id`, `num`, or `(`. The same choices apply to $E\to TQ$ and to the nonempty alternative of $A$.

For FOLLOW, $S\to\mathrm{id}(A)$ puts `)` after $A$, and $T\to(E)$ puts `)` after $E$. FOLLOW($A$) also passes to $R$, which is at the end of $A\to ER$.

Since $R$ can start with `,` or be empty, $E$ can be followed by `,` or `)`. $Q$ is at the end of $E\to TQ$, so FOLLOW($Q$) equals FOLLOW($E$).

Finally, $Q$ can start with `+` or be empty. Thus FOLLOW($T$) contains `+` together with FOLLOW($E$).

### (b)

Each filled entry below gives the right-hand side of a production for that row's non-terminal. For example, the entry `E R` in row $A$ means $A\to ER$. A dash marks an error entry.

| Non-terminal | `id` | `num` | `(` | `)` | `,` | `+` | `$` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| $S$ | `id ( A )` | - | - | - | - | - | - |
| $A$ | `E R` | `E R` | `E R` | `ε` | - | - | - |
| $R$ | - | - | - | `ε` | `, E R` | - | - |
| $E$ | `T Q` | `T Q` | `T Q` | - | - | - | - |
| $Q$ | - | - | - | `ε` | `ε` | `+ T Q` | - |
| $T$ | `id` | `num` | `( E )` | - | - | - | - |

The alternatives of $T$ start with different terminals. For $A,R,Q$, the nonempty alternatives use different lookahead tokens from their $\varepsilon$ alternatives. Therefore, every table entry selects at most one production, and the grammar is LL(1).

Here, LL(1) means scanning left to right and building a leftmost derivation with one token of lookahead. The table has no conflicts to resolve.

### (c)

Append the input end marker:

```text
id ( id + num , id ) $
```

The stack top is on the left. Each row shows the stack and remaining input before the listed action.

| Step | Stack | Remaining input | Action |
| --- | --- | --- | --- |
| $1$ | `S $` | `id ( id + num , id ) $` | `S -> id ( A )` |
| $2$ | `id ( A ) $` | `id ( id + num , id ) $` | Match `id` |
| $3$ | `( A ) $` | `( id + num , id ) $` | Match `(` |
| $4$ | `A ) $` | `id + num , id ) $` | `A -> E R` |
| $5$ | `E R ) $` | `id + num , id ) $` | `E -> T Q` |
| $6$ | `T Q R ) $` | `id + num , id ) $` | `T -> id` |
| $7$ | `id Q R ) $` | `id + num , id ) $` | Match `id` |
| $8$ | `Q R ) $` | `+ num , id ) $` | `Q -> + T Q` |
| $9$ | `+ T Q R ) $` | `+ num , id ) $` | Match `+` |
| $10$ | `T Q R ) $` | `num , id ) $` | `T -> num` |
| $11$ | `num Q R ) $` | `num , id ) $` | Match `num` |
| $12$ | `Q R ) $` | `, id ) $` | `Q -> ε` |
| $13$ | `R ) $` | `, id ) $` | `R -> , E R` |
| $14$ | `, E R ) $` | `, id ) $` | Match `,` |
| $15$ | `E R ) $` | `id ) $` | `E -> T Q` |
| $16$ | `T Q R ) $` | `id ) $` | `T -> id` |
| $17$ | `id Q R ) $` | `id ) $` | Match `id` |
| $18$ | `Q R ) $` | `) $` | `Q -> ε` |
| $19$ | `R ) $` | `) $` | `R -> ε` |
| $20$ | `) $` | `) $` | Match `)` |
| $21$ | `$` | `$` | Accept |

Both the stack and input reach `$`. Therefore, the input string is accepted.
