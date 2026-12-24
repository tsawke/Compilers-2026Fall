# Compilers - 2026Fall - Assignment - II

**Name:** ***

**Student ID:** ***

**Date:** Sep 29, 2026

---

## 1.

![Question 1](./assets/cs323-assignment2-q1.png)

Sol:

$$
R_1=(a\mid bc)^*ab.
$$

### (a)

Build the NFA (nondeterministic finite automaton) from the smaller parts first.

For the $a$ and $bc$ inside the star, start with:

$$
q_0\xrightarrow{a}q_1,
\qquad q_2\xrightarrow{b}q_3,
\qquad q_4\xrightarrow{c}q_5.
$$

Join $b$ and $c$ with an $\varepsilon$-transition:

$$
q_2\xrightarrow{b}q_3\xrightarrow{\varepsilon}q_4\xrightarrow{c}q_5.
$$

For $a\mid bc$, add a new start $q_6$ and a new end $q_7$:

$$
\begin{aligned}
q_6&\xrightarrow{\varepsilon}q_0,
&q_6&\xrightarrow{\varepsilon}q_2,\\
q_1&\xrightarrow{\varepsilon}q_7,
&q_5&\xrightarrow{\varepsilon}q_7.
\end{aligned}
$$

For the star, add a new start $q_8$ and a new end $q_9$:

$$
\begin{aligned}
q_8&\xrightarrow{\varepsilon}q_6,
&q_8&\xrightarrow{\varepsilon}q_9,\\
q_7&\xrightarrow{\varepsilon}q_6,
&q_7&\xrightarrow{\varepsilon}q_9.
\end{aligned}
$$

The edge $q_8\to q_9$ allows zero repetitions. The edge $q_7\to q_6$ allows another repetition.

Finally, add the last $ab$ and connect it to $q_9$:

$$
q_9\xrightarrow{\varepsilon}q_{10}
\xrightarrow{a}q_{11}
\xrightarrow{\varepsilon}q_{12}
\xrightarrow{b}q_{13}.
$$

Therefore, the NFA has start state $q_8$ and accepting state $q_{13}$. Its state diagram is:

![NFA for Question 1](./assets/cs323-assignment2-q1-nfa.png)

The incoming arrow marks the start state. A double circle marks an accepting state.

Its full transition table is:

| State | $a$ | $b$ | $c$ | $\varepsilon$ |
| --- | --- | --- | --- | --- |
| $q_0$ | $\{q_1\}$ | $\varnothing$ | $\varnothing$ | $\varnothing$ |
| $q_1$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_7\}$ |
| $q_2$ | $\varnothing$ | $\{q_3\}$ | $\varnothing$ | $\varnothing$ |
| $q_3$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_4\}$ |
| $q_4$ | $\varnothing$ | $\varnothing$ | $\{q_5\}$ | $\varnothing$ |
| $q_5$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_7\}$ |
| $q_6$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_0,q_2\}$ |
| $q_7$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_6,q_9\}$ |
| $q_8$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_6,q_9\}$ |
| $q_9$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_{10}\}$ |
| $q_{10}$ | $\{q_{11}\}$ | $\varnothing$ | $\varnothing$ | $\varnothing$ |
| $q_{11}$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\{q_{12}\}$ |
| $q_{12}$ | $\varnothing$ | $\{q_{13}\}$ | $\varnothing$ | $\varnothing$ |
| $q_{13}$ | $\varnothing$ | $\varnothing$ | $\varnothing$ | $\varnothing$ |

### (b)

$\varepsilon$: not accepted. The final $ab$ is required, so the NFA cannot reach $q_{13}$ using only $\varepsilon$-transitions.

$bcaab$: accepted. Split it as $bc\cdot a\cdot ab$. The first two blocks come from the star, and the last block is the required $ab$.

One accepting path, including all $\varepsilon$-transitions, is:

$$
\begin{aligned}
q_8&\xrightarrow{\varepsilon}q_6
\xrightarrow{\varepsilon}q_2
\xrightarrow{b}q_3
\xrightarrow{\varepsilon}q_4
\xrightarrow{c}q_5\\
&\xrightarrow{\varepsilon}q_7
\xrightarrow{\varepsilon}q_6
\xrightarrow{\varepsilon}q_0
\xrightarrow{a}q_1\\
&\xrightarrow{\varepsilon}q_7
\xrightarrow{\varepsilon}q_9
\xrightarrow{\varepsilon}q_{10}
\xrightarrow{a}q_{11}
\xrightarrow{\varepsilon}q_{12}
\xrightarrow{b}q_{13}.
\end{aligned}
$$

$bcaba$: not accepted. It ends with $a$, but every string in $L_1$ must end with $ab$.

### (c)

Each state of the DFA (deterministic finite automaton) is a set of NFA states.

Write $\operatorname{cl}(S)$ for the $\varepsilon$-closure of $S$: start from the states in $S$ and follow zero or more $\varepsilon$-transitions.

For each input symbol, take the matching transitions first. Then take the $\varepsilon$-closure again.

The start state is:

$$
A=\operatorname{cl}(\{q_8\})=\{q_0,q_2,q_6,q_8,q_9,q_{10}\}.
$$

From $A$, input $a$ reaches $q_1$ and $q_{11}$. Input $b$ reaches $q_3$. There is no transition on $c$. So we get:

$$
\begin{aligned}
B&=\operatorname{cl}(\{q_1,q_{11}\})
=\{q_0,q_1,q_2,q_6,q_7,q_9,q_{10},q_{11},q_{12}\},\\
C&=\operatorname{cl}(\{q_3\})=\{q_3,q_4\},\\
X&=\operatorname{cl}(\varnothing)=\varnothing.
\end{aligned}
$$

Next, input $b$ from $B$ reaches $q_3$ and $q_{13}$. Input $c$ from $C$ reaches $q_5$. This gives two more states:

$$
\begin{aligned}
D&=\operatorname{cl}(\{q_3,q_{13}\})=\{q_3,q_4,q_{13}\},\\
E&=\operatorname{cl}(\{q_5\})=\{q_0,q_2,q_5,q_6,q_7,q_9,q_{10}\}.
\end{aligned}
$$

Check the remaining transitions in the same way. No new subsets appear. The full DFA table is:

| State | $a$ | $b$ | $c$ |
| --- | --- | --- | --- |
| $\to A$ | $B$ | $C$ | $X$ |
| $B$ | $B$ | $D$ | $X$ |
| $C$ | $X$ | $X$ | $E$ |
| $*D$ | $X$ | $X$ | $E$ |
| $E$ | $B$ | $C$ | $X$ |
| $X$ | $X$ | $X$ | $X$ |

$\to$ marks the start state, and $*$ marks an accepting state. Only $D$ contains $q_{13}$, so $D$ is the only accepting state. $X$ is the dead state.

The DFA diagram is:

![DFA for Question 1](./assets/cs323-assignment2-q1-dfa.png)

### (d)

$\varepsilon$: not accepted. The DFA stays at $A$, which is not accepting.

$bcaab$: accepted. Its state sequence is:

$$
A\xrightarrow{b}C
\xrightarrow{c}E
\xrightarrow{a}B
\xrightarrow{a}B
\xrightarrow{b}D.
$$

The last state is $D$, so the string is accepted.

$bcaba$: not accepted. Its state sequence is:

$$
A\xrightarrow{b}C
\xrightarrow{c}E
\xrightarrow{a}B
\xrightarrow{b}D
\xrightarrow{a}X.
$$

It reaches $D$ before the input ends, but the last $a$ takes it to $X$.

---

## 2.

![Question 2](./assets/cs323-assignment2-q2.png)

Sol:

$$
R_2=(1\mid 01^*0)^*.
$$

### (a)

Use $p_0,p_1,\ldots,p_{13}$ for this NFA.

Start with the four single-symbol fragments:

$$
p_0\xrightarrow{1}p_1,
\qquad p_2\xrightarrow{0}p_3,
\qquad p_4\xrightarrow{1}p_5,
\qquad p_8\xrightarrow{0}p_9.
$$

For the inner $1^*$, add a new start $p_6$ and a new end $p_7$:

$$
\begin{aligned}
p_6&\xrightarrow{\varepsilon}p_4,
&p_6&\xrightarrow{\varepsilon}p_7,\\
p_5&\xrightarrow{\varepsilon}p_4,
&p_5&\xrightarrow{\varepsilon}p_7.
\end{aligned}
$$

Join the two $0$ fragments to this $1^*$ fragment:

$$
p_3\xrightarrow{\varepsilon}p_6,
\qquad p_7\xrightarrow{\varepsilon}p_8.
$$

Now $p_2$ to $p_9$ recognizes $01^*0$.

For $1\mid 01^*0$, add a new start $p_{10}$ and a new end $p_{11}$:

$$
\begin{aligned}
p_{10}&\xrightarrow{\varepsilon}p_0,
&p_{10}&\xrightarrow{\varepsilon}p_2,\\
p_1&\xrightarrow{\varepsilon}p_{11},
&p_9&\xrightarrow{\varepsilon}p_{11}.
\end{aligned}
$$

Finally, apply the outer star. Add a new start $p_{12}$ and a new end $p_{13}$:

$$
\begin{aligned}
p_{12}&\xrightarrow{\varepsilon}p_{10},
&p_{12}&\xrightarrow{\varepsilon}p_{13},\\
p_{11}&\xrightarrow{\varepsilon}p_{10},
&p_{11}&\xrightarrow{\varepsilon}p_{13}.
\end{aligned}
$$

Therefore, the NFA has start state $p_{12}$ and accepting state $p_{13}$. Its state diagram is:

![NFA for Question 2](./assets/cs323-assignment2-q2-nfa.png)

Its full transition table is:

| State | $0$ | $1$ | $\varepsilon$ |
| --- | --- | --- | --- |
| $p_0$ | $\varnothing$ | $\{p_1\}$ | $\varnothing$ |
| $p_1$ | $\varnothing$ | $\varnothing$ | $\{p_{11}\}$ |
| $p_2$ | $\{p_3\}$ | $\varnothing$ | $\varnothing$ |
| $p_3$ | $\varnothing$ | $\varnothing$ | $\{p_6\}$ |
| $p_4$ | $\varnothing$ | $\{p_5\}$ | $\varnothing$ |
| $p_5$ | $\varnothing$ | $\varnothing$ | $\{p_4,p_7\}$ |
| $p_6$ | $\varnothing$ | $\varnothing$ | $\{p_4,p_7\}$ |
| $p_7$ | $\varnothing$ | $\varnothing$ | $\{p_8\}$ |
| $p_8$ | $\{p_9\}$ | $\varnothing$ | $\varnothing$ |
| $p_9$ | $\varnothing$ | $\varnothing$ | $\{p_{11}\}$ |
| $p_{10}$ | $\varnothing$ | $\varnothing$ | $\{p_0,p_2\}$ |
| $p_{11}$ | $\varnothing$ | $\varnothing$ | $\{p_{10},p_{13}\}$ |
| $p_{12}$ | $\varnothing$ | $\varnothing$ | $\{p_{10},p_{13}\}$ |
| $p_{13}$ | $\varnothing$ | $\varnothing$ | $\varnothing$ |

### (b)

$\varepsilon$: accepted. The outer star allows zero blocks. One accepting path is:

$$
p_{12}\xrightarrow{\varepsilon}p_{13}.
$$

$1001$: accepted. Split it as $1\cdot00\cdot1$. The middle $00$ matches $01^*0$ with zero $1$'s.

One accepting path, including all $\varepsilon$-transitions, is:

$$
\begin{aligned}
p_{12}&\xrightarrow{\varepsilon}p_{10}
\xrightarrow{\varepsilon}p_0
\xrightarrow{1}p_1
\xrightarrow{\varepsilon}p_{11}\\
&\xrightarrow{\varepsilon}p_{10}
\xrightarrow{\varepsilon}p_2
\xrightarrow{0}p_3
\xrightarrow{\varepsilon}p_6\\
&\xrightarrow{\varepsilon}p_7
\xrightarrow{\varepsilon}p_8
\xrightarrow{0}p_9
\xrightarrow{\varepsilon}p_{11}\\
&\xrightarrow{\varepsilon}p_{10}
\xrightarrow{\varepsilon}p_0
\xrightarrow{1}p_1
\xrightarrow{\varepsilon}p_{11}
\xrightarrow{\varepsilon}p_{13}.
\end{aligned}
$$

$101$: not accepted. Every $01^*0$ block contains two $0$'s, and a $1$ block contains none. So every accepted string has an even number of $0$'s. But $101$ has only one.

### (c)

Use the same subset construction. The labels $A,B,C,D,E$ below are for this DFA only.

The start state is:

$$
A=\operatorname{cl}(\{p_{12}\})=\{p_0,p_2,p_{10},p_{12},p_{13}\}.
$$

From $A$, input $0$ reaches $p_3$, and input $1$ reaches $p_1$. Take their $\varepsilon$-closures:

$$
\begin{aligned}
B&=\operatorname{cl}(\{p_3\})=\{p_3,p_4,p_6,p_7,p_8\},\\
C&=\operatorname{cl}(\{p_1\})=\{p_0,p_1,p_2,p_{10},p_{11},p_{13}\}.
\end{aligned}
$$

From $B$, input $0$ reaches $p_9$, and input $1$ reaches $p_5$. This gives:

$$
\begin{aligned}
D&=\operatorname{cl}(\{p_9\})=\{p_0,p_2,p_9,p_{10},p_{11},p_{13}\},\\
E&=\operatorname{cl}(\{p_5\})=\{p_4,p_5,p_7,p_8\}.
\end{aligned}
$$

Check $C,D,E$ next. Their transitions lead back to these same subsets, so there are no more states.

The full DFA table is:

| State | $0$ | $1$ |
| --- | --- | --- |
| $\to *A$ | $B$ | $C$ |
| $B$ | $D$ | $E$ |
| $*C$ | $B$ | $C$ |
| $*D$ | $B$ | $C$ |
| $E$ | $D$ | $E$ |

The subsets $A,C,D$ contain $p_{13}$. Therefore, the accepting states are $A,C,D$.

The DFA diagram is:

![DFA for Question 2](./assets/cs323-assignment2-q2-dfa.png)

### (d)

$\varepsilon$: accepted. The state sequence is just $A$. It is both the start state and an accepting state.

$1001$: accepted. Its state sequence is:

$$
A\xrightarrow{1}C
\xrightarrow{0}B
\xrightarrow{0}D
\xrightarrow{1}C.
$$

The last state is $C$, which is accepting.

$101$: not accepted. Its state sequence is:

$$
A\xrightarrow{1}C
\xrightarrow{0}B
\xrightarrow{1}E.
$$

The last state is $E$, which is not accepting.
