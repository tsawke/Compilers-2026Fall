const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require('typescript');

const definitions = [
  'function renderId(id: string): string {',
  '  return "ID-" + id;',
  '}',
  'const n: number = 17;',
].join('\n');

const cases = [
  ['unfinished', 'renderId(n', 1005, null],
  ['missing-argument-expression', 'renderId(,)', 1135, null],
  ['unresolved-name', 'renderId(label);', 2304, null],
  ['missing-member', 'renderId(n.trim());', 2339, null],
  ['type-mismatch', 'renderId(n);', 2345, null],
  ['wrong-value', 'renderId("0");', null, 'ID-0'],
  ['intended-value', 'renderId(n.toString());', null, 'ID-17'],
];
const rows = [];
for (const [name, continuation, expectedDiagnostic, expectedOutput] of cases) {
  const file = path.join(__dirname, `${name}.ts`);
  const sourceText = `${definitions}\nconst out = ${continuation}\n`;
  fs.writeFileSync(file, sourceText);
  const options = {
    strict: true,
    noEmit: true,
    types: [],
    target: ts.ScriptTarget.ES2020,
  };
  const program = ts.createProgram([file], options);
  const source = program.getSourceFile(file);
  const syntax = program.getSyntacticDiagnostics(source);
  const type = syntax.length ? null : program.getSemanticDiagnostics(source);
  const diagnostic = syntax[0]?.code ?? type?.[0]?.code ?? null;
  let observedOutput = null;
  if (diagnostic === null) {
    const executable = ts.transpileModule(sourceText, {
      compilerOptions: { target: ts.ScriptTarget.ES2020 },
    }).outputText;
    observedOutput = vm.runInNewContext(executable + '\nout', {}, { timeout: 100 });
  }
  if (diagnostic !== expectedDiagnostic || observedOutput !== expectedOutput) {
    throw new Error(JSON.stringify({ name, diagnostic, observedOutput }));
  }
  rows.push({ name, syntax: syntax.map((d) => d.code), semantic: type?.map((d) => d.code) ?? null, observedOutput, matchesRequirement: observedOutput === null ? null : observedOutput === 'ID-17' });
}
console.log(JSON.stringify({ typescript: ts.version, node: process.version, compilerOptions: '--strict --noEmit --target es2020', rows }, null, 2));
