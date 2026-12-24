"""Independently verify the replay from exported rows and write a readable summary."""

from collections import Counter
import csv
import json
from pathlib import Path
from statistics import median

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "results"
LABELS = {
    "every-token": "逐词法边界检查",
    "statement-end": "语句结束检查",
    "file-end": "文件结束检查",
}
FAMILIES = {"syntax": "语法", "name": "名称", "member": "成员", "type": "类型"}


def rows(filename):
    with (RESULTS / filename).open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream))


def yes(row, field):
    return row[field] == "true"


def verify():
    summary = json.loads((RESULTS / "summary.json").read_text(encoding="utf-8"))
    points, traces, timings = map(rows, ("prefix-observations.csv", "trace-summary.csv", "timing.csv"))
    assert summary["groupCount"] == 24 and summary["traces"] == 48
    assert len(traces) == 144 and len(timings) == 18
    assert Counter(row["family"] for row in traces
                   if row["policy"] == "every-token" and row["truth"] == "valid") == Counter(
        {"syntax": 6, "name": 6, "member": 6, "type": 6}
    )

    first_by_policy = {}
    eager_false_by_phase = Counter()
    for policy in summary["policies"]:
        slug = policy["policy"]
        subset = [point for point in points if point["policy"] == slug]
        assert len(subset) == summary["validAndFaultyTokenBoundaries"]
        assert sum(yes(row, "checked") for row in subset) == policy["checks"]
        for row in subset:
            scheduled = slug == "every-token" or yes(row, "final") or (
                slug == "statement-end" and yes(row, "statementEnd")
            )
            assert scheduled == yes(row, "checked")
            assert not yes(row, "rejected") or yes(row, "checked")
        valid = [row for row in subset if row["truth"] == "valid" and not yes(row, "final")]
        rejects = [row for row in valid if yes(row, "rejected")]
        assert len(valid) == policy["validPrefixCount"]
        assert sum(yes(row, "checked") for row in valid) == policy["validPrefixesChecked"]
        assert len(rejects) == policy["falseRejects"]
        if slug == "every-token":
            eager_false_by_phase.update(row["diagnosticPhase"] for row in rejects)
        assert len({row["group"] for row in rejects}) == policy["validTracesWithAnyFalseRejection"]

        first = {}
        for row in subset:
            if yes(row, "expectedDiagnosticReported"):
                assert row["truth"] == "faulty" and yes(row, "rejected")
                point = int(row["tokenIndex"])
                total = int(row["totalTokens"])
                first.setdefault(row["group"], (point, total))
        assert len(first) == policy["faultyTracesDetected"] == 24
        assert median(point for point, _ in first.values()) == policy["medianFirstTargetToken"]
        assert abs(median(100 * point / total for point, total in first.values()) -
                   policy["medianFirstTargetPercent"]) < 1e-9
        assert sum(point < total for point, total in first.values()) == policy["detectedBeforeEnd"]
        assert median(total - point for point, total in first.values()) == policy["medianTrailingTokensAtTarget"]
        first_by_policy[slug] = first

        measured = [float(row["elapsedMs"]) for row in timings if row["policy"] == slug]
        assert len(measured) == 6 and min(measured) > 0
        assert median(measured) == policy["timingMs"]["median"]

    differences = []
    for group, (eager, _) in first_by_policy["every-token"].items():
        statement, _ = first_by_policy["statement-end"][group]
        file_end, total = first_by_policy["file-end"][group]
        assert eager <= statement <= file_end == total
        differences.append(statement - eager)
    return summary, differences, eager_false_by_phase


def report(summary, differences, eager_false_by_phase):
    policies = {row["policy"]: row for row in summary["policies"]}
    eager = policies["every-token"]
    checkpoint = policies["statement-end"]
    ratio = eager["timingMs"]["median"] / checkpoint["timingMs"]["median"]
    env = summary["environment"]
    lines = [
        "# TypeScript 前缀重放",
        "",
        "24 组固定输入，每组配一个可编译程序和一个带目标错误的程序，语法、名称、成员、参数类型各 6 组。两条行为对照单独运行。重放的生成部分包含三条带显式分号的语句，目标错误均在第一条。前缀按 TypeScript 词法词元边界截取。",
        "",
        f"在 {env['os']} {env['arch']}、{env['cpu']} 上运行 Node.js {env['node']} 和 TypeScript {env['typescript']}。三组使用同一规则，先查语法，再对语法通过的前缀查静态语义。每个策略均继续重放至末尾。各自预热后，以六种顺序交错计时。耗时包含整批重放和编译检查，不包含模型推理。",
        "",
        "误拒绝分母是正确程序的所有未结束前缀。一次错误诊断算作拒绝。首次检出要求诊断阶段、编号、消息和位置与完整错误文件的目标诊断一致，且前缀已覆盖该诊断标出的源码。首检进度是每条轨迹的首检词元序号除以该文件总词元数，再取中位数。",
        "",
        "| 检查时机 | 检查了多少正确前缀 | 误拒绝占全部正确前缀 | 误拒的正确轨迹 | 提前检出的故障轨迹 | 首检中位词元 | 首检进度中位数 | 整批耗时中位数（四分位区间） |",
        "|---|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for name, p in policies.items():
        t = p["timingMs"]
        lines.append(
            f"| {LABELS[name]} | {p['validPrefixesChecked']} | "
            f"{p['falseRejects']}/{p['validPrefixCount']} ({p['falseRejectionPercent']:.1f}%) | "
            f"{p['validTracesWithAnyFalseRejection']}/24 | {p['detectedBeforeEnd']}/24 | "
            f"{p['medianFirstTargetToken']:g} | {p['medianFirstTargetPercent']:.1f}% | "
            f"{t['median']:.1f} ms ({t['p25']:.1f}–{t['p75']:.1f}) |"
        )
    lines.extend([
        "",
        "所有策略在继续重放到末尾时均复现 24 个目标诊断。文件结束策略的零误拒绝来自中途零次检查。语句结束策略的零误拒绝来自实际检查。",
        "",
        "| 错误类型 | 逐词法边界首检中位词元 | 语句结束首检中位词元 | 文件结束首检中位词元 |",
        "|---|---:|---:|---:|",
    ])
    for key, label in FAMILIES.items():
        cells = " | ".join(f"{p['byFamily'][key]['medianFirstTargetToken']:g}" for p in policies.values())
        lines.append(f"| {label} | {cells} |")
    lines.extend([
        "",
        f"按轨迹配对，语句结束较逐词法边界晚检出的中位数为 {median(differences):g} 个词元。相对于文件结束，语句结束策略的首检位置中位数后还有 {checkpoint['medianTrailingTokensAtTarget']:g} 个词元。逐词法边界检查和语句结束检查分别调用编译器 {eager['checks']}、{checkpoint['checks']} 次。逐词法边界耗时中位数是语句结束的 {ratio:.1f} 倍，并在 {eager['faultyTracesWithPrematureDiagnostic']}/24 条故障轨迹上先报出与目标不同的诊断。",
        "",
        f"24 条故障轨迹中，{differences.count(1)} 条在语句边界晚 1 个词元检出，{differences.count(2)} 条晚 2 个词元。逐词法边界的误拒绝中，{eager_false_by_phase['syntax']} 次为语法诊断，{eager_false_by_phase['semantic']} 次为静态语义诊断。独立的完整文件编译核对了 48 条轨迹的最终标签。",
        "",
        "结论限于这批三语句、显式分号的案例。只生成一条表达式时，首个语句边界可以和文件结束重合。涉及跨语句声明的完整项目需要另测。",
        "",
        "复跑顺序为 npm ci --ignore-scripts、node verify-fixtures.cjs、npm run replay、python summarize.py。cases.cjs 保存输入。results 目录包含逐前缀、逐轨迹、六轮计时和机器可读汇总。",
        "",
    ])
    (ROOT / "results.md").write_text("\n".join(lines), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    report(*verify())
    print("Verified replay counts, first detection positions, and timing medians from exported rows.")
