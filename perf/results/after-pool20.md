# Stress test: after-pool20

Run 2026-11-26T19:09:00Z against http://localhost:8080; 30 s per stage after 5 s warm-up; seed 40 chargers x 7 days.

## ingest-live c=16

107,442 requests, **3581.2 req/s**, 0 errors, 3581 samples stored/s; CPU (100 % = one core): backend 198%, mysql 373%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 107442 | 3581.2 | 4.3 | 6.5 | 8.6 | 20.3 | 200:107442 |

## ingest-live c=64

124,458 requests, **4148.6 req/s**, 0 errors, 4149 samples stored/s; CPU (100 % = one core): backend 224%, mysql 395%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 124458 | 4148.6 | 15.0 | 26.6 | 34.7 | 65.0 | 200:124458 |

## ingest-backlog c=16 batch=100

34,046 requests, **1134.8 req/s**, 0 errors, 113477 samples stored/s; CPU (100 % = one core): backend 133%, mysql 506%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples x100 | 34046 | 1134.8 | 13.6 | 21.1 | 29.3 | 51.6 | 200:34046 |

## read-mix c=16

107,437 requests, **3580.9 req/s**, 0 errors; CPU (100 % = one core): backend 183%, mysql 631%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7350 | 245.0 | 1.5 | 3.8 | 5.6 | 13.4 | 200:7350 |
| GET chargers | 5444 | 181.5 | 1.3 | 3.4 | 5.1 | 15.2 | 200:5444 |
| GET energy 7d | 16115 | 537.1 | 13.9 | 21.5 | 25.0 | 51.2 | 200:16115 |
| GET history | 8611 | 287.0 | 1.7 | 4.2 | 6.1 | 10.5 | 200:8611 |
| GET latest | 32295 | 1076.4 | 2.9 | 5.9 | 7.9 | 25.4 | 200:32295 |
| GET reading | 21534 | 717.7 | 1.5 | 3.8 | 5.6 | 15.0 | 200:21534 |
| GET series 1d | 16088 | 536.2 | 3.9 | 7.0 | 9.1 | 20.5 | 200:16088 |

## read-mix c=64

111,112 requests, **3703.1 req/s**, 0 errors; CPU (100 % = one core): backend 185%, mysql 668%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7880 | 262.6 | 9.5 | 28.2 | 39.8 | 72.0 | 200:7880 |
| GET chargers | 5523 | 184.1 | 7.1 | 22.1 | 31.9 | 52.2 | 200:5523 |
| GET energy 7d | 16615 | 553.7 | 32.7 | 54.4 | 66.5 | 112.2 | 200:16615 |
| GET history | 8911 | 297.0 | 11.9 | 32.9 | 47.9 | 97.5 | 200:8911 |
| GET latest | 33365 | 1112.0 | 15.2 | 38.8 | 52.7 | 91.1 | 200:33365 |
| GET reading | 22353 | 745.0 | 9.7 | 28.6 | 40.8 | 80.5 | 200:22353 |
| GET series 1d | 16465 | 548.7 | 13.2 | 32.2 | 43.6 | 73.8 | 200:16465 |

## mixed ingest c=32 + read c=32

128,685 requests, **4289.2 req/s**, 0 errors, 2220 samples stored/s; CPU (100 % = one core): backend 233%, mysql 478%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 4373 | 145.8 | 9.8 | 28.4 | 40.5 | 67.5 | 200:4373 |
| GET chargers | 3056 | 101.9 | 7.6 | 21.5 | 31.6 | 52.8 | 200:3056 |
| GET energy 7d | 9274 | 309.1 | 22.1 | 41.9 | 53.9 | 93.9 | 200:9274 |
| GET history | 4927 | 164.2 | 12.2 | 33.4 | 46.1 | 77.3 | 200:4927 |
| GET latest | 18618 | 620.6 | 14.9 | 38.8 | 53.9 | 100.0 | 200:18618 |
| GET reading | 12505 | 416.8 | 9.7 | 28.3 | 39.6 | 76.9 | 200:12505 |
| GET series 1d | 9333 | 311.1 | 12.3 | 30.8 | 42.3 | 84.6 | 200:9333 |
| POST samples | 66599 | 2219.8 | 13.1 | 28.5 | 38.7 | 114.2 | 200:66599 |

