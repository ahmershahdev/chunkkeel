"""Exercise full storage lifecycles with 5 then 10 independent loopback sessions."""

import argparse
import concurrent.futures
import hashlib
import http.cookiejar
import json
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


BASE = os.environ.get("CHUNKKEEL_URL", "http://127.0.0.1:8080").rstrip("/")
OPERATOR_PASSWORD = os.environ.get("CHUNKKEEL_PASSWORD")
CLIENT_PASSWORD = os.environ.get("CHUNKKEEL_CLIENT_PASSWORD")


class RequestBudget:
    """Leave space under the service's per-address fixed-window limits."""

    def __init__(self):
        self.lock = threading.Lock()
        self.minute = -1
        self.counts = {}

    def acquire(self, *keys):
        limits = {"login": 7, "api": 165, "write": 28, "verify": 18}
        while True:
            with self.lock:
                now = time.time()
                minute = int(now // 60)
                if self.minute != minute:
                    self.minute, self.counts = minute, {}
                if all(self.counts.get(key, 0) < limits[key] for key in keys):
                    for key in keys:
                        self.counts[key] = self.counts.get(key, 0) + 1
                    return
                delay = (minute + 1) * 60 - now + 0.3
            time.sleep(max(0.1, delay))


BUDGET = RequestBudget()
STAGING_SLOTS = {role: threading.BoundedSemaphore(4) for role in ("operator", "client")}


def query(path, **fields):
    return path + "?" + urllib.parse.urlencode(fields)


class Session:
    def __init__(self, username, password):
        self.username = username
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.csrf = None
        status, html = self.call("GET", "/login")
        assert status == 200
        token = re.search(r'name="_csrf" value="([^"]+)"', html.decode()).group(1)
        form = urllib.parse.urlencode({"username": username, "password": password, "_csrf": token}).encode()
        status, html = self.call("POST", "/login", form, "application/x-www-form-urlencoded")
        assert status == 200 and b"Storage overview" in html
        self.csrf = re.search(r'name="csrf-token" content="([^"]+)"', html.decode()).group(1)

    def call(self, method, route, body=None, content_type=None, headers=None):
        keys = []
        if route.startswith("/api/"):
            keys.append("api")
            if method not in ("GET", "HEAD"):
                keys.append("write")
            if route.startswith("/api/overview"):
                keys.append("verify")
        elif method == "POST" and route == "/login":
            keys.append("login")
        BUDGET.acquire(*keys)
        headers = dict(headers or {})
        if self.csrf and method not in ("GET", "HEAD"):
            headers["X-CSRF-TOKEN"] = self.csrf
        if content_type:
            headers["Content-Type"] = content_type
        req = urllib.request.Request(BASE + route, data=body, headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=90) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()

    def expect(self, method, route, status=200, **options):
        actual, body = self.call(method, route, **options)
        assert actual == status, f"{self.username} {method} {route.split('?')[0]}: expected {status}, received {actual}"
        return body

    def upload(self, name, data, expected):
        boundary = uuid.uuid4().hex
        fields = {"name": name, "expected": str(expected), "operation": str(uuid.uuid4())}
        body = b"".join(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode() for key, value in fields.items())
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="object.bin"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode()
        body += data + f"\r\n--{boundary}--\r\n".encode()
        return json.loads(self.expect("POST", "/api/objects", body=body, content_type=f"multipart/form-data; boundary={boundary}"))

    def lifecycle(self, name):
        original = f"version one for {name}".encode()
        replacement = f"version two for {name}".encode()
        with STAGING_SLOTS[self.username]:
            start = query("/api/uploads", name=name, expected=0, operation=str(uuid.uuid4()), size=len(original), sha256=hashlib.sha256(original).hexdigest())
            upload_id = json.loads(self.expect("POST", start))["id"]
            staged = f"/api/uploads/{upload_id}"
            part = staged + "?offset=0"
            assert json.loads(self.expect("PUT", part, body=original, content_type="application/octet-stream"))["offset"] == len(original)
            assert json.loads(self.expect("GET", staged))["offset"] == len(original)
            assert json.loads(self.expect("POST", staged + "/complete"))["version"] == 1
            assert json.loads(self.expect("POST", start))["committed"]
        objects = json.loads(self.expect("GET", query("/api/objects", query=name)))
        assert objects["total"] == 1
        assert json.loads(self.expect("GET", query("/api/objects/proof", name=name, version=1, chunk=0)))["verified"]
        download = query("/api/download", name=name)
        assert self.expect("GET", download) == original
        assert self.expect("GET", download, 206, headers={"Range": "bytes=0-2"}) == original[:3]
        link = json.loads(self.expect("POST", query("/api/download-link", name=name, version=1)))["url"]
        BUDGET.acquire("api")
        with urllib.request.urlopen(BASE + link, timeout=90) as response:
            assert response.read() == original
        assert self.upload(name, replacement, 1)["version"] == 2
        assert self.expect("GET", download) == replacement
        assert json.loads(self.expect("POST", query("/api/objects/delete", name=name, expected=2, operation=str(uuid.uuid4()))))["deleted"]
        self.expect("GET", download, 404)
        assert json.loads(self.expect("POST", query("/api/objects/restore", name=name, version=1, expected=3, operation=str(uuid.uuid4()))))["version"] == 4
        assert self.expect("GET", download) == original
        assert json.loads(self.expect("POST", query("/api/objects/prune", name=name, expected=4, keep=1)))["removedVersions"] == 3
        versions = json.loads(self.expect("GET", query("/api/versions", name=name, summary="true")))
        assert [version["version"] for version in versions] == [4]
        self.expect("GET", query("/api/download", name=name, version=1), 404)
        return self.username


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--clients", type=int, nargs="+", choices=(5, 10), default=(5, 10))
    arguments = parser.parse_args()
    if not OPERATOR_PASSWORD or not CLIENT_PASSWORD or urllib.parse.urlparse(BASE).hostname not in ("127.0.0.1", "localhost", "::1"):
        raise SystemExit("Provide both local account passwords and a loopback CHUNKKEEL_URL.")
    run = uuid.uuid4().hex[:10]
    for count in arguments.clients:
        started = time.perf_counter()
        barrier = threading.Barrier(count, timeout=180)
        def work(index):
            role, password = ("client", CLIENT_PASSWORD) if index % 2 else ("operator", OPERATOR_PASSWORD)
            session = Session(role, password)
            barrier.wait()
            return session.lifecycle(f"release-{run}-{count}-{index}.bin")
        with concurrent.futures.ThreadPoolExecutor(max_workers=count) as pool:
            roles = list(pool.map(work, range(count)))
        print(json.dumps({"clients": count, "operator": roles.count("operator"), "client": roles.count("client"), "completeLifecycles": len(roles), "elapsedSeconds": round(time.perf_counter()-started, 2)}), flush=True)
    print(f"Verified retained versions for the release-{run} fixture set", flush=True)


if __name__ == "__main__":
    main()
