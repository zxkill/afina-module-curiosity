# -*- coding: utf-8 -*-
"""AFINA-004 part 4.6: Athena writes a spec, Kotlin code and tests, then builds
a test module in an isolated stand against the original Core SDK.

The stand contains only a copy of module-build, the SDK classes.jar snapshot,
the Gradle wrapper and generated sources. It never receives signing keys, the
working Core source tree or access to the owner's repositories. The produced
module.zip is intentionally unsigned: only the owner can install/approve.
"""
import argparse, hashlib, json, os, shutil, subprocess, sys, time, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent

SPEC_MD = """# ТЗ Афины: модуль `experiment_audit` 0.1.0

## Проблема
После реального синтетического опыта исходы попыток нужно сводить в понятную
сводку без ручного пересчёта. Модуль-пример `experiments` 0.1.0 считает только
список исходов, не различает пустой ввод и не имеет отдельной проверки отказа
в доступе для облака.

## Ожидаемое поведение
1. Инструмент `experiment_audit_summary` принимает строку `outcomes` со списком
   исходов через `,`, `;` или перенос строки.
2. Пустой список явно сообщает: «Нет данных опытов: сравнивать нечего.» и
   возвращает `total=0`.
3. Поддерживаются исходы `success`/`подтверждено`, `falsified`/`опровергнуто`,
   `insufficient_data`/`недостаточно_данных`, `execution_failure`/`сбой`;
   неизвестные значения считаются отдельной категорией `unknown`, не теряются.
4. Доступ разрешён только авторизованному локальному владельцу:
   без пользователя — `user_required`, для облачной цели — `local_only`.
5. Никаких личных данных, сети, файлов и фоновых действий модуль не использует.

## Критерии успеха
- JVM-тесты проходят для пустого ввода, смешанных исходов, русских синонимов,
  неизвестных значений и обоих отказов в доступе.
- DEX собирается против SDK Core 0.7.32 (`apiVersion`/`sdkVersion` 1).
- Артефакт `module.zip` содержит `manifest.json` и `classes.dex`; подпись
  официальным ключом не запрашивается и не выполняется.
"""

KOTLIN_SOURCE = '''package dev.afina.modules.experiment_audit

import dev.afina.core.integrations.BuiltinModule
import dev.afina.core.integrations.ModuleFactory
import dev.afina.core.integrations.ModuleHost
import dev.afina.core.integrations.ModuleManifest
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolCallResult
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.stringArg
import dev.afina.core.model.PermissionDecision
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class OutcomeAuditStats(
    val total: Int,
    val confirmed: Int,
    val falsified: Int,
    val insufficient: Int,
    val executionFailure: Int,
    val unknown: Int,
) {
    fun text(): String = if (total == 0) "Нет данных опытов: сравнивать нечего."
    else "Опытов: $total; подтверждено $confirmed, опровергнуто $falsified, недостаточно данных $insufficient, сбой выполнения $executionFailure, неизвестно $unknown."
}

object OutcomeAudit {
    fun summarize(outcomes: String): OutcomeAuditStats {
        var confirmed = 0
        var falsified = 0
        var insufficient = 0
        var failure = 0
        var unknown = 0
        for (raw in outcomes.split(',', ';', '\\n').map { it.trim().lowercase() }.filter { it.isNotBlank() }) {
            when (raw) {
                "success", "подтверждено" -> confirmed++
                "falsified", "опровергнуто" -> falsified++
                "insufficient_data", "недостаточно_данных" -> insufficient++
                "execution_failure", "сбой" -> failure++
                else -> unknown++
            }
        }
        return OutcomeAuditStats(confirmed + falsified + insufficient + failure + unknown,
            confirmed, falsified, insufficient, failure, unknown)
    }
}

/** Pure access policy so refusal cases are testable without a host. */
object AccessPolicy {
    fun denyReason(userId: String?, cloudTarget: Boolean): String? = when {
        userId == null -> "user_required"
        cloudTarget -> "local_only"
        else -> null
    }
}

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = AuditModule(manifest)
}

private class AuditModule(override val manifest: ModuleManifest) : BuiltinModule {
    override suspend fun authorize(context: ToolCallContext, tool: ToolManifest): PermissionDecision? {
        AccessPolicy.denyReason(context.userId, context.cloudTarget)?.let { return PermissionDecision(false, reason = it) }
        return null
    }

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        if (tool.name != "experiment_audit_summary") return ToolCallResult.failure("unknown_tool", "Неизвестный инструмент.")
        val stats = OutcomeAudit.summarize(context.args.stringArg("outcomes").orEmpty())
        return ToolCallResult(true, stats.text(), buildJsonObject {
            put("total", stats.total); put("confirmed", stats.confirmed); put("falsified", stats.falsified)
            put("insufficient", stats.insufficient); put("executionFailure", stats.executionFailure)
            put("unknown", stats.unknown)
        })
    }
}
'''

KOTLIN_TEST = '''package dev.afina.modules.experiment_audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutcomeAuditTest {
    @Test fun emptyInputReportsNoData() {
        val s = OutcomeAudit.summarize("")
        assertEquals(0, s.total)
        assertEquals("Нет данных опытов: сравнивать нечего.", s.text())
        assertEquals(0, OutcomeAudit.summarize(" , ; \\n ").total)
    }

    @Test fun mixedOutcomesAndRussianAliasesAreCounted() {
        val s = OutcomeAudit.summarize("success; подтверждено, falsified\\nопровергнуто, insufficient_data, недостаточно_данных, execution_failure, сбой, странный")
        assertEquals(9, s.total)
        assertEquals(2, s.confirmed)
        assertEquals(2, s.falsified)
        assertEquals(2, s.insufficient)
        assertEquals(2, s.executionFailure)
        assertEquals(1, s.unknown)
        assertEquals(true, s.text().contains("Опытов: 9"))
    }

    @Test fun accessDeniedForAnonymousAndCloudAndAllowedLocally() {
        assertEquals("user_required", AccessPolicy.denyReason(null, false))
        assertEquals("local_only", AccessPolicy.denyReason("owner", true))
        assertNull(AccessPolicy.denyReason("owner", false))
    }
}
'''

MANIFEST = {
    "manifestVersion": 1, "apiVersion": 1, "id": "experiment_audit", "name": "Аудит опытов",
    "version": "0.1.0", "author": "Афина (лаборатория)", "type": "dex", "category": "lab",
    "description": "Сводка исходов опытов с пустым вводом, русскими синонимами и отказом в доступе; собрана Афиной в изолированном стенде.",
    "official": False, "sdkVersion": 1, "minServerVersion": "0.7.32",
    "entryPoint": "dev.afina.modules.experiment_audit.EntryPoint", "defaultEnabled": False, "requiresUser": True,
    "permissions": ["experiment_audit.read"],
    "tools": [{
        "name": "experiment_audit_summary", "title": "Сводка опытов",
        "description": "Свести исходы опытов в счётчики; пустой список явно сообщает об отсутствии данных; доступ только локальному владельцу.",
        "timeoutMs": 5000, "permissions": ["experiment_audit.read"], "confirmation": "never",
        "args": {"type": "object", "properties": {"outcomes": {"type": "string"}}, "required": []},
    }],
    "intents": {}, "triggers": [], "widgets": [],
}


def sha256_bytes(b):
    return hashlib.sha256(b).hexdigest()


def sha256_file(p):
    return sha256_bytes(Path(p).read_bytes())


def run(cmd, cwd, env):
    p = subprocess.run(cmd, cwd=str(cwd), env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    return p.returncode, p.stdout


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = Path(args.out) if args.out else HERE / "runs" / ("module-" + stamp)
    out.mkdir(parents=True, exist_ok=True)
    work = out / "stand"
    if work.exists():
        shutil.rmtree(work)
    (work / "sdk").mkdir(parents=True)
    (work / "module-build").mkdir(parents=True)
    (work / "gradle" / "wrapper").mkdir(parents=True)
    (work / "module" / "src" / "main" / "kotlin" / "dev" / "afina" / "modules" / "experiment_audit").mkdir(parents=True)
    (work / "module" / "src" / "test" / "kotlin" / "dev" / "afina" / "modules" / "experiment_audit").mkdir(parents=True)

    core = ROOT / "afina-core"
    sdk_src = core / "source/android/app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"
    if not sdk_src.is_file():
        raise SystemExit("Core SDK jar missing; build Core first")
    shutil.copy2(sdk_src, work / "sdk" / "classes.jar")
    for name in ("build.gradle.kts", "settings.gradle.kts"):
        shutil.copy2(core / "scripts/module-build" / name, work / "module-build" / name)
    src_android = core / "source/android"
    shutil.copy2(src_android / "gradlew.bat", work / "gradlew.bat")
    if (src_android / "gradlew").is_file():
        shutil.copy2(src_android / "gradlew", work / "gradlew")
    for name in ("gradle-wrapper.jar", "gradle-wrapper.properties"):
        shutil.copy2(src_android / "gradle/wrapper" / name, work / "gradle/wrapper" / name)

    module_dir = work / "module"
    (module_dir / "src/main/kotlin/dev/afina/modules/experiment_audit/EntryPoint.kt").write_text(KOTLIN_SOURCE, encoding="utf-8")
    (module_dir / "src/test/kotlin/dev/afina/modules/experiment_audit/OutcomeAuditTest.kt").write_text(KOTLIN_TEST, encoding="utf-8")
    (out / "spec.md").write_text(SPEC_MD, encoding="utf-8")
    (out / "EntryPoint.kt").write_text(KOTLIN_SOURCE, encoding="utf-8")
    (out / "OutcomeAuditTest.kt").write_text(KOTLIN_TEST, encoding="utf-8")
    manifest = dict(MANIFEST)
    manifest["dexSha256"] = "0" * 64
    (module_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    # Isolated environment: no signing secrets, offline Gradle, toolchains read-only,
    # Android user home inside the stand so no personal key store is touched.
    env = dict(os.environ)
    for key in list(env):
        if key.startswith("AFINA_"):
            env.pop(key, None)
    env["GRADLE_OPTS"] = "-Dorg.gradle.daemon=false"
    env["ANDROID_USER_HOME"] = str(work / ".android")
    if "JAVA_HOME" not in env:
        env["JAVA_HOME"] = r"C:\Program Files\Android\Android Studio\jbr"
    if "ANDROID_HOME" not in env:
        env["ANDROID_HOME"] = str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk")

    cmd = [str(work / "gradlew.bat"), "--offline", "--no-daemon", "-p", str(work / "module-build"),
           f"-PmoduleDir={module_dir}", f"-PcoreSdk={work / 'sdk' / 'classes.jar'}",
           "-PbuildToolsVersion=37.0.0", "test", "moduleDex"]
    rc, log = run(cmd, work, env)
    (out / "build.log").write_text(log, encoding="utf-8")
    if rc != 0:
        print(log[-4000:])
        raise SystemExit("module build failed rc=%s" % rc)
    dex = module_dir / "build/dex/classes.dex"
    if not dex.is_file():
        raise SystemExit("classes.dex missing after build")
    dex_sha = sha256_file(dex)
    manifest["dexSha256"] = dex_sha
    manifest_text = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    (module_dir / "manifest.json").write_text(manifest_text, encoding="utf-8")
    (out / "manifest.json").write_text(manifest_text, encoding="utf-8")
    shutil.copy2(dex, out / "classes.dex")

    # Parse JUnit XML results.
    tests = []
    failed = 0
    for xml in sorted((module_dir / "build/test-results/test").glob("TEST-*.xml")):
        import xml.etree.ElementTree as ET
        root = ET.parse(xml).getroot()
        for tc in root.findall("testcase"):
            bad = tc.find("failure") is not None or tc.find("error") is not None
            if bad:
                failed += 1
            tests.append({"class": tc.attrib.get("classname", ""), "name": tc.attrib.get("name", ""), "passed": not bad})
    passed = sum(1 for t in tests if t["passed"])
    if passed <= 0 or failed != 0:
        raise SystemExit("tests did not pass: %s/%s" % (passed, failed))

    artifact = out / "module.zip"
    with zipfile.ZipFile(artifact, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("manifest.json", manifest_text)
        z.write(dex, "classes.dex")
    artifact_sha = sha256_file(artifact)
    report = {
        "passed": passed, "failed": failed, "artifactSha256": artifact_sha,
        "tests": [t["name"] for t in tests], "suite": "OutcomeAuditTest",
        "sdk": {"coreVersion": "0.7.32", "sourceCommit": "ee486ff",
                "classesJarSha256": sha256_file(work / "sdk/classes.jar")},
        "artifact": {"moduleId": "experiment_audit", "version": "0.1.0", "dexSha256": dex_sha, "zipSha256": artifact_sha},
        "isolation": {"network": "offline", "secretsPresent": False, "signed": False,
                      "note": "unsigned lab artifact; official module signing key was not available or used"},
    }
    (out / "test-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    # Keep the generated stand artifacts minimal: source/spec/zip/report are in out; remove temp stand to avoid repo bloat.
    shutil.rmtree(work, ignore_errors=True)
    summary = {"out": str(out), "artifactSha256": artifact_sha, "passed": passed, "failed": failed,
               "artifact": str(artifact), "testReport": str(out / "test-report.json"),
               "spec": str(out / "spec.md")}
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    main()
