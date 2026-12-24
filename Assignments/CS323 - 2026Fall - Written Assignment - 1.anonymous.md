# Compilers - 2026Fall - Assignment - I

**Name:** ***

**Student ID:** ***

**Date:** Sep 26, 2026

---

## 1.

![image-20260926101512347](./assets/image-20260926101512347.png)

Sol:

A string belongs to $L=L_1\cap L_2$ iff it contains exactly two $a$'s and no two adjacent $b$'s.

The two $a$'s split the string into three blocks of $b$'s:

$$
b^{i}\,a\,b^{j}\,a\,b^{k}.
$$

Since $bb$ is not allowed, each block contains at most one $b$:

$$
i,j,k\in\{0,1\}.
$$

Therefore, the length of each string is:

$$
2+i+j+k,
$$

The strings grouped by length are:

$$
\begin{aligned}
\text{length }2&:\quad aa\\
\text{length }3&:\quad aab,\ aba,\ baa\\
\text{length }4&:\quad abab,\ baab,\ baba\\
\text{length }5&:\quad babab
\end{aligned}
$$

Within each length, the strings are listed in lexicographic order.

Therefore, the first six shortest strings in $L$ are:

$$
aa,\quad aab,\quad aba,\quad baa,\quad abab,\quad baab.
$$

---

## 2.

![image-20260926101528614](./assets/image-20260926101528614.png)

Sol:

$$
\omega=abaca,\qquad |\omega|=5.
$$

### (a)

Just cut symbols off from the end one by one (including cutting nothing and cutting everything):

$$
\varepsilon,\quad a,\quad ab,\quad aba,\quad abac,\quad abaca.
$$

### (b)

Similarly, cut symbols off from the front, we get all suffixes:

$$
\varepsilon,\quad a,\quad ca,\quad aca,\quad baca,\quad abaca.
$$

A proper suffix can't be $\varepsilon$ or $\omega$ itself, so remove these two:

$$
a,\quad ca,\quad aca,\quad baca.
$$

### (c)

Take $3$ consecutive symbols, the start position can only be $1$, $2$, $3$:

$$
\begin{aligned}
\omega[1..3]&=aba\\
\omega[2..4]&=bac\\
\omega[3..5]&=aca
\end{aligned}
$$

No duplicates here, so the answer is:

$$
aba,\quad bac,\quad aca.
$$

### (d)

Label the positions first:

$$
\omega=a_1\,b_2\,a_3\,c_4\,a_5.
$$

Pick $3$ positions $i<j<k$, there are $\binom53=10$ ways in total. List all of them:

$$
\begin{aligned}
(1,2,3)&:\ aba &\qquad (1,4,5)&:\ aca\\
(1,2,4)&:\ abc &\qquad (2,3,4)&:\ bac\\
(1,2,5)&:\ aba &\qquad (2,3,5)&:\ baa\\
(1,3,4)&:\ aac &\qquad (2,4,5)&:\ bca\\
(1,3,5)&:\ aaa &\qquad (3,4,5)&:\ aca
\end{aligned}
$$

$aba$ and $aca$ show up twice, only keep one of each.

So the distinct subsequences of length $3$ are:

$$
aaa,\quad aac,\quad aba,\quad abc,\quad aca,\quad baa,\quad bac,\quad bca.
$$

---

## 3.

![image-20260926101541092](./assets/image-20260926101541092.png)

Sol:

$$
s=bcabca,\qquad R=(a\mid bc)^*.
$$

A string is in $L(R)$ iff it can be split into blocks of $a$ and $bc$ ($\varepsilon$ is also OK, zero blocks).

In other words, every $b$ must be followed by a $c$, and every $c$ must come right after a $b$.

### (a)

Prefixes of $s$:

$$
\varepsilon,\quad b,\quad bc,\quad bca,\quad bcab,\quad bcabc,\quad bcabca.
$$

Check them one by one:

$$
\begin{aligned}
\varepsilon&\in L(R) &&\text{(zero blocks)}\\
b&\notin L(R) &&\text{(no $c$ after $b$)}\\
bc&\in L(R)\\
bca&=bc\cdot a\in L(R)\\
bcab&\notin L(R) &&\text{(last $b$ has no $c$ after it)}\\
bcabc&=bc\cdot a\cdot bc\in L(R)\\
bcabca&=bc\cdot a\cdot bc\cdot a\in L(R)
\end{aligned}
$$

So the prefixes in $L(R)$ are:

$$
\varepsilon,\quad bc,\quad bca,\quad bcabc,\quad bcabca.
$$

### (b)

Note that a substring starting with $c$ or ending with $b$ can't be in $L(R)$. Go through the distinct substrings by length:

$$
\begin{aligned}
\text{length }0&:\quad \varepsilon\in L(R)\\
\text{length }1&:\quad a\in L(R);\quad b,\ c\notin L(R)\\
\text{length }2&:\quad bc\in L(R);\quad ca,\ ab\notin L(R)\\
\text{length }3&:\quad bca=bc\cdot a,\ \ abc=a\cdot bc\in L(R);\quad cab\notin L(R)\\
\text{length }4&:\quad abca=a\cdot bc\cdot a\in L(R);\quad bcab,\ cabc\notin L(R)\\
\text{length }5&:\quad bcabc=bc\cdot a\cdot bc\in L(R);\quad cabca\notin L(R)\\
\text{length }6&:\quad bcabca=bc\cdot a\cdot bc\cdot a\in L(R)
\end{aligned}
$$

So the substrings in $L(R)$ are:

$$
\varepsilon,\quad a,\quad bc,\quad abc,\quad bca,\quad abca,\quad bcabc,\quad bcabca.
$$

---

## 4.

![image-20260926101553875](./assets/image-20260926101553875.png)

Sol:

### (a)

Starts with $0$, ends with $1$, anything in the middle:

$$
0\,(0\mid1)^*\,1
$$

### (b)

$010$ appears somewhere, anything before and after it:

$$
(0\mid1)^*\,010\,(0\mid1)^*
$$

### (c)

Exactly two $1$'s, all the rest are $0$'s. The two $1$'s cut the string into three (possibly empty) runs of $0$'s:

$$
0^*\,1\,0^*\,1\,0^*
$$

---

## 5.

![image-20260926101606231](./assets/image-20260926101606231.png)

Sol:

Hour is $00$–$23$:

- first digit $0$ or $1$ → second digit can be $0$–$9$;
- first digit $2$ → second digit can only be $0$–$3$.

Minute and second are both $00$–$59$: first digit $0$–$5$, second digit $0$–$9$.

The part $\texttt{:SS}$ is optional.

So the regular definition is:

$$
\begin{aligned}
\mathit{digit}&\to 0\mid1\mid2\mid3\mid4\mid5\mid6\mid7\mid8\mid9\\
\mathit{digit}_{03}&\to 0\mid1\mid2\mid3\\
\mathit{digit}_{05}&\to 0\mid1\mid2\mid3\mid4\mid5\\
\mathit{hour}&\to (0\mid1)\ \mathit{digit}\ \mid\ 2\ \mathit{digit}_{03}\\
\mathit{minute}&\to \mathit{digit}_{05}\ \mathit{digit}\\
\mathit{second}&\to \mathit{digit}_{05}\ \mathit{digit}\\
\mathit{time}&\to \mathit{hour}\ \texttt{:}\ \mathit{minute}\ \left(\texttt{:}\ \mathit{second}\mid\varepsilon\right)
\end{aligned}
$$

($\texttt{:}$ here is just the colon character.)

---

## 6.

![image-20260926101619758](./assets/image-20260926101619758.png)

Sol:

### (a)

They are equivalent. Both are the set of strings over $\{a,b\}$ with at least one $b$:

$$
L=\{\,w\in\{a,b\}^*\mid w\text{ contains at least one }b\,\}.
$$

$L_1\subseteq L$ and $L_2\subseteq L$ is obvious, since both regexes have a $b$ that must appear.

For the other direction, take any $w\in L$.

- Split $w$ at its **first** $b$: $w=a^m\,b\,x$ with $x\in\{a,b\}^*$. Before the first $b$ there are only $a$'s, so $w$ matches $a^*b(a\mid b)^*$, i.e. $w\in L_1$.
- Split $w$ at its **last** $b$: $w=y\,b\,a^n$ with $y\in\{a,b\}^*$. After the last $b$ there are only $a$'s, so $w$ matches $(a\mid b)^*ba^*$, i.e. $w\in L_2$.

So $L\subseteq L_1$ and $L\subseteq L_2$, therefore:

$$
L_1=L=L_2.
$$

### (b)

They are not equivalent.

Strings in $L_4$ look like $(ab)^m(ba)^n$, which is obviously also made of $ab$ and $ba$ blocks, so $L_4\subseteq L_3$. But the other way fails.

Counterexample:

$$
w=baab.
$$

$w\in L_3$, since:

$$
baab=ba\cdot ab\in(ab\mid ba)^*.
$$

But $w\notin L_4$. Since $|w|=4$ we need $m+n=2$, and the only strings of length $4$ in $L_4$ are:

$$
\begin{aligned}
m=2,\ n=0&:\quad abab\\
m=1,\ n=1&:\quad abba\\
m=0,\ n=2&:\quad baba
\end{aligned}
$$

none of which is $baab$.

The reason is that in $L_4$ all the $ab$'s have to come before all the $ba$'s, but in $baab$ an $ab$ comes after a $ba$.

Therefore:

$$
baab\in L_3,\qquad baab\notin L_4,\qquad L_3\ne L_4.
$$
