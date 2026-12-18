#!/usr/bin/env python3
"""Validate scanner output, redact secret findings, and publish the CI security summary."""

import argparse
import json
import os
import re
import sys

SEVERITIES = ("critical", "high", "moderate", "low", "unknown")
REPORTS = {
    "secret": ("Gitleaks", "secret-scan.json", "committed files"),
    "npm": ("npm audit", "npm-audit.json", "Angular production and transitive dependencies; dev dependencies excluded"),
    "pip": ("pip-audit", "pip-audit.json", "Python Insights direct and transitive dependencies"),
    "trivy": ("Trivy", "java-dependency-audit.json", "Maven dependencies and packaged Spring Boot JAR"),
}


def empty_counts():
    return dict((severity, 0) for severity in SEVERITIES)


def severity_of(value):
    if isinstance(value, dict):
        value = value.get("severity") or value.get("type")
    if isinstance(value, list):
        value = next((item.get("type") for item in value if isinstance(item, dict)), None)
    if not isinstance(value, str):
        return "unknown"
    value = value.strip().lower()
    if value in ("critical", "high", "low", "unknown"):
        return value
    if value in ("moderate", "medium"):
        return "moderate"
    return "unknown"


def analyze_report(kind, document):
    counts = empty_counts()
    sanitized = document
    findings = 0

    if kind == "npm":
        vulnerabilities = document.get("metadata", {}).get("vulnerabilities") if isinstance(document, dict) else None
        if not isinstance(vulnerabilities, dict):
            return {"valid": False, "counts": counts, "findings": 0, "report": None}
        for key in ("critical", "high", "moderate", "low"):
            value = vulnerabilities.get(key)
            if not isinstance(value, int) or value < 0:
                return {"valid": False, "counts": counts, "findings": 0, "report": None}
            counts[key] = value
        findings = sum(counts.values())
    elif kind == "pip":
        # pip-audit >= 2.x emits {"dependencies": [...], "fixes": [...]}; very old releases emitted a bare list.
        dependencies = document.get("dependencies") if isinstance(document, dict) else document
        if not isinstance(dependencies, list):
            return {"valid": False, "counts": counts, "findings": 0, "report": None}
        for dependency in dependencies:
            if not isinstance(dependency, dict) or not isinstance(dependency.get("vulns", []), list):
                return {"valid": False, "counts": counts, "findings": 0, "report": None}
            for vulnerability in dependency.get("vulns", []):
                if not isinstance(vulnerability, dict):
                    return {"valid": False, "counts": counts, "findings": 0, "report": None}
                counts[severity_of(vulnerability)] += 1
                findings += 1
    elif kind == "trivy":
        results = document.get("Results") if isinstance(document, dict) else None
        if not isinstance(document, dict) or not isinstance(document.get("SchemaVersion"), int) or not isinstance(results, list):
            return {"valid": False, "counts": counts, "findings": 0, "report": None}
        seen = set()
        for result in results:
            if not isinstance(result, dict):
                return {"valid": False, "counts": counts, "findings": 0, "report": None}
            vulnerabilities = result.get("Vulnerabilities") or []
            if not isinstance(vulnerabilities, list):
                return {"valid": False, "counts": counts, "findings": 0, "report": None}
            for vulnerability in vulnerabilities:
                if not isinstance(vulnerability, dict):
                    return {"valid": False, "counts": counts, "findings": 0, "report": None}
                # The pom.xml and packaged-JAR scans overlap; count each CVE/package/version once.
                key = (vulnerability.get("VulnerabilityID"), vulnerability.get("PkgName"), vulnerability.get("InstalledVersion"))
                if key in seen:
                    continue
                seen.add(key)
                counts[severity_of(vulnerability.get("Severity"))] += 1
                findings += 1
    elif kind == "secret":
        if not isinstance(document, list):
            return {"valid": False, "counts": counts, "findings": 0, "report": None}
        sanitized = []
        for finding in document:
            if not isinstance(finding, dict):
                return {"valid": False, "counts": counts, "findings": 0, "report": None}
            # Never archive Gitleaks' Secret, Match, or any other matched content.
            safe = {}
            for source, target in (("File", "file"), ("file", "file"), ("StartLine", "line"),
                                   ("line", "line"), ("RuleID", "rule_id"), ("rule_id", "rule_id")):
                value = finding.get(source)
                if isinstance(value, (str, int)) and target not in safe:
                    safe[target] = value
            sanitized.append(safe)
        findings = len(sanitized)
    else:
        raise ValueError("Unsupported report kind")

    counts["unknown"] += 0
    return {"valid": True, "counts": counts, "findings": findings, "report": sanitized}


SENSITIVE_PATTERNS = (
    (re.compile(r"(?i)(authorization|proxy-authorization)\s*[:=]\s*\S+(\s+\S+)?"), r"\1: [REDACTED]"),
    (re.compile(r"(?i)((?:api[_-]?key|secret|passw(?:or)?d|token|credential)[A-Za-z_]*\s*[:=]\s*)[\"']?[^\s\"',;&]+"), r"\1[REDACTED]"),
    (re.compile(r"(?i)([a-z][a-z0-9+.-]*://)[^/\s:@]+(?::[^/\s@]*)?@"), r"\1[REDACTED]@"),
    (re.compile(r"AKIA[0-9A-Z]{16}"), "[REDACTED]"),
    (re.compile(r"gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,}|xox[baprs]-[A-Za-z0-9-]{10,}"), "[REDACTED]"),
    (re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(-----END [A-Z ]*PRIVATE KEY-----|$)"), "[REDACTED PRIVATE KEY]"),
)


def redact(text):
    for pattern, replacement in SENSITIVE_PATTERNS:
        text = pattern.sub(replacement, text)
    return text


def redact_log(source, destination, label):
    """Append a redacted, size-capped copy of a scanner stderr file for troubleshooting."""
    try:
        with open(source, "r", encoding="utf-8", errors="replace") as handle:
            text = handle.read()[-200000:]
    except OSError:
        return 0
    os.makedirs(os.path.dirname(destination) or ".", exist_ok=True)
    with open(destination, "a", encoding="utf-8") as out:
        out.write("=== {} ===\n{}\n".format(label, redact(text).rstrip()))
    return 0


def db_fresh(cache_dir):
    """Exit 0 when both Trivy databases exist and are not past their NextUpdate time."""
    import datetime
    now = datetime.datetime.now(datetime.timezone.utc)
    for name in ("db", "java-db"):
        try:
            with open(os.path.join(cache_dir, name, "metadata.json"), "r", encoding="utf-8") as handle:
                stamp = json.load(handle)["NextUpdate"]
            due = datetime.datetime.strptime(re.sub(r"\.\d+Z$", "Z", stamp), "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
        except (OSError, ValueError, KeyError, TypeError):
            return 1
        if due <= now:
            return 1
    return 0


def merge_trivy(output, inputs):
    """Combine several Trivy JSON reports; any unreadable or invalid input makes the merged report invalid."""
    merged = None
    for path in inputs:
        result = load_report(path, "trivy")
        if not result["valid"]:
            return 1
        with open(path, "r", encoding="utf-8") as handle:
            document = json.load(handle)
        if merged is None:
            merged = document
            merged["Results"] = list(document.get("Results") or [])
        else:
            merged["Results"].extend(document.get("Results") or [])
    with open(output, "w", encoding="utf-8") as handle:
        json.dump(merged, handle)
    return 0


def load_report(path, kind):
    if not path or not os.path.isfile(path):
        return analyze_report(kind, None)
    try:
        with open(path, "r", encoding="utf-8") as report_file:
            return analyze_report(kind, json.load(report_file))
    except (OSError, UnicodeError, ValueError):
        return analyze_report(kind, None)


def evaluate(statuses, db_status, analyses):
    incomplete = (
        any(status != "passed" for status in statuses.values())
        or any(not analysis["valid"] for analysis in analyses.values())
        or db_status != "available"
    )
    blocking = (
        analyses["secret"]["findings"] > 0
        or analyses["npm"]["counts"]["critical"] + analyses["npm"]["counts"]["high"] > 0
        or analyses["pip"]["findings"] > 0
        or analyses["trivy"]["counts"]["critical"] + analyses["trivy"]["counts"]["high"] > 0
    )
    return incomplete, blocking


def envelope(kind, status, version, analysis, failure_reason=None, db_status=None):
    name, _, coverage = REPORTS[kind]
    return {
        "scanner": name,
        "version": version,
        "execution_status": status,
        "failure_reason": failure_reason if failure_reason != "none" else None,
        "coverage": coverage,
        "vulnerability_counts": analysis["counts"],
        "finding_count": analysis["findings"],
        "database_status": db_status if kind == "trivy" else None,
        "report_valid": analysis["valid"],
        "report": analysis["report"],
    }


def finalize(args):
    paths = {
        "secret": args.secret_report,
        "npm": args.npm_report,
        "pip": args.pip_report,
        "trivy": args.java_report,
    }
    statuses = {
        "secret": args.secret_status,
        "npm": args.npm_status,
        "pip": args.pip_status,
        "trivy": args.java_status,
    }
    versions = {
        "secret": args.secret_version,
        "npm": args.npm_version,
        "pip": args.pip_version,
        "trivy": args.java_version,
    }
    failure_reasons = {
        "secret": args.secret_failure_reason,
        "npm": args.npm_failure_reason,
        "pip": args.pip_failure_reason,
        "trivy": args.java_failure_reason,
    }
    analyses = {kind: load_report(path, kind) for kind, path in paths.items()}
    for kind, result in analyses.items():
        if not result["valid"] and statuses[kind] == "passed":
            statuses[kind] = "invalid-report"
    incomplete, blocking = evaluate(statuses, args.java_db_status, analyses)

    lines = ["Security scanner summary"]
    for kind in ("secret", "npm", "pip", "trivy"):
        name, filename, coverage = REPORTS[kind]
        result = analyses[kind]
        status = statuses[kind]
        if kind == "secret" and status == "fallback":
            name = "Built-in secret pattern scan"
            coverage = "reduced; Gitleaks unavailable"
        line = "{} | version={} | execution={} | coverage={} | findings={}".format(
            name, versions[kind], status, coverage, result["findings"]
        )
        line += " | severity={}".format(
            ", ".join("{}:{}".format(severity, result["counts"][severity]) for severity in SEVERITIES)
        )
        if failure_reasons[kind] != "none":
            line += " | reason={}".format(failure_reasons[kind])
        if kind == "trivy":
            line += " | vulnerability database={}".format(args.java_db_status)
        lines.append(line)
        out_path = os.path.join(args.report_dir, filename)
        with open(out_path, "w", encoding="utf-8") as report_file:
            json.dump(envelope(kind, statuses[kind], versions[kind], result,
                               failure_reasons[kind], args.java_db_status if kind == "trivy" else None),
                      report_file, indent=2, sort_keys=True)
            report_file.write("\n")

    if blocking:
        lines.append("Security policy: BLOCKING FINDINGS detected.")
    if incomplete:
        lines.append("Security coverage is INCOMPLETE because one or more required scanners or reports were unavailable.")
    else:
        lines.append("Security coverage is COMPLETE; all required scanners executed and the vulnerability database was available.")
    with open(args.summary, "w", encoding="utf-8") as summary_file:
        summary_file.write("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 1 if blocking else 0


def main(argv=None):
    parser = argparse.ArgumentParser()
    subparsers = parser.add_subparsers(dest="command", required=True)
    validate_parser = subparsers.add_parser("validate")
    validate_parser.add_argument("kind", choices=("npm", "pip", "trivy", "secret"))
    validate_parser.add_argument("report")
    finalize_parser = subparsers.add_parser("finalize")
    finalize_parser.add_argument("--summary", required=True)
    finalize_parser.add_argument("--report-dir", required=True)
    for kind, prefix in (("secret", "secret"), ("npm", "npm"), ("pip", "pip"), ("java", "java")):
        finalize_parser.add_argument("--{}-report".format(prefix), required=True)
        finalize_parser.add_argument("--{}-status".format(prefix), required=True,
                                     choices=("passed", "fallback", "missing", "failed", "invalid-report"))
        finalize_parser.add_argument("--{}-version".format(prefix), required=True)
        finalize_parser.add_argument("--{}-failure-reason".format(prefix), default="none")
    finalize_parser.add_argument("--java-db-status", required=True, choices=("available", "unavailable", "invalid"))
    redact_parser = subparsers.add_parser("redact-log")
    redact_parser.add_argument("source")
    redact_parser.add_argument("destination")
    redact_parser.add_argument("label")
    fresh_parser = subparsers.add_parser("db-fresh")
    fresh_parser.add_argument("cache_dir")
    merge_parser = subparsers.add_parser("merge-trivy")
    merge_parser.add_argument("output")
    merge_parser.add_argument("inputs", nargs="+")
    args = parser.parse_args(argv)
    if args.command == "redact-log":
        return redact_log(args.source, args.destination, args.label)
    if args.command == "db-fresh":
        return db_fresh(args.cache_dir)
    if args.command == "merge-trivy":
        return merge_trivy(args.output, args.inputs)
    if args.command == "validate":
        result = load_report(args.report, args.kind)
        return 0 if result["valid"] else 1
    os.makedirs(args.report_dir, exist_ok=True)
    return finalize(args)


if __name__ == "__main__":
    sys.exit(main())
