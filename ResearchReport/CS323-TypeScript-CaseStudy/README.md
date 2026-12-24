# CS323 TypeScript Case Study

This package reproduces the seven cases in Section 6 and Table 2 of *From Grammar to Types: How Compilers Guide Language Models Toward Compilable Code*. The report used Node.js 24.18.0 and TypeScript 5.9.3.

Run these commands from this directory.

~~~sh
npm ci
npm test --silent
~~~

The script writes seven separate TypeScript files and prints their compiler diagnostics and runtime outputs as JSON. It exits with an error if any result differs from the expected value.
