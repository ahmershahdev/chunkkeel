"""Bounded concurrent storage smoke test for a dedicated local Chunkkeel instance."""

import base64
import concurrent.futures
import hashlib
import http.cookiejar
import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


BASE = os.environ.get("CHUNKKEEL_URL", "http://127.0.0.1:8080").rstrip("/")
USER = os.environ.get("CHUNKKEEL_USER", "operator")
PASSWORD = os.environ.get("CHUNKKEEL_PASSWORD")
CLIENT_PASSWORD = os.environ.get("CHUNKKEEL_CLIENT_PASSWORD")
LATENCIES = []
LATENCY_LOCK = threading.Lock()


class Client:
    def __init__(self, username=USER, password=PASSWORD):
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar())
        )
        auth = base64.b64encode(f"{username}:{password}".encode()).decode()
        self.headers = {"Authorization": f"Basic {auth}"}
        code, body = self.call("GET", "/api/csrf")
        assert code == 200, f"CSRF exchange failed: {code}"
        self.headers["X-CSRF-TOKEN"] = json.loads(body)["token"]

    def call(self, method, path, data=None, extra=None):
        headers = {**self.headers, **(extra or {})}
        request = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
        started = time.perf_counter()
        try:
            with self.opener.open(request, timeout=90) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()
        finally:
            with LATENCY_LOCK:
                LATENCIES.append((time.perf_counter() - started) * 1000)

    def upload(self, name, payload, expected=0):
        boundary = uuid.uuid4().hex
        fields = {"name": name, "expected": str(expected), "operation": str(uuid.uuid4())}
        body = b"".join(
            f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
            for key, value in fields.items()
        )
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="fixture.bin"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode()
        body += payload + f"\r\n--{boundary}--\r\n".encode()
        return self.call("POST", "/api/objects", body, {"Content-Type": f"multipart/form-data; boundary={boundary}"})


def main():
    if not PASSWORD or urllib.parse.urlparse(BASE).hostname not in ("127.0.0.1", "localhost", "::1"):
        raise SystemExit("Supply CHUNKKEEL_PASSWORD and a dedicated loopback CHUNKKEEL_URL.")

    run = uuid.uuid4().hex[:12]
    def credentials(index):
        if CLIENT_PASSWORD and index % 2:
            return "client", CLIENT_PASSWORD
        return USER, PASSWORD

    def independent(index):
        client = Client(*credentials(index))
        name = f"smoke-{run}-{index}.bin"
        payload = (f"fixture-{index}\n" * 3000).encode()
        status, manifest = client.upload(name, payload)
        assert status == 200, f"Upload failed: {status}"
        assert json.loads(manifest)["sha256"] == hashlib.sha256(payload).hexdigest()
        status, downloaded = client.call("GET", "/api/download?" + urllib.parse.urlencode({"name": name}))
        assert status == 200 and downloaded == payload, "Download verification failed"

    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(independent, range(5)))
    print(f"5 independent clients ({'operator and client' if CLIENT_PASSWORD else USER}): uploaded and verified all 5 objects")

    barrier = threading.Barrier(10, timeout=90)
    shared_name = f"smoke-{run}-shared.bin"

    def competing(index):
        client = Client(*credentials(index))
        barrier.wait()
        status, _ = client.upload(shared_name, bytes([index]))
        return status

    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        results = list(pool.map(competing, range(10)))
    winners = 2 if CLIENT_PASSWORD else 1
    assert results.count(200) == winners and results.count(409) == 10 - winners, results
    for username, password in dict(credentials(index) for index in range(2)).items():
        client = Client(username, password)
        code, versions = client.call("GET", "/api/versions?" + urllib.parse.urlencode({"name": shared_name}))
        assert code == 200 and len(json.loads(versions)) == 1
        if CLIENT_PASSWORD and username == "client":
            code, _ = client.call("GET", f"/api/download?name=smoke-{run}-0.bin")
            assert code == 404, "Cross-namespace object was visible"
            code, _ = client.call("POST", "/api/nodes/keel-01?online=false")
            assert code == 403, "Client could change node membership"
    print(f"10 concurrent writers: {winners} commits, {10 - winners} conflicts, exactly one retained version in each participating namespace")
    ordered = sorted(LATENCIES)
    percentiles = {f"p{p}": round(ordered[min(len(ordered) - 1, (len(ordered) * p + 99) // 100 - 1)], 2) for p in (50, 95, 99)}
    print(json.dumps({"requests": len(ordered), "latency_ms": percentiles}))
    print(f"Synthetic fixture prefix: smoke-{run}")


if __name__ == "__main__":
    main()
