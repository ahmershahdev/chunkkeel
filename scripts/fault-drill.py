"""Kill and partition replica processes in a dedicated loopback Compose test stack."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import time
import urllib.parse
import uuid


def docker(*arguments):
    return subprocess.check_output(["docker", *arguments], text=True).strip()


def owned_container(project, service):
    name = f"{project}-{service}-1"
    state = json.loads(docker("inspect", name))[0]
    labels = state["Config"]["Labels"]
    assert labels.get("com.docker.compose.project") == project
    assert labels.get("com.docker.compose.service") == service
    return name, state


def wait_healthy(name):
    for _ in range(60):
        if docker("inspect", "--format", "{{.State.Health.Status}}", name) == "healthy":
            return
        time.sleep(2)
    raise RuntimeError(f"Replica did not become healthy: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    args = parser.parse_args()
    project = args.project
    if not re.fullmatch(r"chunkkeel-milestone-[a-z0-9]+", project):
        raise SystemExit("Use a fresh Compose project named chunkkeel-milestone-<unique-id>.")

    url = urllib.parse.urlparse(os.environ.get("CHUNKKEEL_URL", ""))
    if url.scheme != "http" or url.hostname != "127.0.0.1" or url.port is None:
        raise SystemExit("CHUNKKEEL_URL must be the dedicated HTTP loopback port.")
    coordinator, coordinator_state = owned_container(project, "coordinator")
    assert docker("port", coordinator, "8080/tcp") == f"127.0.0.1:{url.port}"
    if "CHUNKKEEL_SCRUB_ENABLED=false" not in coordinator_state["Config"]["Env"]:
        raise SystemExit("Disable scheduled scrub in the dedicated fixture to isolate manual repair measurements.")
    network = project + "_replicas"

    harness = runpy.run_path(str(Path(__file__).with_name("release-workflows.py")))
    session = harness["Session"]("operator", os.environ["CHUNKKEEL_PASSWORD"])
    query = harness["query"]
    prefix = f"fault-{uuid.uuid4().hex[:10]}"
    objects = {}
    for index in range(3):
        name = f"{prefix}-{index}.bin"
        data = hashlib.sha256(name.encode()).digest() * 512
        assert session.upload(name, data, 0)["version"] == 1
        objects[name] = data

    def overview():
        return json.loads(session.expect("GET", "/api/overview"))

    def verify():
        for name, expected in objects.items():
            assert session.expect("GET", query("/api/download", name=name)) == expected
            versions = json.loads(session.expect("GET", query("/api/versions", name=name, summary="true")))
            assert len(versions) == 1 and versions[0]["version"] == 1

    for fault in ("process-kill", "network-partition"):
        before = overview()
        service = next(node["id"] for node in before["nodes"] if node["online"] and node["verifiedChunks"])
        node, state = owned_container(project, service)
        assert state["State"]["Running"] and network in state["NetworkSettings"]["Networks"]
        restart_policy = state["HostConfig"]["RestartPolicy"]["Name"]
        if fault == "process-kill":
            docker("update", "--restart=no", node)
        try:
            if fault == "process-kill":
                docker("kill", "--signal=KILL", node)
                assert docker("inspect", "--format", "{{.State.Running}}", node) == "false"
            else:
                docker("network", "disconnect", network, node)
                assert docker("inspect", "--format", "{{.State.Running}}", node) == "true"
            degraded = overview()["degradedChunks"]
            assert degraded > 0
            verify()
            started = time.perf_counter()
            repair = json.loads(session.expect("POST", "/api/repair"))
            elapsed = time.perf_counter() - started
            assert repair["repairedReplicas"] > 0 and repair["unavailableChunks"] == 0, repair
            assert overview()["degradedChunks"] == 0
        finally:
            if fault == "process-kill":
                docker("start", node)
                docker("update", "--restart=" + restart_policy, node)
            else:
                docker("network", "connect", "--alias", service, network, node)
            wait_healthy(node)
        reconciled = json.loads(session.expect("POST", "/api/repair"))
        assert reconciled["unavailableChunks"] == 0 and overview()["degradedChunks"] == 0
        verify()
        print(json.dumps({"fault": fault, "replica": service, "degradedBeforeRepair": degraded,
                          "repairedReplicas": repair["repairedReplicas"], "repairSeconds": round(elapsed, 3),
                          "degradedAfterRepair": 0, "verifiedObjects": len(objects),
                          "verifiedBytes": sum(map(len, objects.values())), "rejoined": True}), flush=True)


if __name__ == "__main__":
    main()
