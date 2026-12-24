"use strict";

const assert = require("node:assert/strict");
const path = require("node:path");
const ts = require("typescript");
const { groups, preamble, emitted } = require("./cases.cjs");

const paths = new Map();
const samePath = filename => path.resolve(filename).toLowerCase();
for (const group of groups) {
  for (const mode of ["valid", "faulty"]) {
    const sourceFile = path.join(__dirname, group.id + "." + mode + ".ts");
    paths.set(samePath(sourceFile), { group, mode, text: preamble + emitted(group[mode]) });
  }
}
const options = { strict: true, noEmit: true, types: [], target: ts.ScriptTarget.ES2020 };
const host = ts.createCompilerHost(options);
const originalGet = host.getSourceFile;
host.getSourceFile = (filename, target, ...rest) => {
  const fixture = paths.get(samePath(filename));
  return fixture ? ts.createSourceFile(filename, fixture.text, target, true) : originalGet(filename, target, ...rest);
};
const program = ts.createProgram([...paths.keys()], options, host);
assert.deepEqual(program.getOptionsDiagnostics().map(d => d.messageText), []);
assert.equal(program.getGlobalDiagnostics().length, 0);
for (const [name, { group, mode }] of paths) {
  const sourceFile = program.getSourceFile(name);
  assert.ok(sourceFile, name);
  const syntax = program.getSyntacticDiagnostics(sourceFile);
  if (mode === "faulty" && group.family === "syntax") {
    assert.ok(syntax.some(d => d.code === group.code), name);
    continue;
  }
  assert.equal(syntax.length, 0, name);
  const semantic = program.getSemanticDiagnostics(sourceFile);
  if (mode === "valid") assert.equal(semantic.length, 0, name);
  else assert.ok(semantic.some(d => d.code === group.code), name);
}
console.log("The standalone compiler program independently confirms final outcomes for all " + paths.size + " fixtures.");
