# -*- coding: utf-8 -*-
"""Cleanup section-24 QA tokens, executor, temp secrets and record post-cleanup state (no secrets stored)."""
import json, pathlib, shutil, socket, subprocess, sys, time
sys.path.insert(0, r"C:\Users\zxkil\AppData\Local\Temp\opencode")
import afina004_common as c
sys.stdout.reconfigure(encoding="utf-8")
REV = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\review24")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
TMP = c.TMP
log = {}
qa = c.load(TMP / "afina004_qa_round24.json")
for label, tok in (("user", qa.get("user_token", "")), ("device", qa.get("device_token", ""))):
    if tok:
        code, res = c.raw_call("/v1/auth/logout", {}, "POST", tok, replay=True)
        log[f"logout_{label}_http"] = code
        log[f"logout_{label}_ok"] = bool(res.get("ok")) if isinstance(res, dict) else False
    else:
        log[f"logout_{label}_http"] = 0
log["integrations_after_logout_http"] = c.raw_call("/v1/integrations", None, "GET", qa.get("user_token", ""))[0]

pid_file = TMP / "afina004_executor_pid24.txt"
pid = None
if pid_file.exists():
    try:
        pid = int(pid_file.read_text(encoding="ascii").strip())
        subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True)
    except Exception:
        pid = None
log["executor_pid"] = pid
time.sleep(1)
s = socket.socket(); s.settimeout(1.0)
try:
    s.connect(("127.0.0.1", 8444)); log["port_8444_open"] = True
except Exception:
    log["port_8444_open"] = False
finally:
    s.close()
try:
    dps = subprocess.run(["docker", "ps", "-a", "--format", "{{.Names}}"], capture_output=True, text=True, timeout=15)
    log["afina_containers"] = [x for x in dps.stdout.splitlines() if x.startswith("afina-")]
except Exception as e:
    log["afina_containers"] = ["docker_error:" + type(e).__name__]

scrubbed = []
for p in sorted(TMP.glob("afina004_qa*.json")):
    try:
        d = json.loads(p.read_text(encoding="utf-8"))
        keep = {"userId": d.get("userId", ""), "device_id": d.get("device_id", ""), "scrubbed": True,
                "note": "credentials removed by section-24 cleanup"}
        p.write_text(json.dumps(keep, ensure_ascii=False, indent=2), encoding="utf-8")
        scrubbed.append(p.name)
    except Exception:
        p.write_text(json.dumps({"scrubbed": True, "note": "removed by section-24 cleanup"}), encoding="utf-8")
        scrubbed.append(p.name)
removed_tmp = []
for name in ("afina004_executor_token24.txt", "afina004_executor_pin24.txt", "afina004_executor_pid24.txt",
             "pair_qa24.py", "install_qa24.py", "start_executor24.py", "ui24_pair.xml"):
    p = TMP / name
    if p.exists():
        try:
            p.unlink(); removed_tmp.append(name)
        except Exception:
            pass
# Remove lab TLS key material and executor work root from the workspace.
exd = REV / "executor"
if exd.exists():
    shutil.rmtree(exd, ignore_errors=True)
    removed_tmp.append("review24/executor")
log["scrubbed_qa_states"] = scrubbed
log["removed_temp_secret_files"] = removed_tmp

hcode, health = c.raw_call("/health", None, "GET", timeout=20)
log["health"] = health
log["health_http"] = hcode
log["markerMd5"] = c.adb("shell", "md5sum /sdcard/Android/data/dev.afina.core/files/temp_no_access_lock").strip()
for repo, name in ((ROOT / "afina-core", "core"), (ROOT / "afina-module-curiosity", "module"), (ROOT / "afina-clients", "clients")):
    log[f"{name}_head"] = subprocess.run(["git", "-C", str(repo), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
    log[f"{name}_status"] = subprocess.run(["git", "-C", str(repo), "status", "--porcelain"], capture_output=True, text=True).stdout.strip().splitlines()
log["residual_device_bindings"] = [
    "dev_bN_0RwlKNOrU (section-24 QA pairing, qa004f_1797606432)",
    "dev_L-vwx2Du2Utk (section-22 QA pairing, qa004f_1797606432)",
    "dev_D17wuWALN1z- (round6 QA pairing)", "dev_ps0uprjcbXsK (round5)",
    "dev_rHYuAHG8FMUx (round4)", "dev_7SQLu1SBEsBf (round3)",
    "dev_yWgrgbBOsoUr", "dev_K-HCzjJ5kyHN",
]
(REV / "cleanup.json").write_text(json.dumps(log, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
keys = ("logout_user_http", "logout_device_http", "integrations_after_logout_http", "executor_pid", "port_8444_open",
        "afina_containers", "scrubbed_qa_states", "removed_temp_secret_files", "health_http", "markerMd5",
        "core_head", "core_status", "module_head", "module_status", "clients_head", "clients_status")
print(json.dumps({k: log[k] for k in keys}, ensure_ascii=False, indent=2))
