#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Compares benchmark results with the stored baselines and the performance targets (docs/adr/0007-benchmarks.md).

Reads the androidx.benchmark result files that `connected*AndroidTest` copies into each benchmark module's build
directory, one per device, and checks each metric's median:

- against its baseline for that device in benchmark/baselines.json: slower by more than the module's tolerance
  fails;
- against the targets in the same file (PLAN.md section 7): above a target fails on the devices that stand for a
  mid-range phone ("targetDevices"), and is reported on others;
- against the "realDeviceTargets": targets only real hardware can measure, such as janky frames, which the
  emulators' software rendering decides rather than the app (docs/adr/0009-document-canvas.md). They fail on
  real devices and are reported on emulators.

Frame timing comes as percentiles of all frames: the CPU time per frame (UI and render thread) is gated against
baselines; frame overrun (how late a frame was, negative when on time) is only checked against targets, because a
relative tolerance means nothing for a value around zero. So are the slowest redraw after an edit and the slowest field
filled in in each iteration (editRedrawnMaxMs, fieldFilledMaxMs), single worst cases too uneven for a baseline; their
averages are gated against baselines.

Drawing is judged by its typical session (TYPICAL_SESSION_METRICS): each percentile is taken in every iteration, and
their median is compared. On Android 9 every frame of about one session in 25 waits for one more refresh of the screen,
and one such session in ten would decide the P90 of all frames together. Sessions beyond the limit are still reported.

Every device with baselines must have results, every result must have a baseline, so nothing is silently skipped.

    python3 -I scripts/check-benchmarks.py                 check
    python3 -I scripts/check-benchmarks.py --update        store the current results as baselines; refuses
                                                           anything slower than the tolerance allows
    python3 -I scripts/check-benchmarks.py --update --accept-slower "REASON"
                                                           also accepts slower results, recording the reason
    python3 -I scripts/check-benchmarks.py --device NAME   check only the results of this device, for example a real
                                                           phone measured on its own (scripts/phone-benchmarks.sh):
                                                           other devices may have none, and a device with no
                                                           baselines is checked against the targets alone
    python3 -I scripts/check-benchmarks.py --update [--runs DIR...] --only REGEX
                                                           changes only the baselines whose metric key matches REGEX
                                                           and keeps every other baseline as stored
    python3 -I scripts/check-benchmarks.py --update --runs DIR...
                                                           stores the median of several saved runs instead, for the
                                                           metrics whose runs all moved the same way from their
                                                           baseline (the others keep it); each DIR holds one run's
                                                           connected_android_test_additional_output folders, one per
                                                           module: DIR/<module>/...
"""

import argparse
import datetime
import json
import re
import statistics
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BASELINES = ROOT / "benchmark" / "baselines.json"
RESULT_GLOB = "benchmark/*/build/outputs/connected_android_test_additional_output/**/*benchmarkData.json"

# Metrics that are gated. Allocation counts are reported by microbenchmarks too, but are not timing. Trace sections are
# reported with the open steps; those that measure going to a page (ADR 0014), searching (ADR 0022) and the pages drawn
# again after an edit (ADR 0048) or a field filled in (ADR 0056) are gated as well.
GATED_METRICS = {
    "timeNs", "timeToInitialDisplayMs", "timeToFullDisplayMs", "goToPageFirstMs", "searchFirstMs",
    "editRedrawnAverageMs", "editRedrawnMaxMs", "fieldFilledAverageMs", "fieldFilledMaxMs",
}

# Percentiles of sampled metrics (one sample per frame) that are read, and those only checked against targets: how late
# a frame was, and the slowest of an iteration's redraws and filled fields, all too uneven to compare with a baseline.
SAMPLED_METRICS = {"frameDurationCpuMs": ("P50", "P90"), "frameOverrunMs": ("P99",)}
TARGET_ONLY_METRICS = {"frameOverrunMs", "editRedrawnMaxMs", "fieldFilledMaxMs"}

# Benchmarks whose percentiles are the median of each iteration's own, by "class.method metric" (docs/adr/0007-benchmarks.md).
TYPICAL_SESSION_METRICS = {"InkBenchmark.drawStrokes frameDurationCpuMs"}

# The percentile of each iteration behind those medians, by (device, metric key), to report the slow ones.
SESSIONS = {}

# androidx.benchmark prefixes names with the errors it was told to ignore, such as EMULATOR_; they are not part of
# the benchmark's identity.
SUPPRESSED_ERROR_PREFIX = re.compile(r"^(?:[A-Z][A-Z0-9-]*_)+(?=[a-z])")


def metric_key(module, benchmark, metric):
    name = SUPPRESSED_ERROR_PREFIX.sub("", benchmark["name"])
    return f"{module} {benchmark['className'].rsplit('.', 1)[-1]}.{name} {metric}"


def percentile_of(values, percent):
    """The percentile as androidx.benchmark works it out: between the two nearest values, in proportion."""
    ordered = sorted(values)
    position = percent / 100 * (len(ordered) - 1)
    below = int(position)
    above = min(below + 1, len(ordered) - 1)
    return ordered[below] + (ordered[above] - ordered[below]) * (position - below)


def session_percentiles(sampled, percentile, key):
    """[percentile] (such as "P90") of the samples of each iteration."""
    runs = sampled.get("runs")
    if not runs or not all(runs):
        sys.exit(f"No samples for each iteration of {key}")
    return [percentile_of(run, int(percentile[1:])) for run in runs]


def is_target_only(key):
    return key.split(" ")[2] in TARGET_ONLY_METRICS


def is_emulator(device):
    return "(AVD)" in device


def read_results(base=ROOT, pattern=RESULT_GLOB, module_part=1):
    """{device: {metric key: median}} from every result file under [base]."""
    results = {}
    for path in sorted(base.glob(pattern)):
        module = path.relative_to(base).parts[module_part]
        device = path.parent.name
        data = json.loads(path.read_text(encoding="utf-8"))
        metrics = results.setdefault(device, {})
        for benchmark in data["benchmarks"]:
            found = {metric: values["median"] for metric, values in benchmark["metrics"].items() if metric in GATED_METRICS}
            for metric, percentiles in SAMPLED_METRICS.items():
                for percentile in percentiles:
                    sampled = benchmark.get("sampledMetrics", {}).get(metric, {})
                    if percentile not in sampled:
                        continue
                    name = f"{metric} {percentile}"
                    key = metric_key(module, benchmark, name)
                    if key.split(" ", 1)[1].rsplit(" ", 1)[0] in TYPICAL_SESSION_METRICS:
                        sessions = session_percentiles(sampled, percentile, key)
                        found[name] = statistics.median(sessions)
                        SESSIONS[device, key] = sessions
                    else:
                        found[name] = sampled[percentile]
            for metric, value in found.items():
                key = metric_key(module, benchmark, metric)
                if key in metrics:
                    sys.exit(f"Duplicate result for {key} on {device}")
                metrics[key] = value
    return results


def runs_by_metric(directories):
    """{device: {metric key: [value per saved run]}} from the runs in [directories]."""
    runs = [read_results(Path(d), "*/**/*benchmarkData.json", 0) for d in directories]
    combined = {}
    for run in runs:
        for device, metrics in run.items():
            for key, value in metrics.items():
                combined.setdefault(device, {}).setdefault(key, []).append(value)
    return combined


def consistent_changes(combined, config):
    """
    The median of each metric whose runs all lie on the same side of its stored baseline; a metric whose runs disagree
    has not reliably changed and keeps its baseline, so one quick run does not make a noisy metric's baseline too tight.
    """
    results = {}
    for device, metrics in combined.items():
        stored = config["devices"].get(device, {})
        current = results.setdefault(device, {})
        for key, values in metrics.items():
            old = stored.get(key)
            moved = old is None or all(value < old for value in values) or all(value > old for value in values)
            current[key] = statistics.median(values) if moved else old
    return results


def unit(key):
    return "ms" if re.search(r"Ms( P\d+)?$", key) else "ns"


def show(key, value):
    if unit(key) == "ns":
        return f"{value / 1e6:.2f} ms"
    return f"{value:.1f} ms"


def target_for(key, targets):
    """The tightest target whose pattern matches [key], or None."""
    matching = [limit for pattern, limit in targets.items() if re.fullmatch(pattern, key)]
    return min(matching) if matching else None


def tolerance_for(key, config):
    """The allowed slowdown for [key], by benchmark module (the first word of the key)."""
    return config["tolerance"][key.split(" ", 1)[0]]


def check(results, config, only_device=None):
    targets = config["targets"]
    problems = []
    notes = []
    for device, baselines in sorted(config["devices"].items()):
        if only_device is not None and device != only_device:
            continue
        current = results.get(device)
        if current is None:
            problems.append(f"{device}: no results; is the emulator running and did the benchmarks run?")
            continue
        for key, baseline in sorted(baselines.items()):
            if key not in current:
                problems.append(f"{device}: no result for {key}")
                continue
            value = current[key]
            tolerance = tolerance_for(key, config)
            limit = baseline * (1 + tolerance)
            slow = sum(session > limit for session in SESSIONS.get((device, key), []))
            if slow:
                notes.append(f"UNEVEN  {device}: {key}: {slow} of {len(SESSIONS[device, key])} iterations above {show(key, limit)}")
            change = (value / baseline - 1) * 100
            line = f"{device}: {key}: {show(key, value)} (baseline {show(key, baseline)}, {change:+.0f}%)"
            if value > limit:
                problems.append(f"SLOWER  {line}; allowed up to +{tolerance * 100:.0f}%")
            elif value < baseline * (1 - tolerance):
                notes.append(f"FASTER  {line}; lock it in with --update")
            else:
                notes.append(f"OK      {line}")
    for device, current in sorted(results.items()):
        if only_device is not None and device != only_device:
            continue
        known = config["devices"].get(device, {})
        for key, value in sorted(current.items()):
            if device not in config["devices"]:
                notes.append(f"NEW     {device}: {key}: {show(key, value)} (no baselines for this device)")
            elif key not in known and not is_target_only(key):
                problems.append(f"{device}: {key} has no baseline; add it with --update")
            target = target_for(key, targets)
            if target is not None and value > target:
                line = f"{device}: {key}: {show(key, value)} is above the target of {show(key, target)}"
                if device in config["targetDevices"]:
                    problems.append(f"TARGET  {line}")
                else:
                    notes.append(f"TARGET  {line} (reported only on this device)")
            real_target = target_for(key, config.get("realDeviceTargets", {}))
            if real_target is not None:
                line = f"{device}: {key}: {show(key, value)} (target at most {show(key, real_target)})"
                if is_emulator(device):
                    notes.append(f"REAL    {line}; checked on real devices only, emulator rendering decides it")
                elif value > real_target:
                    problems.append(f"TARGET  {line}")
                else:
                    notes.append(f"OK      {line}")
    return problems, notes


def update(results, config, accept_slower, only=None):
    slower = []
    results = {
        device: {key: value for key, value in current.items() if not is_target_only(key) and (only is None or re.search(only, key))}
        for device, current in results.items()
    }
    for device, current in results.items():
        stored = config["devices"].setdefault(device, {})
        for key, value in current.items():
            if key in stored and value > stored[key] * (1 + tolerance_for(key, config)):
                slower.append(f"{device}: {key}: {show(key, stored[key])} -> {show(key, value)}")
    if slower and not accept_slower:
        print("Refusing to store slower baselines (beyond the tolerance):", file=sys.stderr)
        for line in slower:
            print(f"  {line}", file=sys.stderr)
        print("Make it fast again, or pass --accept-slower REASON if the slowdown is deliberate.", file=sys.stderr)
        return 1
    if slower:
        config.setdefault("acceptedSlowdowns", []).append(
            {"date": datetime.date.today().isoformat(), "reason": accept_slower, "changes": slower}
        )
    for device, current in results.items():
        # With a filter, the other baselines stay as they are; otherwise the results replace the device's baselines.
        merged = {**config["devices"][device], **current} if only else current
        config["devices"][device] = {key: round(value, 1) for key, value in sorted(merged.items())}
    BASELINES.write_text(json.dumps(config, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Stored baselines for {len(results)} device(s) in {BASELINES.relative_to(ROOT)}.")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--update", action="store_true", help="store the current results as baselines")
    parser.add_argument("--accept-slower", metavar="REASON", help="with --update: also accept slower results")
    parser.add_argument("--runs", nargs="+", metavar="DIR", help="with --update: the median of these saved runs")
    parser.add_argument("--only", metavar="REGEX", help="with --update: change only the baselines whose metric key matches")
    parser.add_argument("--device", metavar="NAME", help="check only this device's results (as named in the result files)")
    args = parser.parse_args()
    if (args.accept_slower or args.runs or args.only) and not args.update:
        parser.error("--accept-slower, --runs and --only only make sense with --update")
    if args.device and args.update:
        parser.error("--device only checks; baselines come from the emulators")

    config = json.loads(BASELINES.read_text(encoding="utf-8"))
    results = consistent_changes(runs_by_metric(args.runs), config) if args.runs else read_results()
    if not results:
        sys.exit("No benchmark results found; run the benchmarks first (scripts/check-all.sh --device).")
    if args.update:
        return update(results, config, args.accept_slower, args.only)

    if args.device and args.device not in results:
        sys.exit(f"No benchmark results for {args.device}; found: {', '.join(sorted(results))}")
    problems, notes = check(results, config, args.device)
    for line in notes:
        print(line)
    for line in problems:
        print(f"FAIL    {line}", file=sys.stderr)
    if problems:
        print(f"{len(problems)} benchmark problem(s).", file=sys.stderr)
        return 1
    checked = {device: r for device, r in results.items() if args.device in (None, device)}
    print(f"OK      {sum(len(r) for r in checked.values())} benchmark results on {len(checked)} device(s) within baselines and targets")
    return 0


if __name__ == "__main__":
    sys.dont_write_bytecode = True
    sys.exit(main())
