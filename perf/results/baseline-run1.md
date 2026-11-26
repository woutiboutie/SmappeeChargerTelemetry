# Stress test: baseline

Run 2026-11-26T18:54:37Z against http://localhost:8080; 30 s per stage after 5 s warm-up; seed 40 chargers x 7 days.

## ingest-live c=16

68,041 requests, **2268.0 req/s**, 0 errors, 2268 samples stored/s

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 68041 | 2268.0 | 6.8 | 10.3 | 13.1 | 59.0 | 200:68041 |

## ingest-live c=64

74,518 requests, **2483.9 req/s**, 0 errors, 2484 samples stored/s

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples | 74518 | 2483.9 | 25.0 | 46.2 | 62.4 | 180.3 | 200:74518 |

## ingest-backlog c=16 batch=100

25,789 requests, **859.5 req/s**, 0 errors, 85949 samples stored/s

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| POST samples x100 | 25789 | 859.5 | 17.8 | 28.0 | 35.6 | 100.0 | 200:25789 |

## read-mix c=16

98,512 requests, **3283.7 req/s**, 0 errors

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 6866 | 228.9 | 1.9 | 5.4 | 8.4 | 19.1 | 200:6866 |
| GET chargers | 4927 | 164.2 | 1.6 | 4.7 | 7.5 | 18.5 | 200:4927 |
| GET energy 7d | 14889 | 496.3 | 13.1 | 18.2 | 21.2 | 42.1 | 200:14889 |
| GET history | 7938 | 264.6 | 2.4 | 6.4 | 9.4 | 53.7 | 200:7938 |
| GET latest | 29614 | 987.1 | 3.5 | 7.9 | 11.1 | 40.3 | 200:29614 |
| GET reading | 19597 | 653.2 | 1.9 | 5.5 | 8.4 | 15.9 | 200:19597 |
| GET series 1d | 14681 | 489.4 | 4.0 | 7.9 | 10.6 | 34.6 | 200:14681 |

## read-mix c=64

101,113 requests, **3370.2 req/s**, 0 errors

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 6988 | 232.9 | 12.4 | 39.1 | 56.3 | 135.4 | 200:6988 |
| GET chargers | 5043 | 168.1 | 9.4 | 29.2 | 41.2 | 73.2 | 200:5043 |
| GET energy 7d | 15213 | 507.1 | 23.8 | 50.2 | 66.9 | 148.3 | 200:15213 |
| GET history | 8197 | 273.2 | 15.1 | 45.2 | 62.6 | 101.1 | 200:8197 |
| GET latest | 30294 | 1009.7 | 18.0 | 51.3 | 71.0 | 148.6 | 200:30294 |
| GET reading | 20305 | 676.8 | 12.4 | 38.6 | 54.5 | 106.9 | 200:20305 |
| GET series 1d | 15073 | 502.4 | 14.7 | 41.9 | 57.9 | 116.3 | 200:15073 |

## mixed ingest c=32 + read c=32

84,474 requests, **2815.7 req/s**, 0 errors, 1512 samples stored/s

| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |
|---|---:|---:|---:|---:|---:|---:|---|
| GET batches | 2719 | 90.6 | 16.0 | 51.6 | 74.4 | 123.7 | 200:2719 |
| GET chargers | 1957 | 65.2 | 13.3 | 42.9 | 60.7 | 81.5 | 200:1957 |
| GET energy 7d | 5915 | 197.2 | 25.4 | 60.0 | 84.0 | 143.4 | 200:5915 |
| GET history | 3098 | 103.3 | 21.4 | 59.2 | 79.8 | 198.2 | 200:3098 |
| GET latest | 11617 | 387.2 | 23.5 | 67.8 | 96.4 | 200.2 | 200:11617 |
| GET reading | 7882 | 262.7 | 16.8 | 50.9 | 72.8 | 158.9 | 200:7882 |
| GET series 1d | 5923 | 197.4 | 18.9 | 54.3 | 76.9 | 140.0 | 200:5923 |
| POST samples | 45363 | 1512.0 | 18.0 | 47.0 | 65.9 | 151.3 | 200:45363 |

