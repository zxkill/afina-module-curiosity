# -*- coding: utf-8 -*-
"""Bounded isolated executor for synthetic AFINA-004 experiments.

Supports two isolation backends:
  * local subprocess (default, minimal env, isolated workspace, timeout, budget)
  * docker (--docker): python:3.11-slim, --network none, --read-only,
    --user 1000:1000, --tmpfs /work:size=32m, --cpus 1, --memory 256m,
    no host mounts; script/input are sent via stdin.

Cache is keyed by jobId AND request fingerprint (script/input sha256 and limits).
A failed job stays failed; changed request with same jobId is rejected, never
returns an old result, and budget is charged at most once per accepted job.
"""
import argparse, hashlib, json, os, re, shutil, subprocess, sys, threading, time
from pathlib import Path

DEFAULT_LIMITS = {"cpu": 1, "memory_mb": 256, "timeout_sec": 20, "disk_mb": 32, "budget_units": 100}
ALLOWED_SCRIPTS = {"pause_experiment.py"}
ALLOWED_INPUTS = {"synthetic_sequences.json"}
_LOCKS = {}
_LOCKS_GUARD = threading.Lock()


def sha_bytes(b):
    return hashlib.sha256(b).hexdigest()


def sha_file(p):
    return sha_bytes(Path(p).read_bytes())


def load_json(p, default):
    try:
        return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception:
        return default


def save_json(p, obj):
    p = Path(p)
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(p.suffix + ".tmp")
    tmp.write_text(json.dumps(obj, ensure_ascii=False, indent=2, sort_keys=True), encoding="utf-8")
    os.replace(tmp, p)


def init_root(root):
    root = Path(root)
    (root / "jobs").mkdir(parents=True, exist_ok=True)
    cfg = root / "config.json"
    if not cfg.exists():
        save_json(cfg, {"limits": DEFAULT_LIMITS, "used_units": 0})


def _job_lock(key):
    with _LOCKS_GUARD:
        lock = _LOCKS.get(key)
        if lock is None:
            lock = threading.Lock()
            _LOCKS[key] = lock
        return lock


def run_child(cmd, cwd, env, timeout_sec, cancel_file, stdin_bytes=None, on_kill=None):
    proc = subprocess.Popen(cmd, cwd=cwd, env=env, stdin=subprocess.PIPE if stdin_bytes is not None else subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if stdin_bytes is not None:
        try:
            proc.stdin.write(stdin_bytes)
            proc.stdin.close()
        except Exception:
            pass
    started = time.time()
    cancelled = False
    timed_out = False
    while proc.poll() is None:
        if Path(cancel_file).exists():
            cancelled = True
            if on_kill:
                try:
                    on_kill()
                except Exception:
                    pass
            proc.kill()
            break
        if time.time() - started > timeout_sec:
            timed_out = True
            if on_kill:
                try:
                    on_kill()
                except Exception:
                    pass
            proc.kill()
            break
        time.sleep(0.05)
    out, err = proc.communicate()
    return proc.returncode, out.decode("utf-8", "replace"), err.decode("utf-8", "replace"), cancelled, timed_out


def docker_wrapper(script_text, input_text, input_name="synthetic_sequences.json"):
    # No host mounts: write input and execute experiment source entirely inside container stdin wrapper.
    safe_name = input_name if re.fullmatch(r"[A-Za-z0-9._-]{1,80}", input_name or "") else "synthetic_sequences.json"
    return (
        "import os, json, sys\n"
        "os.makedirs('inputs', exist_ok=True)\n"
        "open('inputs/" + safe_name + "', 'w', encoding='utf-8').write(" + repr(input_text) + ")\n"
        "src = " + repr(script_text) + "\n"
        "g = {'__name__': '__main__', '__file__': 'experiment.py'}\n"
        "exec(compile(src, 'experiment.py', 'exec'), g)\n"
        "print('__RESULT__' + open('result.json', encoding='utf-8').read())\n"
    )


def _container_name(job_id):
    safe = "".join(c if c.isalnum() or c in "-_" else "-" for c in job_id)[:48]
    return "afina-lab-" + safe


def request_fingerprint(script_name, input_name, cpu, memory_mb, timeout_sec, disk_mb, limit_units, script_dir, input_dir, docker=False, allowed_scripts=None, allowed_inputs=None):
    allowed_scripts = ALLOWED_SCRIPTS if allowed_scripts is None else allowed_scripts
    allowed_inputs = ALLOWED_INPUTS if allowed_inputs is None else allowed_inputs
    if script_name not in allowed_scripts:
        return {"ok": False, "error": "script_not_allowed"}
    if input_name not in allowed_inputs or "/" in input_name or "\\" in input_name or ".." in input_name:
        return {"ok": False, "error": "input_path_forbidden"}
    script = Path(script_dir) / script_name
    inp = Path(input_dir) / input_name
    if not script.is_file() or not inp.is_file():
        return {"ok": False, "error": "source_missing"}
    script_sha, input_sha = sha_file(script), sha_file(inp)
    fingerprint = sha_bytes(json.dumps({"script": script_sha, "input": input_sha, "cpu": cpu, "memory": memory_mb,
                                        "timeout": timeout_sec, "disk": disk_mb, "limit": limit_units, "docker": bool(docker)},
                                       sort_keys=True).encode())
    return {"ok": True, "requestFingerprint": fingerprint, "scriptSha256": script_sha, "inputSha256": input_sha}


def run_job(root, job_id, script_name, input_name, cpu, memory_mb, timeout_sec, disk_mb, limit_units, script_dir, input_dir, docker=False, on_started=None, allowed_scripts=None, allowed_inputs=None):
    root = Path(root)
    init_root(root)
    lock = _job_lock(str(root.resolve()) + "|" + job_id)
    with lock:
        return _run_job_locked(root, job_id, script_name, input_name, cpu, memory_mb, timeout_sec, disk_mb, limit_units, script_dir, input_dir, docker, on_started, allowed_scripts, allowed_inputs)


def _run_job_locked(root, job_id, script_name, input_name, cpu, memory_mb, timeout_sec, disk_mb, limit_units, script_dir, input_dir, docker, on_started=None, allowed_scripts=None, allowed_inputs=None):
    allowed_scripts = ALLOWED_SCRIPTS if allowed_scripts is None else allowed_scripts
    allowed_inputs = ALLOWED_INPUTS if allowed_inputs is None else allowed_inputs
    cfg = load_json(root / "config.json", {"limits": DEFAULT_LIMITS, "used_units": 0})
    lim = {**DEFAULT_LIMITS, **cfg.get("limits", {})}
    jobs = root / "jobs"
    job_dir = jobs / job_id
    if script_name not in allowed_scripts:
        return {"ok": False, "error": "script_not_allowed"}
    if input_name not in allowed_inputs or "/" in input_name or "\\" in input_name or ".." in input_name:
        return {"ok": False, "error": "input_path_forbidden"}
    script = Path(script_dir) / script_name
    inp = Path(input_dir) / input_name
    if not script.is_file() or not inp.is_file():
        return {"ok": False, "error": "source_missing"}
    script_sha, input_sha = sha_file(script), sha_file(inp)
    fingerprint = sha_bytes(json.dumps({"script": script_sha, "input": input_sha, "cpu": cpu, "memory": memory_mb,
                                        "timeout": timeout_sec, "disk": disk_mb, "limit": limit_units, "docker": bool(docker)},
                                       sort_keys=True).encode())
    existing = job_dir / "result.json"
    if (job_dir / "purged.json").exists() and not existing.exists() and not (job_dir / "job.json").exists():
        return {"ok": False, "error": "job_purged", "duplicate": False}
    if existing.exists() or (job_dir / "job.json").exists():
        prev = load_json(existing, None)
        job = load_json(job_dir / "job.json", {})
        if prev is None:
            # A previous executor process stopped without recording a result:
            # result is unknown, never rerun and never charge again.
            if job.get("requestFingerprint") != fingerprint:
                return {"ok": False, "error": "job_id_conflict", "message": "jobId already used with another script/input/limits"}
            unknown = {"ok": False, "error": "interrupted_unknown", "duplicate": False, "job": job,
                       "requestFingerprint": job.get("requestFingerprint", "")}
            save_json(existing, unknown)
            job.update({"status": "unknown", "outcome": "unknown", "error": "interrupted_unknown",
                        "finishedAt": int(time.time() * 1000)})
            save_json(job_dir / "job.json", job)
            return unknown
        if prev.get("requestFingerprint") != fingerprint:
            return {"ok": False, "error": "job_id_conflict", "message": "jobId already used with another script/input/limits"}
        out = dict(prev)
        out["duplicate"] = True
        return out
    if cpu not in range(1, lim["cpu"] + 1):
        return {"ok": False, "error": "cpu_limit"}
    if memory_mb not in range(64, lim["memory_mb"] + 1):
        return {"ok": False, "error": "memory_limit"}
    if timeout_sec not in range(1, lim["timeout_sec"] + 1):
        return {"ok": False, "error": "timeout_limit"}
    if disk_mb not in range(1, lim["disk_mb"] + 1):
        return {"ok": False, "error": "disk_limit"}
    units = max(1, (timeout_sec + 59) // 60 + cpu * 2)
    if units > limit_units:
        return {"ok": False, "error": "attempt_limit_exceeded", "units": units, "limitUnits": limit_units}
    if cfg["used_units"] + units > lim["budget_units"]:
        return {"ok": False, "error": "budget_exceeded"}
    workspace = job_dir / "workspace"
    if workspace.exists():
        shutil.rmtree(workspace)
    (workspace / "inputs").mkdir(parents=True, exist_ok=True)
    input_text = inp.read_text(encoding="utf-8")
    script_text = script.read_text(encoding="utf-8")
    shutil.copy2(inp, workspace / "inputs" / input_name)
    shutil.copy2(script, workspace / "experiment.py")
    if not docker and sum(p.stat().st_size for p in workspace.rglob("*") if p.is_file()) > disk_mb * 1024 * 1024:
        return {"ok": False, "error": "disk_limit"}
    cfg["used_units"] += units
    save_json(root / "config.json", cfg)
    job = {
        "jobId": job_id, "status": "running", "script": script_name, "input": input_name,
        "cpu": cpu, "memoryMb": memory_mb, "timeoutSec": timeout_sec, "diskMb": disk_mb,
        "limitUnits": limit_units, "reservedUnits": units, "workspace": "isolated/" + job_id,
        "scriptSha256": script_sha, "inputSha256": input_sha, "requestFingerprint": fingerprint,
        "isolation": "docker" if docker else "local_subprocess", "startedAt": int(time.time() * 1000),
    }
    save_json(job_dir / "job.json", job)
    if on_started is not None:
        try:
            on_started(dict(job), fingerprint)
        except Exception:
            pass
    cancel_file = job_dir / "cancel"
    started = time.time()
    stdin_bytes = None
    timed_out = False
    if docker:
        name = _container_name(job_id)
        cmd = ["docker", "run", "--rm", "-i", "--name", name, "--network", "none", "--read-only",
               "--user", "1000:1000", "--tmpfs", "/work:rw,size=%dm,uid=1000,gid=1000" % min(disk_mb, 32),
               "--cpus", "1", "--memory", "256m", "-w", "/work",
               "python:3.11-slim", "python", "-I", "-"]
        env = {"PATH": os.environ.get("PATH", "")}
        stdin_bytes = docker_wrapper(script_text, input_text, input_name).encode("utf-8")

        def kill_container():
            try:
                subprocess.run(["docker", "kill", name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
            except Exception:
                pass

        rc, stdout, stderr, cancelled, timed_out = run_child(cmd, str(workspace), env, timeout_sec, cancel_file,
                                                           stdin_bytes, on_kill=kill_container)
        if rc == 0 and "__RESULT__" in stdout:
            raw_result = stdout.split("__RESULT__", 1)[1].strip()
            try:
                save_json(workspace / "result.json", json.loads(raw_result))
            except Exception:
                rc = -1
    else:
        env = {"PATH": os.environ.get("PATH", ""), "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
               "PYTHONIOENCODING": "utf-8", "PYTHONNOUSERSITE": "1", "PYTHONDONTWRITEBYTECODE": "1"}
        rc, stdout, stderr, cancelled, timed_out = run_child([sys.executable, "-I", "experiment.py"], str(workspace), env,
                                                            timeout_sec, cancel_file)
    elapsed = round(time.time() - started, 3)
    result_file = workspace / "result.json"
    if cancelled or timed_out or rc != 0 or not result_file.is_file():
        error = "cancelled" if cancelled else ("timeout" if timed_out else ("exit_%s" % rc))
        job.update({"status": "cancelled" if cancelled else "failed", "outcome": "execution_failure", "error": error,
                    "finishedAt": int(time.time() * 1000), "elapsedSec": elapsed})
        res = {"ok": False, "error": error, "duplicate": False, "job": job, "requestFingerprint": fingerprint,
               "isolation": job["isolation"], "elapsedSec": elapsed,
               "stdoutTail": stdout[-1200:], "stderrTail": stderr[-2000:]}
        save_json(existing, res)
        save_json(job_dir / "job.json", job)
        return res
    metrics = load_json(result_file, {})
    out = {
        "ok": True, "duplicate": False, "job": job, "elapsedSec": elapsed,
        "resultSha256": sha_file(result_file), "scriptSha256": script_sha, "inputSha256": input_sha,
        "requestFingerprint": fingerprint, "metrics": metrics, "isolation": job["isolation"],
    }
    job.update({"status": "done", "outcome": metrics.get("outcome", "insufficient_data"),
                "finishedAt": int(time.time() * 1000), "elapsedSec": elapsed})
    save_json(existing, out)
    save_json(job_dir / "job.json", job)
    save_json(job_dir / "provenance.json", {
        "jobId": job_id, "script": script_name, "scriptSha256": script_sha, "inputSha256": input_sha,
        "resultSha256": out["resultSha256"], "requestFingerprint": fingerprint,
        "isolation": job["isolation"], "limits": {"cpu": cpu, "memoryMb": memory_mb, "timeoutSec": timeout_sec, "diskMb": disk_mb},
        "reservedUnits": units, "elapsedSec": elapsed, "workspace": "isolated/" + job_id,
    })
    return out


def purge_job(root, job_id):
    """Owner-forget path: remove the local workspace copy of a job but keep budget accounting."""
    root = Path(root)
    job_dir = root / "jobs" / job_id
    if not job_dir.exists():
        return {"ok": True, "purged": False, "reason": "not_found"}
    lock = _job_lock(str(root.resolve()) + "|" + job_id)
    with lock:
        cancel = job_dir / "cancel"
        cancel.write_text("1", encoding="utf-8")
        shutil.rmtree(job_dir / "workspace", ignore_errors=True)
        for name in ("result.json", "provenance.json", "job.json", "cancel"):
            p = job_dir / name
            if p.exists():
                try:
                    p.unlink()
                except Exception:
                    pass
        save_json(job_dir / "purged.json", {"jobId": job_id, "purged": True, "at": int(time.time() * 1000)})
    return {"ok": True, "purged": True}


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--root", required=True); r.add_argument("--job-id", required=True)
    r.add_argument("--script", default="pause_experiment.py"); r.add_argument("--input", default="synthetic_sequences.json")
    r.add_argument("--cpu", type=int, default=1); r.add_argument("--memory-mb", type=int, default=256)
    r.add_argument("--timeout-sec", type=int, default=20); r.add_argument("--disk-mb", type=int, default=32)
    r.add_argument("--limit-units", type=int, default=20)
    r.add_argument("--script-dir", required=True); r.add_argument("--input-dir", required=True)
    r.add_argument("--docker", action="store_true")
    c = sub.add_parser("cancel"); c.add_argument("--root", required=True); c.add_argument("--job-id", required=True)
    p = sub.add_parser("purge"); p.add_argument("--root", required=True); p.add_argument("--job-id", required=True)
    s = sub.add_parser("status"); s.add_argument("--root", required=True); s.add_argument("--job-id")
    a = ap.parse_args()
    if a.cmd == "run":
        out = run_job(a.root, a.job_id, a.script, a.input, a.cpu, a.memory_mb, a.timeout_sec, a.disk_mb, a.limit_units, a.script_dir, a.input_dir, docker=a.docker)
        print(json.dumps(out, ensure_ascii=False))
        sys.exit(0 if out.get("ok") else 2)
    if a.cmd == "cancel":
        d = Path(a.root) / "jobs" / a.job_id
        if not d.exists():
            print(json.dumps({"ok": False, "error": "not_found"})); sys.exit(2)
        (d / "cancel").write_text("1", encoding="utf-8")
        res = load_json(d / "result.json", None)
        print(json.dumps({"ok": True, "requested": True, "result": res}, ensure_ascii=False))
        return
    if a.cmd == "purge":
        out = purge_job(a.root, a.job_id)
        print(json.dumps(out, ensure_ascii=False))
        sys.exit(0 if out.get("ok") else 2)
    root = Path(a.root)
    if a.job_id:
        p = root / "jobs" / a.job_id / "result.json"
        print(json.dumps(load_json(p, {"ok": False, "error": "not_found"}), ensure_ascii=False))
    else:
        cfg = load_json(root / "config.json", {})
        print(json.dumps({"config": cfg, "jobs": sorted(p.name for p in (root / "jobs").glob("*"))}, ensure_ascii=False))


if __name__ == "__main__":
    main()
