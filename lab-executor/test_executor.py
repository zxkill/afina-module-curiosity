# -*- coding: utf-8 -*-
"""Automated regression tests for the isolated AFINA-004 lab executor.

Covers the section-9 repeat/failure bugs, single budget charge, cancellation,
timeout, interrupted recovery, purge, and the real Docker isolation boundary.
"""
import json, shutil, subprocess, sys, tempfile, threading, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import executor  # noqa: E402

EXPERIMENTS = HERE / "experiments"
INPUTS = HERE / "synthetic"
if not (INPUTS / "synthetic_sequences.json").is_file():
    subprocess.run([sys.executable, str(HERE / "generate_inputs.py")], check=True)


def assert_eq(a, b, msg=""):
    if a != b:
        raise AssertionError(f"{msg}: {a!r} != {b!r}")


def test_failed_input_and_cache():
    root = Path(tempfile.mkdtemp(prefix="afina-exec-test-"))
    bad_inputs = root / "bad_inputs"; bad_inputs.mkdir()
    (bad_inputs / "synthetic_sequences.json").write_text("{not valid json", encoding="utf-8")
    cfg0 = json.loads((root / "config.json").read_text()) if (root / "config.json").exists() else {"used_units": 0}
    r1 = executor.run_job(root, "bad-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, bad_inputs)
    assert_eq(r1["ok"], False, "invalid input initial")
    assert_eq(r1["error"].startswith("exit_"), True, "invalid input error")
    used1 = json.loads((root / "config.json").read_text())["used_units"]
    assert_eq(used1, 3, "one charge after failure")
    # Same jobId + same input: failure stays failure and budget is not charged again.
    r2 = executor.run_job(root, "bad-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, bad_inputs)
    assert_eq(r2["ok"], False, "cached failure stays failure")
    assert_eq(r2["duplicate"], True, "cached failure duplicate flag")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used1, "no recharge on duplicate failure")
    # Same jobId + changed input: rejected, never returns old result.
    r3 = executor.run_job(root, "bad-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r3["ok"], False, "conflict ok")
    assert_eq(r3["error"], "job_id_conflict", "changed request conflict")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used1, "no charge on conflict")
    # Changing limits with same jobId is also a conflict.
    r4 = executor.run_job(root, "bad-1", "pause_experiment.py", "synthetic_sequences.json", 1, 128, 20, 32, 20, EXPERIMENTS, bad_inputs)
    assert_eq(r4["error"], "job_id_conflict", "changed limits conflict")
    # Budget/limits validation happens before charging.
    r5 = executor.run_job(root, "too-big", "pause_experiment.py", "synthetic_sequences.json", 2, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r5["error"], "cpu_limit", "cpu limit")
    r6 = executor.run_job(root, "too-big-mem", "pause_experiment.py", "synthetic_sequences.json", 1, 1024, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r6["error"], "memory_limit", "memory limit")
    r7 = executor.run_job(root, "too-big-units", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 1, EXPERIMENTS, INPUTS)
    assert_eq(r7["error"], "attempt_limit_exceeded", "attempt unit limit")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used1, "validation errors never charge")
    # Not allowed script/input path.
    r8 = executor.run_job(root, "nope", "../executor.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r8["error"], "script_not_allowed", "script whitelist")
    r9 = executor.run_job(root, "nope2", "pause_experiment.py", "../synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r9["error"], "input_path_forbidden", "input whitelist")
    shutil.rmtree(root, ignore_errors=True)
    print("PASS failed-input/cache/conflict/single-charge")


def test_docker_success_duplicate_and_provenance():
    root = Path(tempfile.mkdtemp(prefix="afina-exec-docker-"))
    r1 = executor.run_job(root, "docker-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS, docker=True)
    assert_eq(r1["ok"], True, "docker run ok")
    assert_eq(r1["isolation"], "docker", "docker isolation recorded")
    job = r1["job"]
    assert_eq(job["scriptSha256"], executor.sha_file(EXPERIMENTS / "pause_experiment.py"), "script hash")
    assert_eq(job["inputSha256"], executor.sha_file(INPUTS / "synthetic_sequences.json"), "input hash")
    metrics = r1["metrics"]
    assert_eq(metrics["variants"]["baseline_200"]["heldout"]["false_stops"], 3, "heldout baseline false stops")
    assert_eq(metrics["variants"]["wait_350"]["heldout"]["false_stops"], 0, "heldout wait_350 false stops")
    assert_eq(metrics["variants"]["wait_600"]["heldout"]["false_stops"], 0, "heldout wait_600 false stops")
    assert_eq(metrics["outcome"], "falsified", "outcome")
    used = json.loads((root / "config.json").read_text())["used_units"]
    # Duplicate same request returns same result, duplicate=true, no new charge.
    r2 = executor.run_job(root, "docker-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS, docker=True)
    assert_eq(r2["ok"], True, "duplicate ok")
    assert_eq(r2["duplicate"], True, "duplicate flag")
    assert_eq(r2["resultSha256"], r1["resultSha256"], "duplicate result hash")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used, "single budget charge")
    prov = json.loads((root / "jobs" / "docker-1" / "provenance.json").read_text())
    assert_eq(prov["isolation"], "docker", "provenance isolation")
    assert_eq(prov["resultSha256"], r1["resultSha256"], "provenance result hash")
    # Purge removes workspace copies and never allows reusing the purged id.
    p = executor.purge_job(root, "docker-1")
    assert_eq(p["purged"], True, "purge")
    assert_eq((root / "jobs" / "docker-1" / "workspace").exists(), False, "workspace removed")
    assert_eq((root / "jobs" / "docker-1" / "result.json").exists(), False, "result removed")
    r3 = executor.run_job(root, "docker-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS, docker=True)
    assert_eq(r3["ok"], False, "purged id rejected")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used, "no recharge after purge")
    shutil.rmtree(root, ignore_errors=True)
    print("PASS docker success/duplicate/single-charge/provenance/purge")


def test_docker_isolation_probe():
    root = Path(tempfile.mkdtemp(prefix="afina-exec-probe-"))
    sdir = root / "scripts"; sdir.mkdir()
    probe = sdir / "probe_experiment.py"
    probe.write_text(
        "import json, os, socket\n"
        "net = 'blocked'\n"
        "try:\n"
        "    s = socket.create_connection(('1.1.1.1', 80), timeout=2); s.close(); net = 'OPEN'\n"
        "except Exception as e:\n"
        "    net = 'blocked:' + type(e).__name__\n"
        "uid = os.getuid()\n"
        "readonly = 'unknown'\n"
        "try:\n"
        "    open('/etc/probe', 'w').write('x'); readonly = 'writable'\n"
        "except Exception as e:\n"
        "    readonly = 'readonly:' + type(e).__name__\n"
        "hosts = [p for p in ['/host', '/mnt/c', '/workspace', '/project', '/Users'] if os.path.exists(p)]\n"
        "json.dump({'outcome': 'success', 'observation': json.dumps({'uid': uid, 'net': net, 'root': readonly, 'host_mounts': hosts, 'cwd': os.getcwd(), 'inputs': os.listdir('inputs')})}, open('result.json', 'w'), ensure_ascii=False)\n"
        "print(json.dumps({'outcome': 'success'}))\n", encoding="utf-8")
    orig = set(executor.ALLOWED_SCRIPTS)
    executor.ALLOWED_SCRIPTS.add("probe_experiment.py")
    try:
        r = executor.run_job(root, "probe-1", "probe_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, sdir, INPUTS, docker=True)
    finally:
        executor.ALLOWED_SCRIPTS.clear(); executor.ALLOWED_SCRIPTS.update(orig)
    assert_eq(r["ok"], True, "probe run")
    obs = json.loads(r["metrics"]["observation"])
    assert_eq(obs["uid"], 1000, "non-root container user")
    assert_eq(str(obs["net"]).startswith("blocked"), True, "network disabled in container")
    assert_eq(str(obs["root"]).startswith("readonly"), True, "container root read-only")
    assert_eq(obs["host_mounts"], [], "no host mounts")
    assert_eq(obs["inputs"], ["synthetic_sequences.json"], "only synthetic input in container")
    shutil.rmtree(root, ignore_errors=True)
    print("PASS docker isolation probe: uid=1000, network none, read-only root, no mounts")


def test_cancel_timeout_and_interrupted_recovery():
    root = Path(tempfile.mkdtemp(prefix="afina-exec-cancel-"))
    sdir = root / "scripts"; sdir.mkdir()
    slow = sdir / "slow_experiment.py"
    slow.write_text("import time, json\ntime.sleep(30)\njson.dump({'outcome':'success'}, open('result.json','w'))\n", encoding="utf-8")
    orig = set(executor.ALLOWED_SCRIPTS)
    executor.ALLOWED_SCRIPTS.add("slow_experiment.py")
    try:
        # Cancel via marker while the child is running.
        result = {}
        def worker():
            result["r"] = executor.run_job(root, "slow-cancel", "slow_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, sdir, INPUTS)
        t = threading.Thread(target=worker)
        t.start()
        job_dir = root / "jobs" / "slow-cancel"
        deadline = time.time() + 5
        while not (job_dir / "job.json").exists() and time.time() < deadline:
            time.sleep(0.02)
        time.sleep(0.3)
        (job_dir / "cancel").write_text("1", encoding="utf-8")
        t.join(timeout=10)
        r = result["r"]
        assert_eq(r["ok"], False, "cancel failed job")
        assert_eq(r["error"], "cancelled", "cancelled error")
        assert_eq(r["job"]["status"], "cancelled", "cancelled status")
        used = json.loads((root / "config.json").read_text())["used_units"]
        # Timeout.
        rt = executor.run_job(root, "slow-timeout", "slow_experiment.py", "synthetic_sequences.json", 1, 256, 1, 32, 20, sdir, INPUTS)
        assert_eq(rt["ok"], False, "timeout failed job")
        assert_eq(rt["error"], "timeout", "timeout error")
        used2 = json.loads((root / "config.json").read_text())["used_units"]
        assert_eq(used2 - used, 3, "timeout charged once")
    finally:
        executor.ALLOWED_SCRIPTS.clear(); executor.ALLOWED_SCRIPTS.update(orig)
    # Interrupted executor process: job.json exists with running state, no result.
    jd = root / "jobs" / "interrupted-1"; jd.mkdir(parents=True)
    fp = executor.sha_bytes(json.dumps({"dummy": 1}).encode())
    (jd / "job.json").write_text(json.dumps({"jobId": "interrupted-1", "status": "running", "requestFingerprint": fp}), encoding="utf-8")
    # Wrong fingerprint cannot be silently reused.
    wrong = executor.run_job(root, "interrupted-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(wrong["error"], "job_id_conflict", "interrupted wrong fingerprint conflict")
    # Matching fingerprint: interrupted_unknown, no rerun, no charge.
    used_before = json.loads((root / "config.json").read_text())["used_units"]
    # Compute the exact fingerprint through a scratch dry run in another root is not necessary:
    # directly write the fingerprint of the valid request.
    script_sha = executor.sha_file(EXPERIMENTS / "pause_experiment.py")
    input_sha = executor.sha_file(INPUTS / "synthetic_sequences.json")
    fp2 = executor.sha_bytes(json.dumps({"script": script_sha, "input": input_sha, "cpu": 1, "memory": 256,
                                         "timeout": 20, "disk": 32, "limit": 20, "docker": False}, sort_keys=True).encode())
    (jd / "job.json").write_text(json.dumps({"jobId": "interrupted-1", "status": "running", "requestFingerprint": fp2}), encoding="utf-8")
    ri = executor.run_job(root, "interrupted-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(ri["ok"], False, "interrupted not ok")
    assert_eq(ri["error"], "interrupted_unknown", "interrupted unknown")
    assert_eq(json.loads((root / "config.json").read_text())["used_units"], used_before, "interrupted no charge")
    shutil.rmtree(root, ignore_errors=True)
    print("PASS cancel/timeout/interrupted recovery")


def test_local_success_deterministic():
    root = Path(tempfile.mkdtemp(prefix="afina-exec-local-"))
    r = executor.run_job(root, "local-1", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r["ok"], True, "local run ok")
    assert_eq(r["metrics"]["outcome"], "falsified", "local outcome")
    assert_eq(r["metrics"]["variants"]["baseline_200"]["heldout"]["false_stops"], 3, "heldout baseline")
    assert_eq(r["metrics"]["variants"]["wait_350"]["heldout"]["false_stops"], 0, "heldout 350")
    r2 = executor.run_job(root, "local-2", "pause_experiment.py", "synthetic_sequences.json", 1, 256, 20, 32, 20, EXPERIMENTS, INPUTS)
    assert_eq(r["resultSha256"], r2["resultSha256"], "deterministic result hash across runs")
    assert_eq(r["resultSha256"], "88d769a80ab72e9c4786639ca9b0a944063520c4834cff57d08beff17bb9c583",
              "deterministic result hash matches documented real-2 evidence")
    shutil.rmtree(root, ignore_errors=True)
    print("PASS local deterministic result hash")


if __name__ == "__main__":
    test_failed_input_and_cache()
    test_local_success_deterministic()
    test_cancel_timeout_and_interrupted_recovery()
    if "--no-docker" not in sys.argv:
        test_docker_success_duplicate_and_provenance()
        test_docker_isolation_probe()
    print("ALL EXECUTOR TESTS PASSED")
