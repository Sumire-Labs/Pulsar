# Measured completion latency

Milliseconds per edit: median of five JVM run means (minimum–maximum).

| Variant | Glowstone placement | Glowstone removal | Roof removal | Roof replacement |
|---|---:|---:|---:|---:|
| Vanilla lighting | 1.076 (1.070–1.090) | 1.609 (1.593–1.625) | Validation failed | Validation failed |
| Alfheim 1.7 | 0.135 (0.134–0.162) | 0.274 (0.265–0.281) | 9.414 (9.121–9.451) | 15.861 (15.199–16.222) |
| Pulsar SCALAR | 0.051 (0.050–0.052) | 0.054 (0.053–0.055) | 0.513 (0.509–0.519) | 0.515 (0.512–0.522) |
| Pulsar RGB | 0.114 (0.113–0.118) | 0.108 (0.106–0.112) | 0.528 (0.520–0.531) | 0.516 (0.511–0.532) |

Only the open-sky workload is used for the glowstone columns. Roof-test glowstone samples remain in the raw reports.

Vanilla and Alfheim are the 2026-12-21 runs from the [previous report](../2026-12-21/results.md). Pulsar 0.8.1 was measured on 2026-12-22 on the same machine with the same server and settings, alternating with control runs of Pulsar 0.8.0-beta ([pulsar-0.8.0-beta-control.csv](pulsar-0.8.0-beta-control.csv)). The control medians were 1–5% lower than those of 0.8.0-beta on 2026-12-21, and the 0.8.1 medians were within 3% of the control medians in every column.

See [measurement conditions](../../../README.md#benchmarks) before interpreting these values.
