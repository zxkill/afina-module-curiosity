# -*- coding: utf-8 -*-
"""Automated check of the HTTPS home-executor control plane (Docker backend)."""
import json, shutil, socket, ssl, subprocess, sys, tempfile, time, urllib.error, urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent


def main():
    work = Path(tempfile.mkdtemp(prefix="afina-server-test-"))
    pin = subprocess.run([sys.executable, str(HERE / "make_lab_cert.py"), "--out-dir", str(work),
                          "--ip", "127.0.0.1", "--ip", "192.168.31.231"], check=True, capture_output=True, text=True).stdout.strip()
    sock = socket.socket(); sock.bind(("127.0.0.1", 0)); port = sock.getsockname()[1]; sock.close()
    token = "server-test-token"; root = work / "exec"
    proc = subprocess.Popen([sys.executable, str(HERE / "executor_server.py"), "--root", str(root), "--host", "127.0.0.1",
                             "--port", str(port), "--cert", str(work / "cert.pem"), "--key", str(work / "key.pem"),
                             "--token", token, "--budget-units", "20"],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    ctx = ssl._create_unverified_context()

    def call(method, path, body=None, tok=token, timeout=20):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(f"https://127.0.0.1:{port}{path}", data=data, method=method,
                                     headers={"Authorization": f"Bearer {tok}", "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, context=ctx, timeout=timeout) as r:
                return r.status, json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read().decode())

    try:
        for _ in range(80):
            try:
                code, h = call("GET", "/v1/health")
                if code == 200: break
            except Exception:
                time.sleep(0.1)
        assert code == 200 and h["backend"] == "docker", (code, h)
        assert len(pin) == 64
        c, b = call("GET", "/v1/health", tok="wrong"); assert c == 401, (c, b)
        req = {"jobId": "srv-1", "script": "pause_experiment.py", "input": "synthetic_sequences.json",
               "cpu": 1, "memoryMb": 256, "timeoutSec": 20, "diskMb": 32, "limitUnits": 20}
        c1, r1 = call("POST", "/v1/jobs", req); assert c1 == 200 and r1["accepted"] and len(r1["requestFingerprint"]) == 64, (c1, r1)
        r3 = None
        for _ in range(200):
            c3, r3 = call("GET", "/v1/jobs/srv-1")
            if r3.get("status") in ("done", "failed") and "result" in r3: break
            time.sleep(0.1)
        assert r3["status"] == "done" and r3["result"]["ok"] and r3["result"]["isolation"] == "docker", r3
        assert r3["result"]["metrics"]["variants"]["baseline_200"]["heldout"]["false_stops"] == 3
        c4, r4 = call("POST", "/v1/jobs", req)
        assert c4 == 200 and r4.get("duplicate") is True and r4["result"]["duplicate"] is True, (c4, r4)
        assert json.loads((root / "config.json").read_text())["used_units"] == 3
        bad = dict(req); bad["memoryMb"] = 128
        c5, r5 = call("POST", "/v1/jobs", bad); assert c5 == 409 and r5["error"] == "job_id_conflict", (c5, r5)
        c6, _ = call("POST", "/v1/jobs", dict(req, jobId="srv-2"), tok="bad"); assert c6 == 401
        c7, r7 = call("DELETE", "/v1/jobs/srv-1"); assert c7 == 200 and r7.get("purged") is True, (c7, r7)
        assert not (root / "jobs/srv-1/workspace").exists()
        c8, r8 = call("POST", "/v1/jobs", req); assert c8 == 409 and r8["error"] == "job_purged", (c8, r8)
        print("ALL EXECUTOR SERVER TESTS PASSED")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except Exception:
            proc.kill()
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
