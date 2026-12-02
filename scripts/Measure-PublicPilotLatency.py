"""Read-only public HTTP sample. No credentials, bodies, contacts or extra resources.

Run from gymvip-backend: python scripts/Measure-PublicPilotLatency.py
The first observation and subsequent samples are separate; neither proves a cold
replica or a browser render time. Network/TLS are included. Staff queries need
their own authorized measurements, not these public measurements.
"""
import json
import math
import pathlib
import time
import urllib.error
import urllib.request

BASE = "https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io"
ROUTES = ("/api/v1/health/readiness", "/api/v1/public/gyms")


def observe(route):
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(BASE + route, timeout=60) as response:
            data = response.read(2_000_001)
            return {"http": response.status, "ms": round((time.perf_counter()-started)*1000, 2),
                    "bytes": len(data), "bounded": len(data) <= 2_000_000}
    except urllib.error.HTTPError as failure:
        return {"http": failure.code, "ms": round((time.perf_counter()-started)*1000, 2)}
    except (OSError, TimeoutError):
        return {"http": None, "ms": round((time.perf_counter()-started)*1000, 2), "failure": "NETWORK_OR_TIMEOUT"}


def percentile(values, fraction):
    return sorted(values)[max(0, math.ceil(len(values)*fraction)-1)] if values else None


def main():
    report = {"measured_at_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
              "method": "12 serial samples after one separate observation; new urllib requests; HTTP only",
              "cold_start_proven": False, "browser_render_measured": False, "routes": {}}
    for route in ROUTES:
        first = observe(route)
        samples = []
        for _ in range(12):
            samples.append(observe(route))
            time.sleep(.15)
        successful = [row["ms"] for row in samples if row["http"] == 200]
        report["routes"][route] = {"first_observation": first, "samples": samples,
                                  "successful_samples": len(successful),
                                  "p50_ms": percentile(successful,.5), "p95_ms": percentile(successful,.95)}
        print(json.dumps({"route": route, "successful_samples": len(successful),
                          "p50_ms": percentile(successful,.5), "p95_ms": percentile(successful,.95)}), flush=True)
    output = pathlib.Path("target/public-pilot-latency.json")
    output.parent.mkdir(exist_ok=True)
    output.write_text(json.dumps(report, indent=2), encoding="utf-8")
    if any(row["successful_samples"] != 12 for row in report["routes"].values()):
        raise SystemExit("HTTP sample incomplete: inspect sanitized report; no performance conclusion")


if __name__ == "__main__":
    main()
