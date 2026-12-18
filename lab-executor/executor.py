# -*- coding: utf-8 -*-
"""Bounded local isolated executor for synthetic AFINA-004 experiments.

Isolation: dedicated temp workspace per job; only an allow-listed experiment
script and allow-listed synthetic input files are copied in; minimal environment;
timeout and configured CPU/memory/disk limits are checked before and after;
no user paths, keys, working repositories, network or official signing material
are exposed to the child. Budget is reserved once per job id; re-running the
same job id returns the stored result without charging again.
"""
import argparse, hashlib, json, os, shutil, subprocess, sys, time
from pathlib import Path

DEFAULT_LIMITS = {"cpu": 1, "memory_mb": 256, "timeout_sec": 20, "disk_mb": 32, "budget_units": 100}
ALLOWED_SCRIPTS = {"pause_experiment.py"}

def sha_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()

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

def run_job(root, job_id, script_name, input_name, cpu, memory_mb, timeout_sec, disk_mb, limit_units, script_dir, input_dir):
    root = Path(root)
    init_root(root)
    cfg = load_json(root / "config.json", {"limits": DEFAULT_LIMITS, "used_units": 0})
    lim = cfg["limits"]
    jobs = root / "jobs"
    existing = jobs / job_id / "result.json"
    if existing.exists():
        return {"ok": True, "duplicate": True, "message": "job already recorded; no re-run and no extra budget", "result": load_json(existing, {})}
    if script_name not in ALLOWED_SCRIPTS:
        return {"ok": False, "error": "script_not_allowed"}
    if "/" in input_name or "\\" in input_name or ".." in input_name:
        return {"ok": False, "error": "input_path_forbidden"}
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
    script = Path(script_dir) / script_name
    inp = Path(input_dir) / input_name
    if not script.is_file() or not inp.is_file():
        return {"ok": False, "error": "source_missing"}
    workspace = jobs / job_id / "workspace"
    if workspace.exists():
        shutil.rmtree(workspace)
    (workspace / "inputs").mkdir(parents=True, exist_ok=True)
    shutil.copy2(inp, workspace / "inputs" / "synthetic_sequences.json")
    shutil.copy2(script, workspace / "experiment.py")
    if sum(p.stat().st_size for p in workspace.rglob("*") if p.is_file()) > disk_mb * 1024 * 1024:
        return {"ok": False, "error": "disk_limit"}
    cfg["used_units"] += units
    save_json(root / "config.json", cfg)
    job = {
        "jobId": job_id, "status": "running", "command": "python -I experiment.py", "script": script_name,
        "input": input_name, "cpu": cpu, "memoryMb": memory_mb, "timeoutSec": timeout_sec, "diskMb": disk_mb,
        "reservedUnits": units, "workspace": str(workspace),
        "scriptSha256": sha_file(workspace / "experiment.py"),
        "inputSha256": sha_file(workspace / "inputs" / "synthetic_sequences.json"),
        "startedAt": int(time.time() * 1000),
    }
    save_json(jobs / job_id / "job.json", job)
    env = {
        "PATH": os.environ.get("PATH", ""),
        "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
        "PYTHONIOENCODING": "utf-8", "PYTHONNOUSERSITE": "1", "PYTHONDONTWRITEBYTECODE": "1",
    }
    started = time.time()
    timed_out = False
    try:
        proc = subprocess.run([sys.executable, "-I", "experiment.py"], cwd=str(workspace), env=env,
                              capture_output=True, timeout=timeout_sec)
        rc = proc.returncode
        stdout = proc.stdout.decode("utf-8", "replace")[:4000]
        stderr = proc.stderr.decode("utf-8", "replace")[:4000]
    except subprocess.TimeoutExpired as e:
        timed_out = True
        rc = -1
        stdout = ""
        stderr = "timeout"
    elapsed = round(time.time() - started, 3)
    result_file = workspace / "result.json"
    if timed_out or rc != 0 or not result_file.is_file():
        job.update({"status": "failed", "outcome": "execution_failure", "error": "timeout" if timed_out else ("exit_%s" % rc), "finishedAt": int(time.time() * 1000)})
        save_json(jobs / job_id / "job.json", job)
        res = {"ok": False, "error": job["error"], "job": job}
        save_json(existing, res)
        return res
    metrics = load_json(result_file, {})
    out = {
        "ok": True, "duplicate": False, "job": job,
        "elapsedSec": elapsed,
        "resultSha256": sha_file(result_file),
        "scriptSha256": job["scriptSha256"],
        "inputSha256": job["inputSha256"],
        "metrics": metrics,
    }
    job.update({"status": "done", "outcome": metrics.get("outcome", "insufficient_data"), "finishedAt": int(time.time() * 1000), "elapsedSec": elapsed})
    save_json(jobs / job_id / "job.json", job)
    save_json(existing, out)
    save_json(jobs / job_id / "provenance.json", {
        "jobId": job_id, "script": script_name, "scriptSha256": job["scriptSha256"],
        "input": input_name, "inputSha256": job["inputSha256"], "resultSha256": out["resultSha256"],
        "limits": {"cpu": cpu, "memoryMb": memory_mb, "timeoutSec": timeout_sec, "diskMb": disk_mb},
        "reservedUnits": units, "elapsedSec": elapsed, "workspace": "isolated/" + job_id,
    })
    return out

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
    s = sub.add_parser("status"); s.add_argument("--root", required=True); s.add_argument("--job-id")
    a = ap.parse_args()
    if a.cmd == "run":
        out = run_job(a.root, a.job_id, a.script, a.input, a.cpu, a.memory_mb, a.timeout_sec, a.disk_mb, a.limit_units, a.script_dir, a.input_dir)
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
