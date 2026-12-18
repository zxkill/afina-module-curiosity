# -*- coding: utf-8 -*-
"""Compile and run the StopPhrase behavior harness against a compiled Core classes.jar."""
import base64, json, os, subprocess, tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent


def find_kotlin_stdlib():
    base = Path.home() / ".gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib"
    hits = sorted(base.rglob("kotlin-stdlib-1.9*.jar"))
    if not hits:
        raise RuntimeError("kotlin-stdlib jar not found in Gradle cache")
    return str(hits[-1])


def evaluate(classes_jar, cases_path, java_home=None, work_dir=None):
    java_home = java_home or os.environ.get("JAVA_HOME") or r"C:\Program Files\Android\Android Studio\jbr"
    work = Path(work_dir or tempfile.mkdtemp(prefix="afina-stop-eval-"))
    work.mkdir(parents=True, exist_ok=True)
    java = Path(java_home) / "bin/java.exe"
    javac = Path(java_home) / "bin/javac.exe"
    cp = ";".join([str(classes_jar), find_kotlin_stdlib()])
    r = subprocess.run([str(javac), "-cp", cp, "-d", str(work), str(HERE / "harness/StopPhraseEval.java")],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        raise RuntimeError("harness compile failed: " + r.stdout)
    data = json.loads(Path(cases_path).read_text(encoding="utf-8"))
    lines = []
    for c in data["cases"]:
        tr = base64.b64encode(c["transcript"].encode("utf-8")).decode("ascii")
        ans = base64.b64encode(c.get("answer", "").encode("utf-8")).decode("ascii")
        lines.append(f"{c['id']}\t{tr}\t{ans}")
    p = subprocess.run([str(java), "-cp", str(work) + ";" + cp, "StopPhraseEval"],
                       input="\n".join(lines) + "\n", stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8")
    if p.returncode != 0:
        raise RuntimeError("harness run failed: " + p.stderr[:1000])
    got = {}
    for line in p.stdout.splitlines():
        if "\t" in line:
            i, v = line.split("\t", 1)
            got[i] = (v.strip() == "true")
    rows = []
    tp = fp = tn = fn = 0
    for c in data["cases"]:
        actual = got.get(c["id"], False)
        expected = bool(c["expected"])
        ok = actual == expected
        if expected and actual: tp += 1
        elif not expected and actual: fp += 1
        elif not expected and not actual: tn += 1
        else: fn += 1
        rows.append({"id": c["id"], "group": c.get("group", ""), "expected": expected, "actual": actual, "ok": ok})
    return {
        "total": len(rows), "passed": tp + tn, "failed": fp + fn,
        "truePositives": tp, "falsePositives": fp, "trueNegatives": tn, "falseNegatives": fn,
        "cases": rows,
    }
