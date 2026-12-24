"use strict";

const preamble = [
  'function renderId(id: string): string { return "ID-" + id; }',
  'function decorate(value: string, ending: string): string { return value + ending; }',
  'const n: number = 17;',
  'const textLabel: string = "asset";',
  'const tag: string = "edge";',
  'const flag: boolean = true;',
  'const tags: string[] = ["edge", "compiler"];',
  'const entity = { id: "asset-17", count: 17, category: "compiler" };',
  'const entries = [entity, { id: "asset-24", count: 24, category: "parser" }];',
  "",
].join("\n");

const groups = [
  {
    id: "syntax-leading-comma", family: "syntax", code: 1135,
    valid: "renderId(n.toString())", faulty: "renderId(,)",
  },
  {
    id: "syntax-trailing-operator", family: "syntax", code: 1109,
    valid: "renderId(textLabel + tag)", faulty: "renderId(textLabel + )",
  },
  {
    id: "syntax-extra-close", family: "syntax", code: 1005,
    valid: "renderId(textLabel.toLowerCase())", faulty: "renderId(textLabel.toLowerCase()))",
  },
  {
    id: "syntax-missing-comma", family: "syntax", code: 1005,
    valid: "decorate(textLabel, tag)", faulty: "decorate(textLabel tag)",
  },
  {
    id: "syntax-dangling-dot", family: "syntax", code: 1003,
    valid: "renderId(entries[0].id)", faulty: "renderId(entries[0].)",
  },
  {
    id: "syntax-missing-colon", family: "syntax", code: 1005,
    valid: "renderId(flag ? textLabel : tag)", faulty: "renderId(flag ? textLabel tag)",
  },
  {
    id: "name-bare-variable", family: "name", code: 2304,
    valid: "renderId(textLabel)", faulty: "renderId(label)",
  },
  {
    id: "name-second-argument", family: "name", code: 2304,
    valid: "decorate(tag.toUpperCase(), textLabel)", faulty: "decorate(tag.toUpperCase(), undefinedSuffix)",
  },
  {
    id: "name-receiver", family: "name", code: 2304,
    valid: "renderId(entity.id.toUpperCase())", faulty: "renderId(ghostRecord.id.toUpperCase())",
  },
  {
    id: "name-callee", family: "name", code: 2304,
    valid: "renderId(String(n))", faulty: "renderId(makeCode(n))",
  },
  {
    id: "name-indexed-receiver", family: "name", code: 2304,
    valid: "renderId(tags[0].slice(0, 2))", faulty: "renderId(missingList[0].slice(0, 2))",
  },
  {
    id: "name-conditional", family: "name", code: 2304,
    valid: "renderId(flag ? tag : textLabel)", faulty: "renderId(flag ? tag : futureKey)",
  },
  {
    id: "member-number", family: "member", code: 2339,
    valid: "renderId(n.toFixed(0))", faulty: "renderId(n.trim())",
  },
  {
    id: "member-string", family: "member", code: 2339,
    valid: "renderId(textLabel.toUpperCase())", faulty: "renderId(textLabel.fold())",
  },
  {
    id: "member-record", family: "member", code: 2339,
    valid: "renderId(entity.category)", faulty: "renderId(entity.hostname)",
  },
  {
    id: "member-indexed-record", family: "member", code: 2339,
    valid: "renderId(entries[1].id)", faulty: "renderId(entries[1].alias)",
  },
  {
    id: "member-array", family: "member", code: 2339,
    valid: 'renderId(tags.slice(-1).join(""))', faulty: "renderId(tags.readFirst())",
  },
  {
    id: "member-boolean", family: "member", code: 2339,
    valid: "renderId(String(flag.valueOf()))", faulty: "renderId(flag.join())",
  },
  {
    id: "type-bare-number", family: "type", code: 2345,
    valid: "renderId((n + 1).toString())", faulty: "renderId(n)",
  },
  {
    id: "type-second-argument", family: "type", code: 2345,
    valid: "decorate(textLabel.trim(), tag)", faulty: "decorate(textLabel.trim(), n)",
  },
  {
    id: "type-number-property", family: "type", code: 2345,
    valid: 'renderId(String(entity.count))', faulty: "renderId(entity.count)",
  },
  {
    id: "type-boolean", family: "type", code: 2345,
    valid: 'renderId(flag ? "true" : "false")', faulty: "renderId(flag)",
  },
  {
    id: "type-array", family: "type", code: 2345,
    valid: 'renderId(tags.join("-"))', faulty: "renderId(tags)",
  },
  {
    id: "type-nested-argument", family: "type", code: 2345,
    valid: "renderId(textLabel.slice(0, n))", faulty: 'renderId(textLabel.slice("0", n))',
  },
];

function emitted(expression) {
  return [
    "const out: string = " + expression + ";",
    "const summary = out.toUpperCase();",
    "export { out, summary };",
    "",
  ].join("\n");
}

module.exports = { preamble, groups, emitted };
