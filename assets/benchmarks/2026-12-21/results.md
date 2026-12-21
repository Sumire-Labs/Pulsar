# Measured completion latency

Milliseconds per edit: median of five JVM run means (minimum–maximum).

| Variant | Glowstone placement | Glowstone removal | Roof removal | Roof replacement |
|---|---:|---:|---:|---:|
| Vanilla lighting | 1.076 (1.070–1.090) | 1.609 (1.593–1.625) | Validation failed | Validation failed |
| Alfheim 1.7 | 0.135 (0.134–0.162) | 0.274 (0.265–0.281) | 9.414 (9.121–9.451) | 15.861 (15.199–16.222) |
| Pulsar SCALAR | 0.053 (0.052–0.054) | 0.055 (0.054–0.056) | 0.526 (0.510–0.548) | 0.521 (0.514–0.545) |
| Pulsar RGB | 0.119 (0.117–0.121) | 0.112 (0.108–0.115) | 0.542 (0.524–2.084) | 0.535 (0.522–2.126) |

Only the open-sky workload is used for the glowstone columns. Roof-test glowstone samples remain in the raw reports.

Pulsar RGB run 1 averaged 2.084 and 2.126 ms in roof removal and roof replacement, 3.8 and 4.0 times the median. Its first and second halves differ by at most 2%, and at least 99.9% of the time was spent waiting for light completion. The cause has not been identified. The median is unaffected; the range includes this run.

See [measurement conditions and limitations](../../../README.md#benchmarks) before interpreting these values.
