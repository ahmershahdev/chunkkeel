"""Bounded loopback load, stress, spike and soak observations."""

import concurrent.futures
import http.cookiejar
import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request


BASE = os.environ.get("CHUNKKEEL_URL", "http://127.0.0.1:8080").rstrip("/")


def authenticate(username, password):
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    with opener.open(BASE + "/login", timeout=30) as response:
        token = re.search(r'name="_csrf" value="([^"]+)"', response.read().decode()).group(1)
    payload = urllib.parse.urlencode({"username": username, "password": password, "_csrf": token}).encode()
    with opener.open(BASE + "/login", data=payload, timeout=30) as response:
        assert response.url.endswith("/console"), "Sign-in failed"
    return opener


def request(opener):
    start = time.perf_counter()
    try:
        with opener.open(BASE + "/api/objects?limit=10", timeout=30) as response:
            body = json.load(response)
            assert isinstance(body["items"], list) and len(body["items"]) <= 10
            code = response.status
    except urllib.error.HTTPError as error:
        code = error.code
        if code == 429:
            assert error.headers.get("Retry-After") == "60"
    return code, (time.perf_counter() - start) * 1000


def report(label, results, elapsed):
    successful = sorted(latency for code, latency in results if code == 200)
    counts = {str(code): sum(value == code for value, _ in results) for code in sorted(set(code for code, _ in results))}
    assert set(counts) <= {"200", "429"}, counts
    percentiles = {f"p{p}": round(successful[min(len(successful) - 1, (len(successful) * p + 99) // 100 - 1)], 2) for p in (50, 95, 99)} if successful else {}
    print(json.dumps({"profile": label, "requests": len(results), "status": counts, "seconds": round(elapsed, 2), "successful_latency_ms": percentiles}), flush=True)


def burst(label, sessions, count, concurrency):
    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(lambda index: request(sessions[index % len(sessions)]), range(count)))
    report(label, results, time.perf_counter() - start)
    return results


def main():
    password = os.environ.get("CHUNKKEEL_PASSWORD")
    client_password = os.environ.get("CHUNKKEEL_CLIENT_PASSWORD")
    if not password or not client_password or urllib.parse.urlparse(BASE).hostname not in ("127.0.0.1", "localhost", "::1"):
        raise SystemExit("Supply both local role passwords and use a dedicated loopback endpoint.")
    sessions = [authenticate("operator", password), authenticate("client", client_password)]
    assert all(code == 200 for code, _ in burst("smoke", sessions, 10, 2))
    burst("load", sessions, 40, 5)
    burst("stress", sessions, 100, 10)
    burst("spike", sessions, 80, 20)
    time.sleep(65)
    start = time.perf_counter()
    results = []
    for index in range(60):
        results.append(request(sessions[index % len(sessions)]))
        time.sleep(2)
    report("soak-120s", results, time.perf_counter() - start)
    assert all(code == 200 for code, _ in results), "Soak encountered an unexpected status"


if __name__ == "__main__":
    main()
