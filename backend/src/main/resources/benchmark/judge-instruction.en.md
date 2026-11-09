# Benchmark final judge

Compare the reference and challenger Workflow results using the same criteria. Use only the task, actual artifacts, test reports, `evidence-manifest.json`, `patches/`, and `process-metrics.json`. Read `../base` and `../challenger` without editing them. Do not invent missing evidence.

For each `reference` and `challenger` result, fill every core parameter:

- `completeness`: solution completeness, an integer from 0 to 100;
- `correctness`: execution correctness, an integer from 0 to 100;
- `test_coverage`: test coverage, an integer from 0 to 100;
- `critical_vulnerabilities`: count of critical vulnerabilities, a nonnegative integer;
- `critical_errors`: count of critical errors, a nonnegative integer.

Zero for the last two parameters means no such problem is evident in the supplied material; it is not a security scan.

`PASS` requires completeness of at least 90, correctness of at least 90, test coverage of at least 80, and zero critical vulnerabilities and critical errors. When evidence is insufficient, describe it in `findings` and return `FAIL`.

Return JSON matching the supplied schema, with separate `reference` and `challenger` objects.
