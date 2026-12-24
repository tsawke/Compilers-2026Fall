"use strict";

const assert = require("node:assert/strict");
const { createHash } = require("node:crypto");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { performance } = require("node:perf_hooks");
const vm = require("node:vm");
const ts = require("typescript");
const { preamble, groups, emitted } = require("./cases.cjs");

const options = Object.freeze({
  strict: true,
  noEmit: true,
  types: [],
  target: ts.ScriptTarget.ES2020,
});
const policyNames = ["every-token", "statement-end", "file-end"];
const timingOrders = [
  [0, 1, 2], [1, 2, 0], [2, 0, 1],
  [0, 2, 1], [2, 1, 0], [1, 0, 2],
];

function diagnosticChecker() {
  const fileName = path.resolve(__dirname, "virtual-fixture.ts");
  const normalized = name => path.resolve(name).toLowerCase();
  const virtualName = normalized(fileName);
  let text = "";
  let version = 0;
  const host = {
    getScriptFileNames: () => [fileName],
    getScriptVersion: name => normalized(name) === virtualName ? String(version) : "0",
    getScriptSnapshot: name => {
      const source = normalized(name) === virtualName ? text : ts.sys.readFile(name);
      return source === undefined ? undefined : ts.ScriptSnapshot.fromString(source);
    },
    getCurrentDirectory: () => __dirname,
    getCompilationSettings: () => options,
    getDefaultLibFileName: settings => ts.getDefaultLibFilePath(settings),
    fileExists: name => normalized(name) === virtualName || ts.sys.fileExists(name),
    readFile: name => normalized(name) === virtualName ? text : ts.sys.readFile(name),
    readDirectory: ts.sys.readDirectory,
    directoryExists: ts.sys.directoryExists,
    getDirectories: ts.sys.getDirectories,
    useCaseSensitiveFileNames: () => ts.sys.useCaseSensitiveFileNames,
  };
  const service = ts.createLanguageService(host);
  return {
    check(source) {
      text = source;
      version += 1;
      const errors = diagnostics => diagnostics.filter(d => d.category === ts.DiagnosticCategory.Error);
      const syntactic = errors(service.getSyntacticDiagnostics(fileName));
      if (syntactic.length > 0) return { phase: "syntax", diagnostics: syntactic };
      return { phase: "semantic", diagnostics: errors(service.getSemanticDiagnostics(fileName)) };
    },
    close: () => service.dispose(),
  };
}

function boundaries(source) {
  const scanner = ts.createScanner(ts.ScriptTarget.ES2020, true, ts.LanguageVariant.Standard, source);
  const points = [];
  let token = scanner.scan();
  while (token !== ts.SyntaxKind.EndOfFileToken) {
    points.push({
      index: points.length + 1,
      offset: scanner.getTextPos(),
      token: ts.SyntaxKind[token],
      statementEnd: token === ts.SyntaxKind.SemicolonToken,
    });
    token = scanner.scan();
  }
  assert.equal(points.filter(p => p.statementEnd).length, 3);
  points.at(-1).final = true;
  return points;
}

function diagnosticKey(phase, diagnostic) {
  return [phase, diagnostic.code, diagnostic.start, ts.flattenDiagnosticMessageText(diagnostic.messageText, "\n")];
}

function loadTraces() {
  assert.equal(groups.length, 24);
  assert.equal(new Set(groups.map(g => g.valid)).size, groups.length);
  const checker = diagnosticChecker();
  const traces = [];
  for (const group of groups) {
    for (const truth of ["valid", "faulty"]) {
      const generated = emitted(group[truth]);
      const source = preamble + generated;
      const full = checker.check(source);
      let reference = null;
      if (truth === "valid") {
        assert.equal(full.diagnostics.length, 0, group.id);
      } else {
        const phase = group.family === "syntax" ? "syntax" : "semantic";
        assert.equal(full.phase, phase, group.id);
        const target = full.diagnostics.find(d => d.code === group.code);
        assert.ok(target, group.id + " " + JSON.stringify(full.diagnostics.map(d => d.code)));
        assert.ok(target.start >= preamble.length && target.start < preamble.length + generated.indexOf("\n"));
        reference = {
          key: JSON.stringify(diagnosticKey(phase, target)),
          code: target.code,
          start: target.start - preamble.length,
          minObservedOffset: target.start - preamble.length + Math.max(1, target.length ?? 0),
        };
      }
      traces.push({ id: group.id, family: group.family, truth, generated, points: boundaries(generated), reference });
    }
  }
  const controls = [
    { expression: 'renderId("0")', expected: "ID-0", matchesTask: false },
    { expression: "renderId(n.toString())", expected: "ID-17", matchesTask: true },
  ];
  for (const control of controls) {
    // Run only the two committed, hand-written behavioral controls.
    // All other fixtures are checked statically.
    const source = preamble + "const out: string = " + control.expression + ";\n";
    assert.equal(checker.check(source).diagnostics.length, 0);
    const compiled = ts.transpileModule(source, { compilerOptions: options }).outputText;
    control.output = vm.runInNewContext(compiled + "\nout", {}, { timeout: 100 });
    assert.equal(control.output, control.expected);
    assert.equal(control.output === "ID-17", control.matchesTask);
  }
  checker.close();
  return { traces, controls };
}

function shouldCheck(policy, point) {
  return policy === "every-token" || (policy === "statement-end" && point.statementEnd) || point.final === true;
}

function runReplay(policy, checker, traces, observe) {
  let checks = 0;
  for (const trace of traces) {
    for (const point of trace.points) {
      if (!shouldCheck(policy, point)) {
        if (observe) observe(trace, point, null);
        continue;
      }
      const result = checker.check(preamble + trace.generated.slice(0, point.offset));
      checks += 1;
      if (observe) observe(trace, point, result);
    }
  }
  return checks;
}

function matchesReference(trace, point, result) {
  return trace.reference !== null &&
    point.offset >= trace.reference.minObservedOffset &&
    result.diagnostics.some(d => JSON.stringify(diagnosticKey(result.phase, d)) === trace.reference.key);
}

function quantile(values, fraction) {
  assert.ok(values.length > 0);
  const sorted = [...values].sort((a, b) => a - b);
  const index = fraction * (sorted.length - 1);
  const lower = Math.floor(index);
  return sorted[lower] + (index - lower) * (sorted[Math.ceil(index)] - sorted[lower]);
}

function writeCsv(filename, rows) {
  const columns = Object.keys(rows[0]);
  const line = values => values.map(v => '"' + String(v ?? "").replaceAll('"', '""') + '"').join(",");
  const csv = [line(columns), ...rows.map(row => line(columns.map(k => row[k])))].join("\n") + "\n";
  fs.writeFileSync(filename, csv);
}

function measure() {
  assert.equal(ts.version, "5.9.3");
  const { traces, controls } = loadTraces();
  const checkers = policyNames.map(() => diagnosticChecker());
  const timings = [];
  const expectedCounts = checkers.map((checker, index) => runReplay(policyNames[index], checker, traces));
  console.log("Validated 24 pairs and two behavioral controls. Starting six timed replays.");

  try {
    for (const [round, order] of timingOrders.entries()) {
      for (const orderIndex of order) {
        const started = performance.now();
        const checks = runReplay(policyNames[orderIndex], checkers[orderIndex], traces);
        const elapsedMs = performance.now() - started;
        assert.equal(checks, expectedCounts[orderIndex]);
        timings.push({ round: round + 1, policy: policyNames[orderIndex], checks, elapsedMs });
      }
      console.log("Finished timing round " + (round + 1) + "/" + timingOrders.length);
    }

    const observations = [], traceRows = [], summaries = [];
    for (const [index, policy] of policyNames.entries()) {
      const records = new Map();
      for (const trace of traces) {
        records.set(trace, { checked: 0, falseRejects: 0, firstAny: null, firstTarget: null });
      }
      const checks = runReplay(policy, checkers[index], traces, (trace, point, result) => {
        const record = records.get(trace);
        const rejected = !!result?.diagnostics.length;
        const target = rejected && matchesReference(trace, point, result);
        if (result) record.checked += 1;
        if (rejected && trace.truth === "valid") {
          assert.ok(!point.final, "Unexpected error on a completed valid fixture.");
          record.falseRejects += 1;
        }
        if (rejected && record.firstAny === null) record.firstAny = point.index;
        if (target && record.firstTarget === null) record.firstTarget = point.index;
        observations.push({
          policy, group: trace.id, family: trace.family, truth: trace.truth,
          tokenIndex: point.index, totalTokens: trace.points.length, endOffset: point.offset,
          boundaryKind: point.token, statementEnd: point.statementEnd, final: !!point.final,
          checked: !!result, rejected, expectedDiagnosticReported: target,
          diagnosticPhase: result?.phase ?? "",
          diagnosticCodes: result?.diagnostics.map(d => d.code).join("|") ?? "",
        });
      });
      assert.equal(checks, expectedCounts[index]);

      const strata = [];
      for (const [trace, record] of records) {
        const fraction = record.firstTarget === null ? null : record.firstTarget / trace.points.length;
        const row = {
          policy, group: trace.id, family: trace.family, truth: trace.truth,
          totalTokens: trace.points.length, checks: record.checked, falseRejects: record.falseRejects,
          referenceCode: trace.reference?.code ?? null, referenceOffset: trace.reference?.start ?? null,
          firstAnyDiagnosticToken: record.firstAny, firstTargetToken: record.firstTarget,
          firstTargetPercent: fraction === null ? null : 100 * fraction,
          trailingTokensAtFirstTarget: record.firstTarget === null ? null : trace.points.length - record.firstTarget,
          prematureDiagnostic: trace.truth === "faulty" && record.firstAny !== null &&
            (record.firstTarget === null || record.firstAny < record.firstTarget),
        };
        traceRows.push(row);
        strata.push(row);
      }
      const collectRows = truth => strata.filter(r => r.truth === truth);
      const valid = collectRows("valid");
      const faulty = collectRows("faulty");
      const validPrefixCount = valid.reduce((sum, row) => sum + row.totalTokens - 1, 0);
      const validPrefixesChecked = valid.reduce((sum, row) => sum + row.checks - 1, 0);
      const falseRejects = valid.reduce((sum, row) => sum + row.falseRejects, 0);
      const detected = faulty.filter(row => row.firstTargetToken !== null);
      assert.equal(detected.length, faulty.length);
      const ms = timings.filter(t => t.policy === policy).map(t => t.elapsedMs);
      const median = (rows, field) => quantile(rows.map(r => r[field]), 0.5);
      const byFamily = {};
      for (const family of ["syntax", "name", "member", "type"]) {
        const errors = detected.filter(row => row.family === family);
        byFamily[family] = {
          detected: errors.length,
          medianFirstTargetToken: median(errors, "firstTargetToken"),
          medianFirstTargetPercent: median(errors, "firstTargetPercent"),
        };
      }
      summaries.push({
        policy, checks,
        validPrefixCount, validPrefixesChecked, falseRejects,
        falseRejectionPercent: 100 * falseRejects / validPrefixCount,
        rejectionPercentAmongChecked: validPrefixesChecked === 0 ? null : 100 * falseRejects / validPrefixesChecked,
        validTracesWithAnyFalseRejection: valid.filter(row => row.falseRejects > 0).length,
        faultyTracesDetected: detected.length,
        faultyTracesWithPrematureDiagnostic: faulty.filter(row => row.prematureDiagnostic).length,
        detectedBeforeEnd: detected.filter(row => row.firstTargetToken < row.totalTokens).length,
        medianFirstTargetToken: median(detected, "firstTargetToken"),
        medianFirstTargetPercent: median(detected, "firstTargetPercent"),
        medianTrailingTokensAtTarget: median(detected, "trailingTokensAtFirstTarget"),
        timingMs: { median: quantile(ms, 0.5), p25: quantile(ms, 0.25), p75: quantile(ms, 0.75) },
        byFamily,
      });
    }

    const output = path.join(__dirname, "results");
    fs.mkdirSync(output, { recursive: true });
    writeCsv(path.join(output, "prefix-observations.csv"), observations);
    writeCsv(path.join(output, "trace-summary.csv"), traceRows);
    writeCsv(path.join(output, "timing.csv"), timings);
    const summary = {
      environment: {
        node: process.version, typescript: ts.version, os: os.platform(), arch: os.arch(),
        cpu: os.cpus()[0]?.model, options: "--strict --noEmit --target es2020; types: []",
        fixtureSha256: createHash("sha256").update(fs.readFileSync(path.join(__dirname, "cases.cjs"))).digest("hex"),
      },
      groupCount: groups.length, traces: traces.length, timedRounds: timingOrders.length,
      validAndFaultyTokenBoundaries: traces.reduce((sum, trace) => sum + trace.points.length, 0),
      controls, policies: summaries,
    };
    fs.writeFileSync(path.join(output, "summary.json"), JSON.stringify(summary, null, 2) + "\n");
    console.log(JSON.stringify(summary, null, 2));
  } finally {
    checkers.forEach(checker => checker.close());
  }
}

measure();
