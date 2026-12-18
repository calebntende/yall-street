import importlib.util
import json
import os
import tempfile
import unittest


MODULE_PATH = os.path.join(os.path.dirname(__file__), "..", "scripts", "security-report.py")
SPEC = importlib.util.spec_from_file_location("security_report", MODULE_PATH)
security_report = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(security_report)


def report(kind, value):
    return security_report.analyze_report(kind, value)


class SecurityReportTests(unittest.TestCase):
    def setUp(self):
        self.analyses = {
            "secret": report("secret", []),
            "npm": report("npm", {"metadata": {"vulnerabilities": {
                "critical": 0, "high": 0, "moderate": 0, "low": 0,
            }}}),
            "pip": report("pip", []),
            "trivy": report("trivy", {"SchemaVersion": 2, "Results": []}),
        }
        self.statuses = dict((kind, "passed") for kind in self.analyses)

    def test_all_scanners_available_with_no_blocking_findings_is_complete(self):
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertFalse(incomplete)
        self.assertFalse(blocking)

    def test_missing_scanner_makes_coverage_incomplete(self):
        self.statuses["pip"] = "missing"
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_scanner_execution_failure_makes_coverage_incomplete(self):
        self.statuses["npm"] = "failed"
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_builtin_secret_fallback_is_not_full_coverage(self):
        self.statuses["secret"] = "fallback"
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_unavailable_java_database_never_counts_as_complete(self):
        incomplete, blocking = security_report.evaluate(self.statuses, "unavailable", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_blocking_severity_thresholds_fail_the_gate(self):
        self.analyses["npm"] = report("npm", {"metadata": {"vulnerabilities": {
            "critical": 0, "high": 1, "moderate": 0, "low": 0,
        }}})
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertFalse(incomplete)
        self.assertTrue(blocking)

    def test_high_java_vulnerability_fails_the_gate(self):
        self.analyses["trivy"] = report("trivy", {
            "SchemaVersion": 2,
            "Results": [{"Vulnerabilities": [{"Severity": "HIGH"}]}],
        })
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertFalse(incomplete)
        self.assertTrue(blocking)

    def test_invalid_and_missing_reports_are_not_accepted(self):
        self.analyses["pip"] = report("pip", {"invalid": True})
        self.analyses["trivy"] = report("trivy", {"SchemaVersion": 2})
        with tempfile.TemporaryDirectory() as directory:
            missing = security_report.load_report(os.path.join(directory, "missing.json"), "npm")
        self.assertFalse(missing["valid"])
        self.analyses["npm"] = missing
        incomplete, blocking = security_report.evaluate(self.statuses, "available", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_restricted_network_failure_stays_incomplete_not_successful(self):
        self.statuses["trivy"] = "failed"
        incomplete, blocking = security_report.evaluate(self.statuses, "unavailable", self.analyses)
        self.assertTrue(incomplete)
        self.assertFalse(blocking)

    def test_secret_report_strips_matched_values(self):
        result = report("secret", [{"File": "src/config.py", "StartLine": 4,
                                    "RuleID": "generic-api-key", "Secret": "sensitive-value"}])
        self.assertEqual(result["findings"], 1)
        self.assertNotIn("sensitive-value", json.dumps(result["report"]))


    def test_pip_audit_dict_report_is_valid_and_counts_findings(self):
        document = {"dependencies": [{"name": "starlette", "version": "0.46.2", "vulns": [{"id": "PYSEC-1"}]},
                                     {"name": "uvicorn", "version": "0.34.0", "vulns": []}], "fixes": []}
        result = report("pip", document)
        self.assertTrue(result["valid"])
        self.assertEqual(result["findings"], 1)
        self.assertFalse(report("pip", {"fixes": []})["valid"])

    def test_redact_masks_credentials_in_scanner_logs(self):
        text = "GET https://user:hunter2@example.com/x Authorization: Bearer abc.def token=s3cr3tvalue AKIAABCDEFGHIJKLMNOP"
        cleaned = security_report.redact(text)
        for leaked in ("hunter2", "abc.def", "s3cr3tvalue", "AKIAABCDEFGHIJKLMNOP"):
            self.assertNotIn(leaked, cleaned)

    def test_trivy_counts_duplicate_findings_across_scans_once(self):
        vuln = {"VulnerabilityID": "CVE-1", "PkgName": "a:b", "InstalledVersion": "1", "Severity": "CRITICAL"}
        analysis = report("trivy", {"SchemaVersion": 2, "Results": [
            {"Target": "pom.xml", "Vulnerabilities": [vuln]},
            {"Target": "Java", "Vulnerabilities": [dict(vuln)]}]})
        self.assertEqual(analysis["findings"], 1)
        self.assertEqual(analysis["counts"]["critical"], 1)

    def test_merge_trivy_combines_results_and_rejects_invalid_input(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = []
            for index in range(2):
                path = os.path.join(tmp, "t{}.json".format(index))
                with open(path, "w") as handle:
                    json.dump({"SchemaVersion": 2, "Results": [{"Target": str(index)}]}, handle)
                paths.append(path)
            out = os.path.join(tmp, "merged.json")
            self.assertEqual(security_report.merge_trivy(out, paths), 0)
            with open(out) as handle:
                self.assertEqual(len(json.load(handle)["Results"]), 2)
            self.assertEqual(security_report.merge_trivy(out, paths + [os.path.join(tmp, "missing.json")]), 1)

if __name__ == "__main__":
    unittest.main()
