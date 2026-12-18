# -*- coding: utf-8 -*-
"""HTTPS control plane for the isolated home lab executor (AFINA-004).

All experiment code and uploaded Athena-authored experiments run through
executor.py in Docker with --network none, read-only root, non-root user,
32 MiB tmpfs, 1 CPU, 256 MiB RAM and no host mounts. This server only accepts
bounded synthetic job/experiment requests, authenticates with a bearer token
and pins its self-signed TLS certificate (the phone stores the certificate
SHA-256 fingerprint). Uploaded code is statically bounded and has no access
to the host even if it tries to escape Python.
"""
import argparse, ast, hmac, hashlib, json, os, re, shutil, ssl, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import executor  # noqa: E402

JOB_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
FILE_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$")
SCRIPT_DIR = HERE / "experiments"
INPUT_DIR = HERE / "synthetic"
SERVER_LIMITS = {"cpu": 1, "memory_mb": 256, "timeout_sec": 30, "disk_mb": 32, "budget_units": 100}
MAX_BODY = 2 * 1024 * 1024
MAX_CODE = 64 * 1024
ALLOWED_IMPORTS = {
    "json", "math", "random", "statistics", "collections", "itertools", "time",
    "datetime", "re", "fractions", "decimal", "heapq", "bisect", "functools",
    "operator", "string", "typing", "dataclasses", "enum",
}
FORBIDDEN_NAMES = {
    "eval", "exec", "compile", "__import__", "globals", "locals", "vars", "getattr",
    "setattr", "delattr", "breakpoint", "input", "exit", "quit", "help", "memoryview",
}
OPEN_READ_PREFIX = "inputs/"


def sha256_bytes(b):
    return hashlib.sha256(b).hexdigest()


def load_or_init_config(root, budget_units=None):
    executor.init_root(root)
    cfg = executor.load_json(Path(root) / "config.json", {"limits": dict(SERVER_LIMITS), "used_units": 0})
    limits = dict(SERVER_LIMITS)
    limits["budget_units"] = int(budget_units if budget_units is not None else cfg.get("limits", {}).get("budget_units", 100))
    cfg["limits"] = limits
    executor.save_json(Path(root) / "config.json", cfg)


def parse_int(body, name, default, lo, hi):
    v = body.get(name, default)
    if not isinstance(v, int) or isinstance(v, bool) or v < lo or v > hi:
        raise ValueError("bad_" + name)
    return v


def validate_experiment_code(code, input_name):
    """Strict static bounds; runtime Docker isolation remains the real boundary."""
    try:
        tree = ast.parse(code)
    except SyntaxError as e:
        return "experiment_syntax_error", "line %s: %s" % (e.lineno, e.msg)
    allowed_paths = {OPEN_READ_PREFIX + input_name, "result.json"}
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                root = alias.name.split(".")[0]
                if root not in ALLOWED_IMPORTS:
                    return "experiment_import_forbidden", "line %s: import %s запрещён" % (getattr(node, "lineno", "?"), alias.name)
        elif isinstance(node, ast.ImportFrom):
            root = (node.module or "").split(".")[0]
            if node.level or root not in ALLOWED_IMPORTS:
                return "experiment_import_forbidden", "line %s: from %s import запрещён" % (getattr(node, "lineno", "?"), node.module)
        elif isinstance(node, ast.Attribute):
            if node.attr.startswith("__") and node.attr.endswith("__"):
                return "experiment_dunder_forbidden", "line %s: dunder-атрибут %s запрещён" % (getattr(node, "lineno", "?"), node.attr)
        elif isinstance(node, ast.Name):
            if node.id in FORBIDDEN_NAMES or (node.id.startswith("__") and node.id.endswith("__")):
                return "experiment_name_forbidden", "line %s: имя %s запрещено" % (getattr(node, "lineno", "?"), node.id)
        elif isinstance(node, ast.Call):
            if isinstance(node.func, ast.Name) and node.func.id == "open":
                if len(node.args) < 2 and not node.keywords:
                    return "experiment_open_forbidden", "line %s: open требует явный путь и режим" % getattr(node, "lineno", "?")
                arg0 = node.args[0] if node.args else None
                if not (isinstance(arg0, ast.Constant) and isinstance(arg0.value, str) and arg0.value in allowed_paths):
                    return "experiment_open_forbidden", "line %s: open разрешён только для inputs/%s и result.json" % (getattr(node, "lineno", "?"), input_name)
    return None, None


def ensure_builtin_files(root):
    exp_dir = Path(root) / "experiments"
    inp_dir = Path(root) / "inputs"
    exp_dir.mkdir(parents=True, exist_ok=True)
    inp_dir.mkdir(parents=True, exist_ok=True)
    if not (INPUT_DIR / "synthetic_sequences.json").is_file():
        sys.path.insert(0, str(HERE))
        import generate_inputs  # noqa: E402
        generate_inputs.main()
    shutil.copy2(SCRIPT_DIR / "pause_experiment.py", exp_dir / "pause_experiment.py")
    shutil.copy2(INPUT_DIR / "synthetic_sequences.json", inp_dir / "synthetic_sequences.json")


class LabState:
    def __init__(self, root, token):
        self.root = Path(root)
        self.token = token
        self.lock = threading.Lock()
        self.active = set()
        ensure_builtin_files(self.root)

    def job_dir(self, job_id):
        return self.root / "jobs" / job_id

    def allowed_scripts(self):
        return {p.name for p in (self.root / "experiments").glob("*.py") if FILE_NAME_RE.match(p.name)}

    def allowed_inputs(self):
        return {p.name for p in (self.root / "inputs").glob("*.json") if FILE_NAME_RE.match(p.name)}

    def status_payload(self, job_id):
        d = self.job_dir(job_id)
        if not d.exists():
            return None
        res = executor.load_json(d / "result.json", None)
        job = executor.load_json(d / "job.json", {})
        if (d / "purged.json").exists():
            return {"ok": True, "jobId": job_id, "status": "purged"}
        if res is not None:
            out = {"ok": True, "jobId": job_id, "status": "done" if res.get("ok") else "failed", "result": res}
            return out
        if job:
            st = job.get("status", "running")
            if st in ("done", "failed"):
                st = "running"
            return {"ok": True, "jobId": job_id, "status": st, "job": job,
                    "requestFingerprint": job.get("requestFingerprint", "")}
        return {"ok": True, "jobId": job_id, "status": "unknown"}

    def register_experiment(self, body):
        try:
            script_name = body.get("scriptName")
            input_name = body.get("inputName")
            code = body.get("code")
            input_json = body.get("inputJson")
            name = body.get("name")
            if not isinstance(script_name, str) or not FILE_NAME_RE.match(script_name) or not script_name.endswith(".py"):
                return 400, {"ok": False, "error": "bad_script_name"}
            if not isinstance(input_name, str) or not FILE_NAME_RE.match(input_name) or not input_name.endswith(".json"):
                return 400, {"ok": False, "error": "bad_input_name"}
            if name in ("pause_experiment.py", "synthetic_sequences.json"):
                return 400, {"ok": False, "error": "reserved_name"}
            if not isinstance(code, str) or not code.strip() or len(code.encode("utf-8")) > MAX_CODE:
                return 400, {"ok": False, "error": "bad_code", "diagnostics": "код пуст или больше 64 КБ"}
            if not isinstance(input_json, str) or len(input_json.encode("utf-8")) > 1_500_000:
                return 400, {"ok": False, "error": "bad_input", "diagnostics": "вход не JSON-строка или больше 1.5 МБ"}
            try:
                parsed = json.loads(input_json)
                if not isinstance(parsed, dict):
                    raise ValueError("input должен быть JSON-объектом")
            except Exception as e:
                return 400, {"ok": False, "error": "bad_input", "diagnostics": "вход не корректный JSON-объект: %s" % e}
            err_code, err_msg = validate_experiment_code(code, input_name)
            if err_code:
                return 400, {"ok": False, "error": err_code, "diagnostics": err_msg}
            with self.lock:
                if (self.root / "experiments" / script_name).exists() or (self.root / "inputs" / input_name).exists():
                    # Idempotent same content, conflict otherwise.
                    old_script = (self.root / "experiments" / script_name).read_bytes() if (self.root / "experiments" / script_name).exists() else b""
                    old_input = (self.root / "inputs" / input_name).read_bytes() if (self.root / "inputs" / input_name).exists() else b""
                    if old_script != code.encode("utf-8") or old_input != input_json.encode("utf-8"):
                        return 409, {"ok": False, "error": "experiment_name_conflict"}
                (self.root / "experiments" / script_name).write_bytes(code.encode("utf-8"))
                (self.root / "inputs" / input_name).write_bytes(input_json.encode("utf-8"))
                script_sha = sha256_bytes(code.encode("utf-8"))
                input_sha = sha256_bytes(input_json.encode("utf-8"))
            return 200, {"ok": True, "scriptName": script_name, "inputName": input_name,
                         "scriptSha256": script_sha, "inputSha256": input_sha, "diagnostics": ""}
        except Exception as e:
            return 400, {"ok": False, "error": "experiment_register_failed", "diagnostics": type(e).__name__}

    def cancel_job(self, job_id):
        d = self.job_dir(job_id)
        if not d.exists():
            return False
        (d / "cancel").write_text("1", encoding="utf-8")
        try:
            subprocess_result = __import__("subprocess").run(["docker", "kill", executor._container_name(job_id)],
                                                            stdout=__import__("subprocess").DEVNULL,
                                                            stderr=__import__("subprocess").DEVNULL, timeout=10)
            _ = subprocess_result
        except Exception:
            pass
        with self.lock:
            if job_id not in self.active and not (d / "result.json").exists():
                job = executor.load_json(d / "job.json", {})
                if job:
                    fp = job.get("requestFingerprint", "")
                    job.update({"status": "cancelled", "outcome": "execution_failure", "error": "cancelled",
                                "finishedAt": int(time.time() * 1000)})
                    res = {"ok": False, "error": "cancelled", "duplicate": False, "job": job,
                           "requestFingerprint": fp, "isolation": job.get("isolation", "docker"), "elapsedSec": 0.0}
                    executor.save_json(d / "result.json", res)
                    executor.save_json(d / "job.json", job)
        return True

    def submit(self, body):
        job_id = body.get("jobId")
        if not isinstance(job_id, str) or not JOB_ID_RE.match(job_id):
            return 400, {"ok": False, "error": "bad_job_id"}
        try:
            script = body.get("script", "pause_experiment.py")
            inp = body.get("input", "synthetic_sequences.json")
            if not isinstance(script, str) or not isinstance(inp, str):
                raise ValueError("bad_names")
            cpu = parse_int(body, "cpu", 1, 1, 16)
            memory_mb = parse_int(body, "memoryMb", 256, 64, 4096)
            timeout_sec = parse_int(body, "timeoutSec", 20, 1, 120)
            disk_mb = parse_int(body, "diskMb", 32, 1, 128)
            limit_units = parse_int(body, "limitUnits", 20, 1, 1000)
        except ValueError as e:
            return 400, {"ok": False, "error": str(e)}
        exp_dir = self.root / "experiments"
        inp_dir = self.root / "inputs"
        allowed_scripts = self.allowed_scripts()
        allowed_inputs = self.allowed_inputs()
        fp = executor.request_fingerprint(script, inp, cpu, memory_mb, timeout_sec, disk_mb, limit_units,
                                          exp_dir, inp_dir, docker=True,
                                          allowed_scripts=allowed_scripts, allowed_inputs=allowed_inputs)
        if not fp.get("ok"):
            return 400, fp
        fingerprint = fp["requestFingerprint"]
        with self.lock:
            d = self.job_dir(job_id)
            existing_job = executor.load_json(d / "job.json", None)
            existing_res = executor.load_json(d / "result.json", None)
            if (d / "purged.json").exists() and existing_job is None and existing_res is None:
                return 409, {"ok": False, "error": "job_purged"}
            if existing_job is not None or existing_res is not None:
                prev_fp = (existing_res or {}).get("requestFingerprint") or (existing_job or {}).get("requestFingerprint", "")
                if prev_fp != fingerprint:
                    return 409, {"ok": False, "error": "job_id_conflict"}
                if existing_res is not None:
                    out = dict(existing_res); out["duplicate"] = True
                    return 200, {"ok": True, "accepted": True, "duplicate": True, "jobId": job_id,
                                 "status": "done" if existing_res.get("ok") else "failed",
                                 "requestFingerprint": fingerprint, "result": out}
                return 202, {"ok": True, "accepted": True, "jobId": job_id, "status": "running",
                             "requestFingerprint": fingerprint, "scriptSha256": fp["scriptSha256"],
                             "inputSha256": fp["inputSha256"], "isolation": "docker"}
            self.active.add(job_id)
            started = threading.Event()
            finished = threading.Event()
            holder = {}

            def on_started(job, fp_val):
                holder["job"] = job
                holder["fingerprint"] = fp_val
                started.set()

            def work():
                try:
                    holder["result"] = executor.run_job(self.root, job_id, script, inp, cpu, memory_mb, timeout_sec,
                                                        disk_mb, limit_units, exp_dir, inp_dir, docker=True,
                                                        on_started=on_started, allowed_scripts=allowed_scripts,
                                                        allowed_inputs=allowed_inputs)
                except Exception as e:
                    holder["error"] = "executor_exception:" + type(e).__name__
                finally:
                    with self.lock:
                        self.active.discard(job_id)
                    started.set()
                    finished.set()

            t = threading.Thread(target=work, daemon=True)
            t.start()
            started.wait(timeout=8)
        if "job" in holder:
            job = holder["job"]
            return 200, {"ok": True, "accepted": True, "jobId": job_id, "status": "running",
                         "requestFingerprint": holder.get("fingerprint", fingerprint),
                         "scriptSha256": job.get("scriptSha256", fp["scriptSha256"]),
                         "inputSha256": job.get("inputSha256", fp["inputSha256"]), "isolation": "docker"}
        if "result" in holder:
            res = holder["result"]
            return 200, {"ok": True, "accepted": True, "duplicate": bool(res.get("duplicate")), "jobId": job_id,
                         "status": "done" if res.get("ok") else "failed", "requestFingerprint": fingerprint,
                         "result": res}
        return 400, {"ok": False, "error": holder.get("error", "job_not_started")}


def make_handler(state):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            # No tokens, no code, no personal data in logs.
            sys.stderr.write("[lab-executor] %s %s\n" % (self.command, self.path.split("?")[0]))

        def _send(self, code, obj):
            data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            try:
                self.wfile.write(data)
            except Exception:
                pass

        def _auth(self):
            auth = self.headers.get("Authorization", "")
            if not auth.startswith("Bearer ") or not hmac.compare_digest(auth[7:].strip(), state.token):
                self._send(401, {"ok": False, "error": "unauthorized"})
                return False
            return True

        def _body(self):
            try:
                n = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                return None
            if n < 0 or n > MAX_BODY:
                return None
            raw = self.rfile.read(n) if n else b"{}"
            try:
                obj = json.loads(raw.decode("utf-8"))
                return obj if isinstance(obj, dict) else None
            except Exception:
                return None

        def do_GET(self):
            if not self._auth():
                return
            path = self.path.split("?")[0]
            if path == "/v1/health":
                self._send(200, {"ok": True, "service": "afina-lab-executor", "backend": "docker",
                                 "isolation": "docker", "image": "python:3.11-slim", "limits": SERVER_LIMITS,
                                 "experiments": len(state.allowed_scripts()) - 1,
                                 "usedUnits": executor.load_json(state.root / "config.json", {}).get("used_units", 0)})
                return
            m = re.match(r"^/v1/jobs/([A-Za-z0-9._-]{1,64})$", path)
            if m:
                payload = state.status_payload(m.group(1))
                if payload is None:
                    self._send(404, {"ok": False, "error": "not_found"})
                else:
                    self._send(200, payload)
                return
            if path == "/v1/jobs":
                jobs = sorted(p.name for p in (state.root / "jobs").glob("*")) if (state.root / "jobs").exists() else []
                self._send(200, {"ok": True, "jobs": jobs})
                return
            self._send(404, {"ok": False, "error": "not_found"})

        def do_POST(self):
            if not self._auth():
                return
            path = self.path.split("?")[0]
            if path == "/v1/experiments":
                body = self._body()
                if body is None:
                    self._send(400, {"ok": False, "error": "bad_json"})
                    return
                code, out = state.register_experiment(body)
                self._send(code, out)
                return
            if path == "/v1/jobs":
                body = self._body()
                if body is None:
                    self._send(400, {"ok": False, "error": "bad_json"})
                    return
                code, out = state.submit(body)
                self._send(code, out)
                return
            m = re.match(r"^/v1/jobs/([A-Za-z0-9._-]{1,64})/cancel$", path)
            if m:
                job_id = m.group(1)
                if not state.job_dir(job_id).exists():
                    self._send(404, {"ok": False, "error": "not_found"})
                    return
                state.cancel_job(job_id)
                res = executor.load_json(state.job_dir(job_id) / "result.json", None)
                self._send(200, {"ok": True, "requested": True, "jobId": job_id, "result": res})
                return
            self._send(404, {"ok": False, "error": "not_found"})

        def do_DELETE(self):
            if not self._auth():
                return
            path = self.path.split("?")[0]
            m = re.match(r"^/v1/jobs/([A-Za-z0-9._-]{1,64})$", path)
            if m:
                job_id = m.group(1)
                d = state.job_dir(job_id)
                if d.exists():
                    state.cancel_job(job_id)
                out = executor.purge_job(state.root, job_id)
                self._send(200, out)
                return
            self._send(404, {"ok": False, "error": "not_found"})

    return Handler


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8444)
    ap.add_argument("--cert", required=True)
    ap.add_argument("--key", required=True)
    ap.add_argument("--token", default=os.environ.get("AFINA_LAB_TOKEN", ""))
    ap.add_argument("--token-file", default="")
    ap.add_argument("--budget-units", type=int, default=100)
    args = ap.parse_args()
    token = args.token
    if args.token_file:
        token = Path(args.token_file).read_text(encoding="utf-8").strip()
    if not token:
        sys.stderr.write("token required\n"); sys.exit(2)
    load_or_init_config(args.root, args.budget_units)
    state = LabState(args.root, token)
    httpd = ThreadingHTTPServer((args.host, args.port), make_handler(state))
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(args.cert, args.key)
    httpd.socket = ctx.wrap_socket(httpd.socket, server_side=True)
    print(json.dumps({"listening": f"https://{args.host}:{args.port}", "backend": "docker"}))
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
