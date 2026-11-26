# Stress test: after

Run 2026-11-26T19:00:09Z against http://localhost:8080; 30 s per stage after 5 s warm-up; seed 40 chargers x 7 days.

## ingest-live c=16

87,779 requests, **2926.0 req/s**, 0 errors, 2926 samples stored/s; CPU (100 % = one core): backend 186%, mysql 347%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 87779 | 2926.0 | 5.3 | 7.9 | 10.4 | 28.6 | 200:87779 |

## ingest-live c=64

95,503 requests, **3183.4 req/s**, 0 errors, 3183 samples stored/s; CPU (100 % = one core): backend 184%, mysql 354%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 95503 | 3183.4 | 19.5 | 36.1 | 49.2 | 97.0 | 200:95503 |

## ingest-backlog c=16 batch=100

33,269 requests, **1108.9 req/s**, 0 errors, 110894 samples stored/s; CPU (100 % = one core): backend 136%, mysql 471%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples x100 | 33269 | 1108.9 | 13.7 | 21.3 | 30.7 | 51.7 | 200:33269 |

## read-mix c=16

102,898 requests, **3429.5 req/s**, 0 errors; CPU (100 % = one core): backend 200%, mysql 593%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7128 | 237.6 | 1.9 | 5.4 | 8.4 | 14.2 | 200:7128 |
| GET chargers | 5216 | 173.8 | 1.6 | 4.3 | 6.8 | 11.2 | 200:5216 |
| GET energy 7d | 15332 | 511.0 | 12.5 | 17.5 | 20.9 | 38.7 | 200:15332 |
| GET history | 8143 | 271.4 | 2.3 | 6.2 | 9.2 | 61.6 | 200:8143 |
| GET latest | 30992 | 1032.9 | 3.4 | 7.7 | 10.7 | 25.8 | 200:30992 |
| GET reading | 20693 | 689.7 | 1.9 | 5.2 | 8.1 | 56.4 | 200:20693 |
| GET series 1d | 15394 | 513.1 | 3.9 | 7.6 | 10.4 | 16.0 | 200:15394 |

## read-mix c=64

106,038 requests, **3534.5 req/s**, 0 errors; CPU (100 % = one core): backend 186%, mysql 617%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7326 | 244.2 | 11.8 | 37.5 | 54.7 | 92.9 | 200:7326 |
| GET chargers | 5281 | 176.0 | 8.9 | 28.4 | 39.9 | 69.2 | 200:5281 |
| GET energy 7d | 15963 | 532.1 | 22.8 | 48.3 | 64.9 | 110.3 | 200:15963 |
| GET history | 8189 | 273.0 | 14.5 | 43.2 | 63.2 | 111.8 | 200:8189 |
| GET latest | 32005 | 1066.8 | 17.1 | 48.6 | 67.9 | 124.7 | 200:32005 |
| GET reading | 21268 | 708.9 | 11.7 | 37.0 | 52.8 | 92.9 | 200:21268 |
| GET series 1d | 16006 | 533.5 | 14.0 | 38.9 | 56.0 | 95.9 | 200:16006 |

## mixed ingest c=32 + read c=32

98,428 requests, **3280.7 req/s**, 0 errors, 1773 samples stored/s; CPU (100 % = one core): backend 195%, mysql 429%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 3222 | 107.4 | 13.9 | 44.2 | 66.8 | 111.3 | 200:3222 |
| GET chargers | 2236 | 74.5 | 12.0 | 38.0 | 57.4 | 93.7 | 200:2236 |
| GET energy 7d | 6737 | 224.6 | 22.6 | 53.6 | 73.8 | 123.7 | 200:6737 |
| GET history | 3577 | 119.2 | 17.3 | 51.6 | 72.6 | 115.5 | 200:3577 |
| GET latest | 13638 | 454.6 | 20.3 | 59.3 | 79.9 | 150.3 | 200:13638 |
| GET reading | 8955 | 298.5 | 14.4 | 45.1 | 64.3 | 126.7 | 200:8955 |
| GET series 1d | 6867 | 228.9 | 16.4 | 46.8 | 67.9 | 117.2 | 200:6867 |
| POST samples | 53196 | 1773.1 | 15.3 | 40.8 | 58.1 | 117.7 | 200:53196 |

