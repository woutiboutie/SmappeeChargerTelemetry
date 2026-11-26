# Stress test: baseline

Run 2026-11-26T19:04:41Z against http://localhost:8080; 30 s per stage after 5 s warm-up; seed 40 chargers x 7 days.

## ingest-live c=16

69,864 requests, **2328.8 req/s**, 0 errors, 2329 samples stored/s; CPU (100 % = one core): backend 151%, mysql 452%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 69864 | 2328.8 | 6.7 | 9.7 | 12.2 | 32.0 | 200:69864 |

## ingest-live c=64

76,402 requests, **2546.7 req/s**, 0 errors, 2547 samples stored/s; CPU (100 % = one core): backend 162%, mysql 438%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 76402 | 2546.7 | 24.6 | 45.1 | 60.1 | 121.5 | 200:76402 |

## ingest-backlog c=16 batch=100

27,108 requests, **903.6 req/s**, 0 errors, 90357 samples stored/s; CPU (100 % = one core): backend 111%, mysql 570%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples x100 | 27108 | 903.6 | 17.0 | 26.6 | 34.4 | 61.5 | 200:27108 |

## read-mix c=16

107,637 requests, **3587.5 req/s**, 0 errors; CPU (100 % = one core): backend 201%, mysql 607%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7402 | 246.7 | 1.8 | 5.1 | 7.9 | 13.1 | 200:7402 |
| GET chargers | 5389 | 179.6 | 1.5 | 4.1 | 6.5 | 15.8 | 200:5389 |
| GET energy 7d | 16162 | 538.7 | 11.9 | 16.2 | 18.9 | 26.0 | 200:16162 |
| GET history | 8679 | 289.3 | 2.2 | 5.9 | 8.5 | 16.3 | 200:8679 |
| GET latest | 32402 | 1080.0 | 3.2 | 7.3 | 10.1 | 85.3 | 200:32402 |
| GET reading | 21562 | 718.7 | 1.8 | 4.9 | 7.5 | 70.2 | 200:21562 |
| GET series 1d | 16041 | 534.6 | 3.8 | 7.2 | 9.8 | 16.7 | 200:16041 |

## read-mix c=64

108,378 requests, **3612.6 req/s**, 0 errors; CPU (100 % = one core): backend 191%, mysql 633%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 7557 | 251.9 | 11.4 | 35.9 | 50.1 | 102.6 | 200:7557 |
| GET chargers | 5440 | 181.3 | 8.5 | 27.0 | 41.2 | 73.6 | 200:5440 |
| GET energy 7d | 16221 | 540.7 | 22.2 | 47.5 | 64.5 | 124.3 | 200:16221 |
| GET history | 8724 | 290.8 | 14.1 | 42.3 | 58.8 | 115.3 | 200:8724 |
| GET latest | 32177 | 1072.6 | 16.8 | 47.8 | 65.7 | 120.4 | 200:32177 |
| GET reading | 21939 | 731.3 | 11.7 | 36.3 | 51.6 | 111.0 | 200:21939 |
| GET series 1d | 16320 | 544.0 | 13.8 | 39.0 | 53.9 | 96.2 | 200:16320 |

## mixed ingest c=32 + read c=32

88,686 requests, **2955.7 req/s**, 0 errors, 1603 samples stored/s; CPU (100 % = one core): backend 179%, mysql 491%

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 2850 | 95.0 | 16.2 | 48.1 | 73.3 | 111.5 | 200:2850 |
| GET chargers | 1980 | 66.0 | 12.6 | 41.0 | 60.5 | 98.3 | 200:1980 |
| GET energy 7d | 6098 | 203.2 | 24.6 | 58.7 | 79.7 | 150.2 | 200:6098 |
| GET history | 3268 | 108.9 | 20.0 | 57.4 | 78.7 | 144.4 | 200:3268 |
| GET latest | 12148 | 404.9 | 22.9 | 65.4 | 89.2 | 165.1 | 200:12148 |
| GET reading | 8121 | 270.7 | 16.6 | 49.5 | 69.2 | 142.0 | 200:8121 |
| GET series 1d | 6121 | 204.0 | 18.0 | 51.8 | 72.3 | 134.0 | 200:6121 |
| POST samples | 48100 | 1603.1 | 16.9 | 44.2 | 62.7 | 128.0 | 200:48100 |

