import dev.afina.modules.curiosity.*;
import kotlin.Pair;
import kotlin.jvm.functions.Function0;
import kotlinx.serialization.KSerializer;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fresh hidden service/reanalysis runner for section 22 (final jar). */
public class Stage22HiddenServiceRunner {
    static class MemoryStore implements CuriosityStore {
        final Map<String, CuriosityState> byUser = new HashMap<>();
        public CuriosityState load(String userId) { return byUser.computeIfAbsent(userId, k -> new CuriosityState()); }
        public void save(String userId, CuriosityState state) { byUser.put(userId, state); }
    }

    static void require(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAILED: " + name);
    }
    static JsonObject loadCase(JsonObject root, String id) {
        return (JsonObject) ((JsonObject) root.get(id)).get("result");
    }
    static ExperimentAudit audit(JsonObject result) {
        return ExperimentEvaluator.INSTANCE.audit(result, "hidden-section22", "{}");
    }
    static String newTopic(CuriosityService svc, String user, String title, long now) {
        Pair<CuriosityResult, InterestTopic> tp = svc.createTopic(user, title, "free_choice",
                "", "", now, false, "", "", title + "?", "motivation", "initial hypothesis", "initial criterion", "stop", "resume",
                false, "", "", "", "", "");
        require(tp.getFirst().getOk() && tp.getSecond() != null, "createTopic " + title);
        return tp.getSecond().getId();
    }
    static String newProject(CuriosityService svc, String user, String tid, String q, long now) {
        Pair<CuriosityResult, ResearchProject> pp = svc.createProject(user, tid, q, "motivation",
                "initial hypothesis", "initial criterion", "stop", "afina", now);
        require(pp.getFirst().getOk() && pp.getSecond() != null, "createProject " + q);
        return pp.getSecond().getId();
    }
    static String newAttempt(CuriosityService svc, String user, String pid, String key, long now) {
        Pair<CuriosityResult, ResearchAttempt> ap = svc.startAttempt(user, pid, "step " + key,
                java.util.Collections.emptyList(), 20, "python hidden22.py", 1, 256, 30, 32, key, now,
                "", "", "");
        require(ap.getFirst().getOk() && ap.getSecond() != null, "startAttempt " + key);
        return ap.getSecond().getId();
    }
    @SuppressWarnings("unchecked")
    static Map<String, Object> attemptView(Map<String, Object> explain) {
        List<?> list = (List<?>) explain.get("attempts");
        return (Map<String, Object>) list.get(0);
    }
    @SuppressWarnings("unchecked")
    static void requireNoVisibleKind(CuriosityService svc, String user, String pid,
                                     String... kinds) {
        List<JournalEntry> entries = svc.projectJournal(user, pid);
        for (JournalEntry e : entries) {
            for (String k : kinds) require(!e.getKind().equals(k), "journal must not expose " + k + ": " + e.getText());
        }
    }

    public static void main(String[] args) throws Exception {
        JsonObject root = (JsonObject) Json.Default.parseToJsonElement(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
        ExperimentAudit good = audit(loadCase(root, "valid_positive"));
        ExperimentAudit derived = audit(loadCase(root, "valid_derived"));
        ExperimentAudit neg = audit(loadCase(root, "honest_falsified"));
        ExperimentAudit conflict = audit(loadCase(root, "conflict_metric_rate_candidate"));
        require(good.getCanConfirm() && good.getPublishable() && Boolean.TRUE.equals(good.getCriterionPassed()), "good prefix");
        require(derived.getCanConfirm() && derived.getPublishable(), "derived prefix");
        require(!neg.getCanConfirm() && neg.getPublishable() && Boolean.FALSE.equals(neg.getCriterionPassed()), "neg prefix");
        require(conflict.getConflictDetected() && !conflict.getPublishable() && conflict.getCriterionPassed() == null, "conflict prefix");

        final long[] clock = {1_808_000_000_000L};
        MemoryStore store = new MemoryStore();
        CuriosityService svc = new CuriosityService(store, new Function0<Long>() { public Long invoke() { return clock[0]; } });
        String user = "hidden_s22_user";
        long now = clock[0];
        require(svc.configureLab(user, true, true, 2, 512, 60, 128, 200, false, false, now).getOk(), "configureLab");

        // 1) Raw record with conclusion-laden observation stays neutral, silent and hidden in explain.
        String tid = newTopic(svc, user, "Hidden22 raw", now);
        String pid = newProject(svc, user, tid, "Can raw claims be trusted before audit?", now);
        String aid = newAttempt(svc, user, pid, "h22_main", now);
        CuriosityResult raw = svc.recordAttemptOutcome(user, pid, aid, "success",
                "Гипотеза подтверждена и опровергнута", "", null, null, null, now, null);
        require(raw.getOk() && raw.getMessage().contains("ожидает") && !raw.getMessage().contains("подтверждено"), "raw neutral message");
        require(svc.sharePayload(user, pid, now + 1) == null && svc.shouldShareUpdate(user, pid, now + 1) == null, "raw silent");
        Map<String, Object> exRaw = svc.explainPosition(user, pid);
        require("".equals(exRaw.get("lastAnalysisDecision")) && Boolean.FALSE.equals(exRaw.get("lastAnalysisPublishable")), "raw explain open");
        Map<String, Object> attRaw = attemptView(exRaw);
        require("Сырой результат ожидает проверенного анализа Афины.".equals(attRaw.get("observation")), "raw observation hidden: " + attRaw.get("observation"));
        require(svc.journalDigest(user, tid, now + 1) == null, "raw digest silent");
        requireNoVisibleKind(svc, user, pid, "analysis", "hypothesis_changed", "conclusion");

        // 2) Conflicting revise / close_inconclusive cannot change hypothesis or close; explain/journal hide them.
        Pair<CuriosityResult, ResearchProject> badRev = svc.recordAnalysis(user, pid, aid, "conflict review",
                "опровергнуто по противоречивым данным", "revise_hypothesis", "unreliable hypothesis", "next step",
                now + 2, conflict, "{\"flaws\":[\"counter conflict\"]}");
        require(badRev.getFirst().getOk(), "conflicting revise recorded for review");
        require("needs_more_data".equals(badRev.getSecond().getAttempts().get(0).getAnalysisDecision()), "conflicting revise coerced open");
        require("initial hypothesis".equals(badRev.getSecond().getHypothesis()) && badRev.getSecond().getHypothesisVersion() == 1, "conflicting revise keeps hypothesis");
        require(svc.sharePayload(user, pid, now + 3) == null, "conflict revision silent");
        Map<String, Object> exBad = svc.explainPosition(user, pid);
        require("".equals(exBad.get("lastAnalysisDecision")) && Boolean.TRUE.equals(exBad.get("lastAnalysisUnverified")), "conflict explain unverified");
        requireNoVisibleKind(svc, user, pid, "analysis", "hypothesis_changed", "conclusion");
        require(svc.journalDigest(user, tid, now + 3) == null, "conflict digest silent");
        Pair<CuriosityResult, ResearchProject> badClose = svc.recordAnalysis(user, pid, aid, "conflict close",
                "закрыть по конфликту", "close_inconclusive", null, "next", now + 4, conflict, "{}");
        require(badClose.getFirst().getOk() && "active".equals(badClose.getSecond().getStatus()), "conflicting close stays active");
        require("needs_more_data".equals(badClose.getSecond().getAttempts().get(0).getAnalysisDecision()), "conflicting close coerced open");
        require(svc.recordAnalysis(user, pid, aid, "x", "obs", "confirm", null, "n", now + 5, conflict, "{}").getFirst().getErrorCode().equals("confirm_not_supported"), "conflict confirm rejected");
        require(svc.recordAnalysis(user, pid, aid, "x", "obs", "close_falsified", null, "n", now + 6, conflict, "{}").getFirst().getErrorCode().equals("falsification_not_supported"), "conflict close_falsified rejected");

        // 3) Honest partial revision is stored/shared with verified part and limitations; saves publication signatures.
        String review = "{\"decision\":\"revise_hypothesis\",\"verifiedPart\":\"recall_beta=0.8 < 0.9 on 50 positives\",\"flaws\":[\"latency only on 40 tp\"]}";
        Pair<CuriosityResult, ResearchProject> rev = svc.recordAnalysis(user, pid, aid, "criterion failed",
                "recall_beta 0.8 < 0.9; fpr criterion met.", "revise_hypothesis", "revised hypothesis v2",
                "collect new holdout", now + 7, neg, review);
        require(rev.getFirst().getOk() && rev.getSecond().getHypothesisVersion() == 2, "honest partial revision accepted");
        require("revised hypothesis v2".equals(rev.getSecond().getHypothesis()), "hypothesis v2 applied");
        Map<String, String> pay = svc.sharePayload(user, pid, now + 8);
        require(pay != null, "honest partial revision shared");
        require(pay.get("text").contains("Проверено: recall_beta=0.8 < 0.9 on 50 positives"), "share verifiedPart: " + pay.get("text"));
        require(pay.get("text").contains("Ограничения: latency only on 40 tp"), "share flaws");
        require(pay.get("diaryContent").startsWith("гипотеза пересмотрена по результату проверки."), "diary label first: " + pay.get("diaryContent"));
        require(pay.get("diaryContent").contains("Проверено: recall_beta=0.8 < 0.9 on 50 positives"), "diary verified part");
        require(pay.get("initiativeReason").contains("Ограничения: latency only on 40 tp"), "initiative limitations");
        require(svc.markUpdateShared(user, pid, now + 8, "dsig1", "isig1") != null, "mark shared with signatures");
        ResearchAttempt marked = svc.project(user, pid).getAttempts().get(0);
        require("dsig1".equals(marked.getPublishedDiarySignature()) && "isig1".equals(marked.getPublishedInitiativeSignature()), "publication signatures stored");
        require(svc.sharePayload(user, pid, now + 9) == null, "silence after marked shared");

        // 4) Correcting the same decision to a conflicting open analysis rolls back hypothesis, hides analysis/publication.
        Pair<CuriosityResult, ResearchProject> corrected = svc.recordAnalysis(user, pid, aid, "reanalysis",
                "данные противоречивы", "needs_more_data", "must not apply", "recheck counters",
                now + 10, conflict, "{\"flaws\":[\"contradiction\"]}");
        require(corrected.getFirst().getOk(), "correction accepted");
        ResearchProject afterCorr = corrected.getSecond();
        require("initial hypothesis".equals(afterCorr.getHypothesis()) && afterCorr.getHypothesisVersion() == 1, "correction rolls hypothesis back");
        require(afterCorr.getRevisions().stream().filter(r -> r.getStatus().equals("active")).count() == 1 &&
                afterCorr.getRevisions().stream().filter(r -> r.getStatus().equals("active")).findFirst().get().getVersion() == 1, "active revision v1");
        require(afterCorr.getRevisions().stream().anyMatch(r -> r.getVersion() == 2 && r.getStatus().equals("superseded")), "v2 superseded retained");
        require(svc.sharePayload(user, pid, now + 11) == null, "corrected contradiction silent");
        Map<String, Object> exCorr = svc.explainPosition(user, pid);
        require("initial hypothesis".equals(exCorr.get("currentHypothesis")) && "".equals(exCorr.get("lastAnalysisDecision")) &&
                Boolean.TRUE.equals(exCorr.get("lastAnalysisUnverified")), "corrected explain unverified/open");
        Map<String, Object> attCorr = attemptView(exCorr);
        require("Сырой результат ожидает проверенного анализа Афины.".equals(attCorr.get("observation")), "corrected observation hidden");
        requireNoVisibleKind(svc, user, pid, "analysis", "hypothesis_changed", "conclusion");
        require(svc.journalDigest(user, tid, now + 11) == null, "corrected digest silent");
        require(svc.clearAttemptPublication(user, pid, aid, now + 12), "clear stale signatures");
        require(svc.project(user, pid).getAttempts().get(0).getPublishedDiarySignature().isEmpty(), "signatures cleared");

        // 5) Confirm then reanalyze to honest close_falsified then open caveat; conclusion/status transitions clean.
        Pair<CuriosityResult, ResearchProject> conf = svc.recordAnalysis(user, pid, aid, "verified", "verified derived drop",
                "confirm", null, "close thresholds", now + 13, derived, "{\"flaws\":[\"synthetic only\"]}");
        require(conf.getFirst().getOk(), "confirm on fresh hidden valid case accepted");
        Map<String, String> confPay = svc.sharePayload(user, pid, now + 14);
        require(confPay != null && confPay.get("text").contains("подтверждено") && confPay.get("diaryContent").startsWith("подтверждено."), "confirm shared label");
        require(svc.markUpdateShared(user, pid, now + 14, "dsig2", "isig2") != null, "mark confirm shared");
        require(svc.sharePayload(user, pid, now + 15) == null, "confirm silence after shared");

        Pair<CuriosityResult, ResearchProject> closed = svc.recordAnalysis(user, pid, aid, "refuted",
                "recall_beta 0.8 < 0.9; fpr criterion met.", "close_falsified", null, "check new threshold",
                now + 16, neg, "{\"verifiedPart\":\"recall_beta=0.8 < 0.9\",\"flaws\":[\"one seed\"]}");
        require(closed.getFirst().getOk() && "falsified".equals(closed.getSecond().getStatus()), "close_falsified accepted");
        require(closed.getSecond().getAttempts().get(0).getAnalysisDecision().equals("close_falsified"), "stored close_falsified");
        Map<String, String> closePay = svc.sharePayload(user, pid, now + 17);
        require(closePay != null && closePay.get("text").contains("опровергнуто") && !closePay.get("text").contains("подтверждено"), "close_falsified label");
        require(closePay.get("diaryContent").startsWith("опровергнуто."), "close_falsified diary label first");
        require(closePay.get("text").contains("Проверено: recall_beta=0.8 < 0.9"), "close verified part kept");
        require(svc.markUpdateShared(user, pid, now + 17, "dsig3", "isig3") != null, "mark close shared");
        require(svc.sharePayload(user, pid, now + 18) == null, "close silence after shared");
        require(svc.projectJournal(user, pid).stream().anyMatch(e -> e.getKind().equals("conclusion")), "conclusion journal present");
        // Earlier confirm signatures were preserved on attempt, check old 3-arg overload binary compatibility was exercised here:
        require(svc.markUpdateShared(user, pid, now + 18) != null, "legacy 3-arg markUpdateShared overload still works");
        require(svc.clearAttemptPublication(user, pid, aid, now + 19), "clear again");

        Pair<CuriosityResult, ResearchProject> reopened = svc.recordAnalysis(user, pid, aid, "reopened",
                "данных недостаточно для вывода по вопросу.", "needs_more_data", "ignored replacement", "collect repeats",
                now + 20, neg, "{\"verifiedPart\":\"fpr_beta criterion held\",\"flaws\":[\"no repeats\"]}");
        require(reopened.getFirst().getOk() && "active".equals(reopened.getSecond().getStatus()), "needs_more_data reopens project");
        require(reopened.getSecond().getConclusion().isEmpty(), "conclusion cleared");
        requireNoVisibleKind(svc, user, pid, "conclusion", "hypothesis_changed");
        require(reopened.getSecond().getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"), "open decision stored");
        Map<String, String> openPay = svc.sharePayload(user, pid, now + 21);
        require(openPay != null && openPay.get("text").contains("недостаточно оснований") && !openPay.get("text").contains("опровергнуто"), "open caveat label");
        require(openPay.get("text").contains("Проверено: fpr_beta criterion held") && openPay.get("text").contains("Ограничения: no repeats"), "open keeps verified/limits");
        require(openPay.get("diaryContent").startsWith("недостаточно оснований для вывода по исходному вопросу."), "open diary label first");
        require(svc.markUpdateShared(user, pid, now + 21, "dsig4", "isig4") != null, "mark open shared");
        require(svc.sharePayload(user, pid, now + 22) == null, "open silence after shared");
        Map<String, Object> exOpen = svc.explainPosition(user, pid);
        require("needs_more_data".equals(exOpen.get("lastAnalysisDecision")) && Boolean.TRUE.equals(exOpen.get("lastAnalysisPublishable")) &&
                "fpr_beta criterion held".equals(exOpen.get("lastAnalysisVerifiedPart")), "open explain fields");
        require(svc.projectJournal(user, pid).stream().anyMatch(e -> e.getKind().equals("analysis")), "visible analysis journal");

        // 6) Legacy schema (strip audit_schema=3) is non-displayable/silent after decode/reopen.
        CuriosityState st = store.load(user);
        KSerializer<CuriosityState> ser = CuriosityState.Companion.serializer();
        String encoded = Json.Default.encodeToString(ser, st);
        String stripped = encoded.replace("\\\"audit_schema\\\":3,", "");
        require(stripped.length() < encoded.length(), "schema3 marker present in encoded state");
        CuriosityState legacy = Json.Default.decodeFromString(ser, stripped);
        store.byUser.put(user, legacy);
        CuriosityService svcLegacy = new CuriosityService(store, new Function0<Long>() { public Long invoke() { return clock[0]; } });
        require(svcLegacy.sharePayload(user, pid, now + 23) == null, "legacy state share silent");
        require(svcLegacy.shouldShareUpdate(user, pid, now + 23) == null, "legacy shouldShare silent");
        Map<String, Object> exLegacy = svcLegacy.explainPosition(user, pid);
        require("".equals(exLegacy.get("lastAnalysisDecision")) && Boolean.TRUE.equals(exLegacy.get("lastAnalysisUnverified")) &&
                Boolean.FALSE.equals(exLegacy.get("lastAnalysisPublishable")), "legacy explain hidden/unverified");
        requireNoVisibleKind(svcLegacy, user, pid, "analysis", "conclusion");
        require(svcLegacy.journalDigest(user, tid, now + 23) == null, "legacy digest silent");
        Map<String, Object> attLegacy = attemptView(exLegacy);
        require("Сырой результат ожидает проверенного анализа Афины.".equals(attLegacy.get("observation")), "legacy raw observation hidden");

        // 7) Fresh hidden examples re-run audit deterministic and source counts consistent (independent recalculation check).
        require(Math.abs(good.getVerifiedMetrics().get("fpr_alpha") - 4.0 / 80.0) < 1e-12, "independent fpr_alpha");
        require(Math.abs(neg.getVerifiedMetrics().get("recall_beta") - 40.0 / 50.0) < 1e-12, "independent recall_beta");

        System.out.println("{\"ok\":true,\"rawNeutral\":true,\"conflictReviseCoerced\":true,\"conflictCloseCoerced\":true," +
                "\"honestRevisionVerifiedNote\":true,\"correctionRollback\":true,\"confirmNoStale\":true," +
                "\"closeFalsifiedTransition\":true,\"openCaveatReopen\":true,\"legacySchema3Blocked\":true," +
                "\"signatureCleared\":true,\"legacyMarkUpdateOverload\":true,\"independentRecalc\":true}");
    }
}
