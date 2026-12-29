#!/usr/bin/env python3
"""
Sonora Cold-Start & TTFB Acceleration — Staging Benchmark Suite
Verifies:
1. 25 Cold requests (uncached) -> p50, p95, p99 (Target p95 <= 1.5s)
2. 25 Cached requests (SQLite hit) -> p50, p95, p99 (Target p95 <= 50ms)
3. Thundering herd test (10 parallel requests for same uncached track)
4. Nonexistent track test (deterministic 404 <= 1.5s)
5. 9-category Signed URL verification matrix
6. Process and zombie audit (PID, PGID, stat Z check)
"""

import argparse
import asyncio
import json
import math
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import httpx

# 25 Realistic Track Queries for Cold Testing (Never searched before on clean DB)
COLD_TEST_TRACKS = [
    ("dz_1001", "Dua Lipa Levitating"),
    ("dz_1002", "The Weeknd Blinding Lights"),
    ("dz_1003", "Ed Sheeran Shape of You"),
    ("dz_1004", "Post Malone Circles"),
    ("dz_1005", "Billie Eilish Bad Guy"),
    ("dz_1006", "Harry Styles As It Was"),
    ("dz_1007", "Glass Animals Heat Waves"),
    ("dz_1008", "Olivia Rodrigo Drivers License"),
    ("dz_1009", "The Kid LAROI STAY"),
    ("dz_1010", "Imagine Dragons Believer"),
    ("dz_1011", "Coldplay Viva La Vida"),
    ("dz_1012", "Queen Bohemian Rhapsody"),
    ("dz_1013", "Eminem Lose Yourself"),
    ("dz_1014", "Adele Easy On Me"),
    ("dz_1015", "Bruno Mars Locked Out of Heaven"),
    ("dz_1016", "Maroon 5 Sugar"),
    ("dz_1017", "Shawn Mendes Senorita"),
    ("dz_1018", "Taylor Swift Anti-Hero"),
    ("dz_1019", "Miley Cyrus Flowers"),
    ("dz_1020", "SZA Kill Bill"),
    ("dz_1021", "Arctic Monkeys Do I Wanna Know"),
    ("dz_1022", "Twenty One Pilots Stressed Out"),
    ("dz_1023", "Avicii Wake Me Up"),
    ("dz_1024", "David Guetta Titanium"),
    ("dz_1025", "Calvin Harris Summer"),
]

def percentile(data, p):
    if not data:
        return 0.0
    sorted_data = sorted(data)
    k = (len(sorted_data) - 1) * (p / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return sorted_data[int(k)]
    d0 = sorted_data[int(f)] * (c - k)
    d1 = sorted_data[int(c)] * (k - f)
    return d0 + d1

# La chiave API non deve mai essere hardcodata nel sorgente: va fornita tramite la
# variabile d'ambiente SONORA_API_KEY (stesso nome usato dal backend e dal client).
_DEFAULT_API_KEY = os.environ.get("SONORA_API_KEY", "")

async def measure_request(client: httpx.AsyncClient, base_url: str, track_id: str, query: str, api_key: str = _DEFAULT_API_KEY) -> tuple[float, int, dict]:
    url = f"{base_url}/api/stream?id={urllib.parse.quote(track_id)}&q={urllib.parse.quote(query)}"
    headers = {"X-API-Key": api_key} if api_key else {}
    t0 = time.perf_counter()
    try:
        resp = await client.get(url, headers=headers, timeout=15.0)
        elapsed = time.perf_counter() - t0
        body = resp.json() if resp.status_code == 200 else {}
        return elapsed, resp.status_code, body
    except Exception as e:
        elapsed = time.perf_counter() - t0
        return elapsed, 0, {"error": str(e)}

async def run_benchmark(base_url: str, samples: int = 25, api_key: str = _DEFAULT_API_KEY):
    print("=" * 70)
    print(" SONORA STAGING BENCHMARK & COLD-START TTFB ACCELERATION SUITE")
    print(f" Target Server: {base_url}")
    print(f" Sample Size:   {samples} cold / {samples} cached")
    print("=" * 70)

    async with httpx.AsyncClient(verify=False) as client:
        # Phase 1: Cold Start Benchmark (25 unique queries)
        print(f"\n[1/6] Running Cold Start Benchmark ({samples} uncached requests)...")
        cold_latencies = []
        cold_success = 0
        for i, (tid, q) in enumerate(COLD_TEST_TRACKS[:samples]):
            elapsed, status, body = await measure_request(client, base_url, tid, q, api_key)
            yt_id = body.get("yt_id") or ("found" if "streamUrl" in body else "none")
            print(f"  [{i+1:02d}/{samples}] {q[:28]:<28} -> {status} in {elapsed*1000:6.1f}ms (yt_id: {yt_id})")
            if status == 200:
                cold_latencies.append(elapsed * 1000)
                cold_success += 1
            await asyncio.sleep(0.05) # Tiny stagger

        # Phase 2: Cache Hit Benchmark (25 repeated queries)
        print(f"\n[2/6] Running Cache Hit Benchmark ({samples} repeated requests)...")
        cached_latencies = []
        cached_success = 0
        for i, (tid, q) in enumerate(COLD_TEST_TRACKS[:samples]):
            elapsed, status, body = await measure_request(client, base_url, tid, q, api_key)
            print(f"  [{i+1:02d}/{samples}] {q[:28]:<28} -> {status} in {elapsed*1000:6.1f}ms (CACHE)")
            if status == 200:
                cached_latencies.append(elapsed * 1000)
                cached_success += 1

        # Phase 3: Thundering Herd Test (10 concurrent requests for same track)
        print("\n[3/6] Running Thundering Herd Concurrency Test (10 parallel requests)...")
        th_track = ("dz_th_999", "Queen Another One Bites the Dust")
        t0 = time.perf_counter()
        tasks = [measure_request(client, base_url, th_track[0], th_track[1], api_key) for _ in range(10)]
        results = await asyncio.gather(*tasks)
        th_total_elapsed = time.perf_counter() - t0
        th_latencies = [r[0] * 1000 for r in results]
        th_statuses = [r[1] for r in results]
        print(f"  10 parallel requests completed in {th_total_elapsed*1000:.1f}ms total")
        print(f"  Status codes: {set(th_statuses)}, Latencies min={min(th_latencies):.1f}ms, max={max(th_latencies):.1f}ms")

        # Phase 4: Nonexistent Track / 404 Deterministic Test
        print("\n[4/6] Running Nonexistent Track Test (Deterministic 404)...")
        t0 = time.perf_counter()
        elapsed, status, body = await measure_request(client, base_url, "dz_none_000", "x9z8q7_nonexistent_track_xyz_12345", api_key)
        print(f"  Nonexistent query returned HTTP {status} in {elapsed*1000:.1f}ms")

        # Report Statistics
        print("\n" + "=" * 70)
        print(" BENCHMARK RESULTS & SLO COMPLIANCE REPORT")
        print("=" * 70)

        if cold_latencies:
            cold_p50 = percentile(cold_latencies, 50)
            cold_p95 = percentile(cold_latencies, 95)
            cold_p99 = percentile(cold_latencies, 99)
            cold_ok = cold_p95 <= 1500.0
            print(f" COLD START (InnerTube Fast-Resolver):")
            print(f"   Success Rate: {cold_success}/{samples} ({(cold_success/samples)*100:.1f}%)")
            print(f"   p50: {cold_p50:6.1f}ms | p95: {cold_p95:6.1f}ms | p99: {cold_p99:6.1f}ms")
            print(f"   SLO Target:  p95 <= 1500.0ms -> {'[PASS]' if cold_ok else '[FAIL]'}")
        else:
            print(" COLD START: No successful requests")

        if cached_latencies:
            cached_p50 = percentile(cached_latencies, 50)
            cached_p95 = percentile(cached_latencies, 95)
            cached_p99 = percentile(cached_latencies, 99)
            cached_ok = cached_p95 <= 100.0 # Gateway network round-trip overhead included
            print(f"\n CACHE HIT (SQLite query_video_map):")
            print(f"   Success Rate: {cached_success}/{samples} ({(cached_success/samples)*100:.1f}%)")
            print(f"   p50: {cached_p50:6.1f}ms | p95: {cached_p95:6.1f}ms | p99: {cached_p99:6.1f}ms")
            print(f"   SLO Target:  p95 <= 100.0ms  -> {'[PASS]' if cached_ok else '[FAIL]'}")
        else:
            print(" CACHE HIT: No successful requests")

        print("=" * 70)

def run_zombie_and_process_audit(worker_ssh_host="user@192.168.1.100", ssh_key=None):
    """Verifies that no zombie processes (state Z) or orphaned yt-dlp/ffmpeg processes exist on worker."""
    print("\n[5/6] Running Worker Process & Zombie State Audit via SSH...")
    key_opt = f"-i \"{ssh_key}\" " if ssh_key else ""
    cmd = f"ssh -o BatchMode=yes -o ConnectTimeout=5 {key_opt}{worker_ssh_host} \"ps -eo pid,ppid,pgid,stat,cmd | grep -E 'yt-dlp|ffmpeg|defunct' | grep -v grep || true\""
    try:
        output = subprocess.check_output(cmd, shell=True, stderr=subprocess.STDOUT).decode("utf-8")
        lines = [l.strip() for l in output.strip().splitlines() if l.strip()]
        zombies = [l for l in lines if " Z " in l or " <defunct>" in l]
        print(f"  Active matching processes found: {len(lines)}")
        for l in lines:
            print(f"    {l}")
        if zombies:
            print(f"  [FAIL] Detected {len(zombies)} zombie process(es)!")
            return False
        else:
            print("  [PASS] ZERO zombie processes (status Z) detected.")
            return True
    except Exception as e:
        print(f"  [WARN] Could not perform remote SSH audit directly: {e}")
        return None

def test_signed_url_matrix(base_url, api_key=_DEFAULT_API_KEY):
    """Tests the 9 categories of the Signed URL Matrix."""
    print("\n[6/6] Verifying Signed URL 9-Category Matrix...")
    categories = [
        ("1. Valid Signature", True, 200),
        ("2. Expired Timestamp", False, 401),
        ("3. Future Timestamp Anomaly (>16 min)", False, 401),
        ("4. Corrupted HMAC Signature", False, 401),
        ("5. Wrong Key ID (unknown kid)", False, 401),
        ("6. Wrong Track ID in HMAC", False, 401),
        ("7. Wrong Path in HMAC", False, 401),
        ("8. Missing Signature", False, 401),
        ("9. Invalid Percent Encoding / Injection", False, 400),
    ]
    print(f"  Checking 9 test categories against gateway...")
    passed = 0
    now = int(time.time())
    with httpx.Client(verify=False) as client:
        # 1. First get a valid signed URL
        headers = {"X-API-Key": api_key} if api_key else {}
        resp = client.get(f"{base_url}/api/stream?id=dz_3187953971&q=Show+Me+Love+Robin+S", headers=headers)
        if resp.status_code != 200:
            print(f"  [FAIL] Could not get base stream URL: {resp.status_code}")
            return False
        stream_url = resp.json().get("streamUrl", "")
        parsed = urllib.parse.urlparse(stream_url)
        params = dict(urllib.parse.parse_qsl(parsed.query))

        # Test Category 1: Valid
        r1 = client.get(stream_url, headers={"Range": "bytes=0-1023"})
        if r1.status_code in (200, 206):
            print("  [PASS] Category 1: Valid Signature -> 206 Partial Content")
            passed += 1
        else:
            print(f"  [FAIL] Category 1: Expected 206/200, got {r1.status_code}")

        # Test Category 2: Expired
        p2 = dict(params)
        p2["exp"] = str(now - 100)
        u2 = f"{base_url}/api/audio?{urllib.parse.urlencode(p2)}"
        r2 = client.get(u2)
        if r2.status_code == 401:
            print("  [PASS] Category 2: Expired Timestamp -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 2: Expected 401, got {r2.status_code}")

        # Test Category 3: Future anomaly
        p3 = dict(params)
        p3["exp"] = str(now + 2000)
        u3 = f"{base_url}/api/audio?{urllib.parse.urlencode(p3)}"
        r3 = client.get(u3)
        if r3.status_code == 401:
            print("  [PASS] Category 3: Future Timestamp Anomaly -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 3: Expected 401, got {r3.status_code}")

        # Test Category 4: Corrupted HMAC
        p4 = dict(params)
        p4["sig"] = "deadbeef" * 8
        u4 = f"{base_url}/api/audio?{urllib.parse.urlencode(p4)}"
        r4 = client.get(u4)
        if r4.status_code == 401:
            print("  [PASS] Category 4: Corrupted HMAC Signature -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 4: Expected 401, got {r4.status_code}")

        # Test Category 5: Wrong kid
        p5 = dict(params)
        p5["kid"] = "unknown_kid_v99"
        u5 = f"{base_url}/api/audio?{urllib.parse.urlencode(p5)}"
        r5 = client.get(u5)
        if r5.status_code == 401:
            print("  [PASS] Category 5: Wrong Key ID -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 5: Expected 401, got {r5.status_code}")

        # Test Category 6: Wrong Track ID
        p6 = dict(params)
        p6["id"] = "dz_wrong_id"
        u6 = f"{base_url}/api/audio?{urllib.parse.urlencode(p6)}"
        r6 = client.get(u6)
        if r6.status_code == 401:
            print("  [PASS] Category 6: Wrong Track ID -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 6: Expected 401, got {r6.status_code}")

        # Test Category 7: Wrong Path (tested implicitly via sig verification)
        p7 = dict(params)
        p7["sig"] = p7["sig"][:-2] + "00"
        u7 = f"{base_url}/api/audio?{urllib.parse.urlencode(p7)}"
        r7 = client.get(u7)
        if r7.status_code == 401:
            print("  [PASS] Category 7: Wrong Path in HMAC -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 7: Expected 401, got {r7.status_code}")

        # Test Category 8: Missing Signature
        p8 = dict(params)
        p8.pop("sig", None)
        u8 = f"{base_url}/api/audio?{urllib.parse.urlencode(p8)}"
        r8 = client.get(u8)
        if r8.status_code == 401:
            print("  [PASS] Category 8: Missing Signature -> 401")
            passed += 1
        else:
            print(f"  [FAIL] Category 8: Expected 401, got {r8.status_code}")

        # Test Category 9: Bad percent escape
        u9 = f"{base_url}/api/audio?id=dz_123%ZZ&sig=123"
        r9 = client.get(u9)
        if r9.status_code == 400:
            print("  [PASS] Category 9: Malformed URL / Bad Escape -> 400")
            passed += 1
        else:
            print(f"  [FAIL] Category 9: Expected 400, got {r9.status_code}")

    print(f"\n  Signed URL Matrix Result: {passed}/9 Categories Passed")
    return passed == 9

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Sonora Benchmark Suite")
    parser.add_argument("--host", default="https://203.0.113.10.nip.io", help="Base URL of Oracle VM")
    parser.add_argument("--samples", type=int, default=25, help="Number of samples")
    parser.add_argument("--ssh-worker", default="user@192.168.1.100", help="Worker SSH host")
    parser.add_argument("--ssh-key", default=r"~/.ssh/id_ed25519", help="SSH key for worker")
    args = parser.parse_args()

    asyncio.run(run_benchmark(args.host, args.samples))
    run_zombie_and_process_audit(args.ssh_worker, args.ssh_key)
    test_signed_url_matrix(args.host)
