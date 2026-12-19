import dev.afina.modules.curiosity.*;
import kotlin.Pair;
import kotlin.jvm.functions.Function0;
import kotlinx.serialization.KSerializer;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Independent section-24 service/reanalysis/owner-visibility runner on fresh hidden cases. */
public class Stage24HiddenServiceRunner {
    static class JsonStore implements CuriosityStore {
        final Map<String, String> rows = new HashMap<>();
        final KSerializer<CuriosityState> ser = CuriosityState.Companion.serializer();
        public CuriosityState load(String userId) {
            String raw = rows.get(userId);
            if (raw == null) return new CuriosityState();
            try { return Json.Default.decodeFromString(ser, raw); }
            catch (Exception e) { throw new RuntimeException("decode failed: " + e, e); }
        }
        public void save(String userId, CuriosityState state) {
            rows.put(userId, Json.Default.encodeToString(ser, state));
        }
    }

    static int checks = 0;
    static void require(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAILED: " + name);
        checks++;
    }
    static boolean near(double a, double b) { return Math.abs(a - b) <= 1e-9; }
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(" ");
            else sb.append(c);
        }
        return sb.toString();
    }
    static String text(Map<String, String> m, String k) {
        return m == null ? "" : String.valueOf(m.get(k));
    }
    static ExperimentAudit audit(JsonObject root, String id) {
        JsonObject result = (JsonObject) root.get(id);
        return ExperimentEvaluator.INSTANCE.audit(result, "hidden-section24-service", "{}");
    }
    static String createTopic(CuriosityService svc, String user, String title, long now) {
        Pair<CuriosityResult, InterestTopic> tp = svc.createTopic(user, title, "free_choice",
                "", "", now, false, "", "", title + "?", "motivation",
                "исходная гипотеза", "исходный критерий", "стоп", "продолжить",
                false, "", "", "", "", "");
        require(tp.getFirst().getOk() && tp.getSecond() != null, "createTopic " + title + ": " + tp.getFirst().getMessage());
        return tp.getSecond().getId();
    }
    static String createProject(CuriosityService svc, String user, String tid, String q, long now) {
        Pair<CuriosityResult, ResearchProject> pp = svc.createProject(user, tid, q, "motivation",
                "исходная гипотеза", "исходный критерий", "стоп", "afina", now);
        require(pp.getFirst().getOk() && pp.getSecond() != null, "createProject " + q + ": " + pp.getFirst().getMessage());
        return pp.getSecond().getId();
    }
    static String createAttempt(CuriosityService svc, String user, String pid, String key, long now) {
        Pair<CuriosityResult, ResearchAttempt> ap = svc.startAttempt(user, pid, "шаг " + key,
                Collections.emptyList(), 20, "python hidden24.py", 1, 256, 30, 32, key, now,
                "", "", "");
        require(ap.getFirst().getOk() && ap.getSecond() != null, "startAttempt " + key + ": " + ap.getFirst().getMessage());
        return ap.getSecond().getId();
    }
    static void configure(CuriosityService svc, String user, long now) {
        require(svc.configureLab(user, true, true, 2, 512, 60, 128, 200, false, false, now).getOk(), "configureLab");
    }
    static void noVisible(CuriosityService svc, String user, String pid, String... kinds) {
        List<JournalEntry> entries = svc.projectJournal(user, pid);
        for (JournalEntry e : entries) {
            for (String k : kinds) require(!e.getKind().equals(k), "journal must not expose " + k + ": " + e.getText());
        }
    }
    @SuppressWarnings("unchecked")
    static Map<String, Object> attemptView(Map<String, Object> ex) {
        return ((List<Map<String, Object>>) ex.get("attempts")).get(0);
    }
    static CuriosityService fresh(JsonStore store, final long[] clock) {
        return new CuriosityService(store, new Function0<Long>() { public Long invoke() { return clock[0]; } });
    }

    public static void main(String[] args) throws Exception {
        try {
            JsonObject root = (JsonObject) Json.Default.parseToJsonElement(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
            ExperimentAudit valid = audit(root, "valid_confirm");
            ExperimentAudit honestNeg = audit(root, "honest_negative");
            ExperimentAudit malformedFactor = audit(root, "malformed_comma");
            ExperimentAudit malformedOffset = audit(root, "malformed_offset");
            ExperimentAudit conflictAlias = audit(root, "conflict_alias");

            // Audit preconditions, independently derived from raw counters.
            double northFpr = 8.0 / 50.0;
            double southFpr = 2.0 / 50.0;
            double threshold70 = 0.3 * northFpr;
            double threshold80 = 0.2 * northFpr;
            double reduction = (northFpr - southFpr) / northFpr;
            require(near(northFpr, 0.16) && near(southFpr, 0.04) && near(threshold70, 0.048) &&
                    near(threshold80, 0.032) && near(reduction, 0.75), "independent arithmetic");
            require(southFpr <= threshold70 && !(southFpr <= threshold80), "criterion boundary arithmetic");
            require(valid.getCanConfirm() && Boolean.TRUE.equals(valid.getCriterionPassed()) && valid.getPublishable() &&
                    valid.getDataBlockers().isEmpty() && valid.getRecommendedDecision().equals("confirm"), "valid audit prefix");
            require(near(valid.getVerifiedMetrics().get("fpr_north"), northFpr) &&
                    near(valid.getVerifiedMetrics().get("fpr_south"), southFpr) &&
                    near(valid.getVerifiedMetrics().get("recall_south"), 1.0) &&
                    near(valid.getVerifiedMetrics().get("lat_south"), 31.5), "valid audit recalculated metrics");
            require(!valid.getBlockers().stream().anyMatch(b -> b.startsWith("criterion_failed")), "valid audit has no failed criterion");
            require(!honestNeg.getCanConfirm() && Boolean.FALSE.equals(honestNeg.getCriterionPassed()) &&
                    honestNeg.getPublishable() && honestNeg.getDataBlockers().isEmpty() &&
                    honestNeg.getRecommendedDecision().equals("revise_hypothesis") &&
                    honestNeg.getBlockers().stream().anyMatch(b -> b.startsWith("criterion_failed:fpr_south")), "honest negative audit prefix");
            for (ExperimentAudit bad : new ExperimentAudit[]{malformedFactor, malformedOffset, conflictAlias}) {
                require(!bad.getCanConfirm() && !bad.getPublishable() && bad.getCriterionPassed() == null &&
                        !bad.getDataBlockers().isEmpty() && bad.getRecommendedDecision().equals("needs_more_data"),
                        "malformed audit must stay open/unpublishable: " + bad.getBlockers());
            }
            require(malformedFactor.getBlockers().contains("criterion_condition_invalid:fpr_south:factor:not_numeric"),
                    "malformed factor blocker: " + malformedFactor.getBlockers());
            require(malformedOffset.getBlockers().contains("criterion_condition_invalid:fpr_south:offset:not_numeric"),
                    "malformed offset blocker: " + malformedOffset.getBlockers());
            require(conflictAlias.getConflictDetected() &&
                    conflictAlias.getBlockers().contains("evidence_alias_conflict:criterion[0].factor:factor/fc"),
                    "conflict alias blocker: " + conflictAlias.getBlockers());

            final long t0 = 1_820_000_000_000L;
            final long[] clock = {t0};
            JsonStore store = new JsonStore();
            CuriosityService svc = fresh(store, clock);

            // ---------- Scenario A: factor "0,3" -> rejected confirm/refute -> open -> valid confirm -> malformed reanalysis
            String ua = "hidden24_a";
            configure(svc, ua, t0);
            String ta = createTopic(svc, ua, "Hidden24 numeric factor", t0);
            String pa = createProject(svc, ua, ta, "Подтверждается ли снижение FPR при пороге factor 0,3?", t0);
            String aa = createAttempt(svc, ua, pa, "factor_key", t0);
            CuriosityResult rawA = svc.recordAttemptOutcome(ua, pa, aa, "success",
                    "Сырой вывод: гипотеза подтверждена, FPR снижен на 75%", "", null, null, null, t0, null);
            require(rawA.getOk() && rawA.getMessage().contains("ожидает") && !rawA.getMessage().contains("подтверждено"),
                    "A raw outcome neutral: " + rawA.getMessage());
            require(svc.sharePayload(ua, pa, t0 + 1) == null && svc.shouldShareUpdate(ua, pa, t0 + 1) == null,
                    "A raw share silence");
            require(svc.journalDigest(ua, ta, t0 + 1) == null, "A raw diary silence");
            Map<String, Object> exRawA = svc.explainPosition(ua, pa);
            require("".equals(exRawA.get("lastAnalysisDecision")) && Boolean.FALSE.equals(exRawA.get("lastAnalysisPublishable")),
                    "A raw explain neutral");
            require("Сырой результат ожидает проверенного анализа Афины.".equals(attemptView(exRawA).get("observation")),
                    "A raw attempt observation hidden: " + attemptView(exRawA).get("observation"));
            noVisible(svc, ua, pa, "analysis", "hypothesis_changed", "conclusion");

            Pair<CuriosityResult, ResearchProject> aConfReject = svc.recordAnalysis(ua, pa, aa, "review",
                    "подтверждено по нечитаемому коэффициенту", "confirm", null, "close", t0 + 2, malformedFactor,
                    "{\"decision\":\"confirm\"}");
            require(!aConfReject.getFirst().getOk() && "confirm_not_supported".equals(aConfReject.getFirst().getErrorCode()),
                    "A malformed confirm rejected");
            Pair<CuriosityResult, ResearchProject> aRefReject = svc.recordAnalysis(ua, pa, aa, "review",
                    "опровергнуто по нечитаемому коэффициенту", "close_falsified", null, "close", t0 + 3, malformedFactor,
                    "{\"decision\":\"close_falsified\"}");
            require(!aRefReject.getFirst().getOk() && "falsification_not_supported".equals(aRefReject.getFirst().getErrorCode()),
                    "A malformed refute rejected");
            ResearchProject pA1 = svc.project(ua, pa);
            require(pA1.getStatus().equals("active") && pA1.getHypothesis().equals("исходная гипотеза") &&
                    pA1.getHypothesisVersion() == 1 && pA1.getAttempts().get(0).getAnalysisDecision().isEmpty(),
                    "A rejected confirm/refute leave no analysis trace");
            require(svc.sharePayload(ua, pa, t0 + 4) == null && svc.shouldShareUpdate(ua, pa, t0 + 4) == null &&
                    svc.journalDigest(ua, ta, t0 + 4) == null, "A rejected confirm/refute stay silent");
            noVisible(svc, ua, pa, "analysis", "hypothesis_changed", "conclusion");

            Pair<CuriosityResult, ResearchProject> aRev = svc.recordAnalysis(ua, pa, aa, "пересмотр",
                    "неверный вывод при нечитаемом коэффициенте", "revise_hypothesis", "ложная гипотеза v2", "шаг",
                    t0 + 5, malformedFactor, "{\"flaws\":[\"коэффициент 0,3 нечитаем\"]}");
            require(aRev.getFirst().getOk(), "A malformed revise recorded as open");
            ResearchProject pA2 = svc.project(ua, pa);
            require(pA2.getAttempts().get(0).getAnalysisDecision().equals("needs_more_data") &&
                    pA2.getHypothesis().equals("исходная гипотеза") && pA2.getHypothesisVersion() == 1 &&
                    pA2.getStatus().equals("active"), "A malformed revise coerced, hypothesis kept");
            require(svc.sharePayload(ua, pa, t0 + 6) == null && svc.shouldShareUpdate(ua, pa, t0 + 6) == null,
                    "A malformed revise silent");
            String aRevDigest = svc.journalDigest(ua, ta, t0 + 6);
            require(aRevDigest == null || (!aRevDigest.contains("подтверждено") && !aRevDigest.contains("опровергнуто")),
                    "A malformed revise diary has no false verdict: " + aRevDigest);
            Map<String, Object> exOpenA = svc.explainPosition(ua, pa);
            require("needs_more_data".equals(exOpenA.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exOpenA.get("lastAnalysisPublishable")) &&
                    !"confirm".equals(exOpenA.get("lastAnalysisDecision")), "A malformed revise explain open/unpublishable");
            noVisible(svc, ua, pa, "hypothesis_changed", "conclusion");

            Pair<CuriosityResult, ResearchProject> aCloseInv = svc.recordAnalysis(ua, pa, aa, "закрытие",
                    "неопределённо при нечитаемом коэффициенте", "close_inconclusive", null, "шаг",
                    t0 + 7, malformedFactor, "{}");
            require(aCloseInv.getFirst().getOk(), "A malformed close_inconclusive accepted as open");
            ResearchProject pA3 = svc.project(ua, pa);
            require(pA3.getStatus().equals("active") && pA3.getConclusion().isEmpty() &&
                    pA3.getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "A malformed close_inconclusive stays active/open");
            require(svc.sharePayload(ua, pa, t0 + 8) == null, "A malformed close_inconclusive silent");
            noVisible(svc, ua, pa, "conclusion", "hypothesis_changed");

            // Reopen via a fresh service instance over serialized rows.
            clock[0] = t0 + 9;
            CuriosityService svcAReopen = fresh(store, clock);
            require(svcAReopen.sharePayload(ua, pa, t0 + 9) == null && svcAReopen.shouldShareUpdate(ua, pa, t0 + 9) == null,
                    "A reopen still silent");
            ResearchProject pAReopen = svcAReopen.project(ua, pa);
            require(pAReopen.getStatus().equals("active") && pAReopen.getHypothesis().equals("исходная гипотеза") &&
                    pAReopen.getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"), "A reopen keeps open state");
            Map<String, Object> exReopenA = svcAReopen.explainPosition(ua, pa);
            require("needs_more_data".equals(exReopenA.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exReopenA.get("lastAnalysisPublishable")), "A reopen explain open/unpublishable");
            noVisible(svcAReopen, ua, pa, "hypothesis_changed", "conclusion");

            // Valid confirm with the clean numeric factor publishes once with verified label/diary/initiative.
            clock[0] = t0 + 10;
            Pair<CuriosityResult, ResearchProject> aConf = svcAReopen.recordAnalysis(ua, pa, aa, "подтверждение",
                    "FPR снижен на 75%: 0.04 <= 0.3*0.16 = 0.048 при исходных счётчиках.",
                    "confirm", null, "Закрыть", t0 + 10, valid,
                    "{\"verifiedPart\":\"fpr_north=0.16, fpr_south=0.04\",\"flaws\":[\"синтетические счётчики\"]}");
            require(aConf.getFirst().getOk(), "A valid confirm accepted: " + aConf.getFirst().getMessage());
            require(svcAReopen.project(ua, pa).getAttempts().get(0).getAnalysisDecision().equals("confirm"),
                    "A valid confirm stored");
            Map<String, String> confPay = svcAReopen.sharePayload(ua, pa, t0 + 11);
            require(confPay != null, "A valid confirm share payload exists");
            String confText = text(confPay, "text");
            String confDiary = text(confPay, "diaryContent");
            String confInit = text(confPay, "initiativeReason");
            require(confText.contains("подтверждено") && confText.contains("FPR снижен на 75%") &&
                    confText.contains("0.04 <= 0.3*0.16") && !confText.contains("опровергнуто") &&
                    !confText.contains("недостаточно оснований"), "A confirm text label/observation: " + confText);
            require(confDiary.startsWith("подтверждено.") && confDiary.contains("FPR снижен на 75%") &&
                    confDiary.contains("Проверено: fpr_north=0.16, fpr_south=0.04") &&
                    confDiary.contains("Ограничения: синтетические счётчики"), "A confirm diary: " + confDiary);
            require(confInit.contains("подтверждено") && confInit.contains("FPR снижен на 75%"),
                    "A confirm initiative: " + confInit);
            require(confPay.containsKey("diaryTitle") && confPay.containsKey("sourceRef") &&
                    confPay.containsKey("dedupKey") && confPay.get("dedupKey").contains(aa),
                    "A confirm publication keys/dedup");
            String markedA = svcAReopen.markUpdateShared(ua, pa, t0 + 11, "s24_diary_sig", "s24_init_sig");
            require(markedA != null && markedA.equals(aa), "A markUpdateShared accepts attempt");
            ResearchAttempt markedAttempt = svcAReopen.project(ua, pa).getAttempts().get(0);
            require(markedAttempt.getPublishedDiarySignature().equals("s24_diary_sig") &&
                    markedAttempt.getPublishedInitiativeSignature().equals("s24_init_sig"), "A signatures stored");
            require(svcAReopen.sharePayload(ua, pa, t0 + 12) == null && svcAReopen.shouldShareUpdate(ua, pa, t0 + 12) == null,
                    "A share silent after mark");
            Map<String, Object> exConfA = svcAReopen.explainPosition(ua, pa);
            require("confirm".equals(exConfA.get("lastAnalysisDecision")) &&
                    Boolean.TRUE.equals(exConfA.get("lastAnalysisPublishable")) &&
                    String.valueOf(exConfA.get("lastAnalysisObservation")).contains("FPR снижен на 75%"),
                    "A confirm explain visible/publishable");
            boolean hasAnalysisJournal = svcAReopen.projectJournal(ua, pa).stream().anyMatch(e -> e.getKind().equals("analysis"));
            require(hasAnalysisJournal, "A confirm analysis journal visible");
            // Repeated attempt recording is ignored once; it cannot forge a second publication.
            CuriosityResult repeatRawA = svcAReopen.recordAttemptOutcome(ua, pa, aa, "success",
                    "Повторно: подтверждено", "", null, null, null, t0 + 12, null);
            require(repeatRawA.getOk() && repeatRawA.getMessage().contains("уже учтён"), "A repeat terminal outcome ignored");
            require(svcAReopen.project(ua, pa).getAttempts().get(0).getAnalysisDecision().equals("confirm") &&
                    svcAReopen.sharePayload(ua, pa, t0 + 12) == null, "A repeat terminal outcome creates no publication");

            // Reanalysis with malformed factor replaces confirm with open/unpublishable; false confirm never restored.
            Pair<CuriosityResult, ResearchProject> aCorrected = svcAReopen.recordAnalysis(ua, pa, aa, "пересмотр",
                    "Порог factor нечитаем; подтверждение отозвано.", "needs_more_data", null, "Пересобрать критерий",
                    t0 + 13, malformedFactor, "{\"flaws\":[\"коэффициент 0,3 нечитаем\"]}");
            require(aCorrected.getFirst().getOk(), "A malformed reanalysis of confirm recorded");
            ResearchProject pACorrected = svcAReopen.project(ua, pa);
            require(pACorrected.getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"), "A reanalysis stored open");
            require(svcAReopen.sharePayload(ua, pa, t0 + 14) == null && svcAReopen.shouldShareUpdate(ua, pa, t0 + 14) == null,
                    "A reanalysis silent, no republish");
            String aCorrectedDigest = svcAReopen.journalDigest(ua, ta, t0 + 14);
            require(aCorrectedDigest == null || (!aCorrectedDigest.contains("подтверждено") && !aCorrectedDigest.contains("опровергнуто")),
                    "A corrected diary no false confirm: " + aCorrectedDigest);
            Pair<CuriosityResult, ResearchProject> aReConfirmBad = svcAReopen.recordAnalysis(ua, pa, aa, "x",
                    "снова подтверждено", "confirm", null, "close", t0 + 15, malformedFactor, "{}");
            require(!aReConfirmBad.getFirst().getOk() && "confirm_not_supported".equals(aReConfirmBad.getFirst().getErrorCode()),
                    "A malformed confirm after reanalysis rejected");
            require(svcAReopen.sharePayload(ua, pa, t0 + 16) == null &&
                    svcAReopen.project(ua, pa).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "A malformed confirm cannot restore confirm");
            Map<String, Object> exCorrectedA = svcAReopen.explainPosition(ua, pa);
            require("needs_more_data".equals(exCorrectedA.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exCorrectedA.get("lastAnalysisPublishable")) &&
                    !String.valueOf(exCorrectedA.get("lastAnalysisObservation")).contains("FPR снижен на 75%"),
                    "A corrected explain hides previous confirm observation");
            noVisible(svcAReopen, ua, pa, "conclusion", "hypothesis_changed");
            clock[0] = t0 + 17;
            CuriosityService svcAReopen2 = fresh(store, clock);
            require(svcAReopen2.sharePayload(ua, pa, t0 + 17) == null &&
                    svcAReopen2.project(ua, pa).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "A corrected state survives reload without restore");
            Map<String, Object> exCorrectedA2 = svcAReopen2.explainPosition(ua, pa);
            require("needs_more_data".equals(exCorrectedA2.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exCorrectedA2.get("lastAnalysisPublishable")), "A reloaded explain remains open");

            // ---------- Scenario B: offset "-0,005" -> rejected -> honest refutation -> malformed reanalysis reopens
            String ub = "hidden24_b";
            configure(svc, ub, t0);
            String tb = createTopic(svc, ub, "Hidden24 numeric offset", t0);
            String pb = createProject(svc, ub, tb, "Опровергается ли снижение FPR при смещении offset -0,005?", t0);
            String ab = createAttempt(svc, ub, pb, "offset_key", t0);
            CuriosityResult rawB = svc.recordAttemptOutcome(ub, pb, ab, "falsified",
                    "Сырой вывод: гипотеза опровергнута, порог не выполнен", "", null, null, null, t0, null);
            require(rawB.getOk() && rawB.getMessage().contains("falsified") && !rawB.getMessage().contains("опровергнуто"),
                    "B raw outcome neutral: " + rawB.getMessage());
            require(svc.sharePayload(ub, pb, t0 + 1) == null && svc.shouldShareUpdate(ub, pb, t0 + 1) == null &&
                    svc.journalDigest(ub, tb, t0 + 1) == null, "B raw silence");
            Map<String, Object> exRawB = svc.explainPosition(ub, pb);
            require("".equals(exRawB.get("lastAnalysisDecision")) && Boolean.FALSE.equals(exRawB.get("lastAnalysisPublishable")) &&
                    "Сырой результат ожидает проверенного анализа Афины.".equals(attemptView(exRawB).get("observation")),
                    "B raw explain neutral");
            Pair<CuriosityResult, ResearchProject> bConfReject = svc.recordAnalysis(ub, pb, ab, "review",
                    "подтверждено при нечитаемом смещении", "confirm", null, "close", t0 + 2, malformedOffset, "{}");
            require(!bConfReject.getFirst().getOk() && "confirm_not_supported".equals(bConfReject.getFirst().getErrorCode()),
                    "B malformed confirm rejected");
            Pair<CuriosityResult, ResearchProject> bRefReject = svc.recordAnalysis(ub, pb, ab, "review",
                    "опровергнуто при нечитаемом смещении", "close_falsified", null, "close", t0 + 3, malformedOffset, "{}");
            require(!bRefReject.getFirst().getOk() && "falsification_not_supported".equals(bRefReject.getFirst().getErrorCode()),
                    "B malformed refute rejected");
            require(svc.sharePayload(ub, pb, t0 + 4) == null && svc.journalDigest(ub, tb, t0 + 4) == null &&
                    svc.project(ub, pb).getAttempts().get(0).getAnalysisDecision().isEmpty(), "B rejected analyses silent");
            Pair<CuriosityResult, ResearchProject> bRev = svc.recordAnalysis(ub, pb, ab, "пересмотр",
                    "неверный вывод при нечитаемом смещении", "revise_hypothesis", "ложная гипотеза", "шаг",
                    t0 + 5, malformedOffset, "{\"flaws\":[\"смещение -0,005 нечитаемо\"]}");
            require(bRev.getFirst().getOk() && svc.project(ub, pb).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data") &&
                    svc.project(ub, pb).getHypothesis().equals("исходная гипотеза") &&
                    svc.project(ub, pb).getHypothesisVersion() == 1, "B malformed revise coerced, hypothesis kept");
            require(svc.sharePayload(ub, pb, t0 + 6) == null, "B malformed revise silent");
            Pair<CuriosityResult, ResearchProject> bCloseInv = svc.recordAnalysis(ub, pb, ab, "закрытие",
                    "неопределённо при нечитаемом смещении", "close_inconclusive", null, "шаг",
                    t0 + 7, malformedOffset, "{}");
            require(bCloseInv.getFirst().getOk() && svc.project(ub, pb).getStatus().equals("active") &&
                    svc.project(ub, pb).getConclusion().isEmpty() &&
                    svc.project(ub, pb).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "B malformed close_inconclusive stays open");
            require(svc.sharePayload(ub, pb, t0 + 8) == null, "B malformed close_inconclusive silent");

            // Honest negative with a valid numeric factor is accepted once and shared as refuted.
            Pair<CuriosityResult, ResearchProject> bRefute = svc.recordAnalysis(ub, pb, ab, "опровержение",
                    "FPR 0.04 > 0.2*0.16 = 0.032; снижение 75% < 80%.",
                    "close_falsified", null, "Закрыть", t0 + 9, honestNeg,
                    "{\"verifiedPart\":\"fpr_north=0.16, fpr_south=0.04\",\"flaws\":[\"один прогон\"]}");
            require(bRefute.getFirst().getOk(), "B honest refutation accepted: " + bRefute.getFirst().getMessage());
            ResearchProject pBClosed = svc.project(ub, pb);
            require(pBClosed.getStatus().equals("falsified") && !pBClosed.getConclusion().isEmpty() &&
                    pBClosed.getAttempts().get(0).getAnalysisDecision().equals("close_falsified"),
                    "B honest refutation closes project");
            Map<String, String> negPay = svc.sharePayload(ub, pb, t0 + 10);
            require(negPay != null, "B refutation payload exists");
            String negText = text(negPay, "text");
            String negDiary = text(negPay, "diaryContent");
            String negInit = text(negPay, "initiativeReason");
            require(negText.contains("опровергнуто") && !negText.contains("подтверждено") &&
                    negText.contains("FPR 0.04 > 0.2*0.16 = 0.032"), "B refute text label/observation: " + negText);
            require(negDiary.startsWith("опровергнуто.") && negDiary.contains("Проверено: fpr_north=0.16, fpr_south=0.04") &&
                    negDiary.contains("Ограничения: один прогон"), "B refute diary: " + negDiary);
            require(negInit.contains("опровергнуто") && negInit.contains("FPR 0.04 > 0.2*0.16 = 0.032"),
                    "B refute initiative: " + negInit);
            require(svc.markUpdateShared(ub, pb, t0 + 10, "s24_neg_d", "s24_neg_i") != null, "B refute marked");
            require(svc.sharePayload(ub, pb, t0 + 11) == null && svc.shouldShareUpdate(ub, pb, t0 + 11) == null,
                    "B refute silent after mark");
            require(svc.projectJournal(ub, pb).stream().anyMatch(e -> e.getKind().equals("conclusion")),
                    "B refute conclusion journal visible");
            Map<String, Object> exClosedB = svc.explainPosition(ub, pb);
            require("falsified".equals(exClosedB.get("status")) && !String.valueOf(exClosedB.get("conclusion")).isEmpty() &&
                    "close_falsified".equals(exClosedB.get("lastAnalysisDecision")) &&
                    Boolean.TRUE.equals(exClosedB.get("lastAnalysisPublishable")),
                    "B refute explain closed/publishable");

            // Malformed reanalysis reopens/clears the conclusion; malformed confirm/refute cannot restore anything false.
            Pair<CuriosityResult, ResearchProject> bReopen = svc.recordAnalysis(ub, pb, ab, "пересмотр",
                    "Порог смещения нечитаем; вывод отозван.", "needs_more_data", null, "Пересобрать критерий",
                    t0 + 12, malformedOffset, "{\"flaws\":[\"смещение -0,005 нечитаемо\"]}");
            require(bReopen.getFirst().getOk(), "B malformed reanalysis recorded");
            ResearchProject pBReopen = svc.project(ub, pb);
            require(pBReopen.getStatus().equals("active") && pBReopen.getConclusion().isEmpty() &&
                    pBReopen.getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "B malformed reanalysis reopens and clears conclusion");
            require(svc.sharePayload(ub, pb, t0 + 13) == null && svc.shouldShareUpdate(ub, pb, t0 + 13) == null,
                    "B reanalysis silent");
            String bDigest = svc.journalDigest(ub, tb, t0 + 13);
            require(bDigest == null || (!bDigest.contains("опровергнуто") && !bDigest.contains("подтверждено")),
                    "B reopened diary has no stale verdict: " + bDigest);
            require(svc.projectJournal(ub, pb).stream().noneMatch(e -> e.getKind().equals("conclusion")),
                    "B reopened journal hides conclusion");
            Pair<CuriosityResult, ResearchProject> bReConfirm = svc.recordAnalysis(ub, pb, ab, "x",
                    "подтверждено повторно", "confirm", null, "close", t0 + 14, malformedOffset, "{}");
            require(!bReConfirm.getFirst().getOk() && "confirm_not_supported".equals(bReConfirm.getFirst().getErrorCode()),
                    "B malformed confirm after reopen rejected");
            Pair<CuriosityResult, ResearchProject> bReRefute = svc.recordAnalysis(ub, pb, ab, "x",
                    "опровергнуто повторно", "close_falsified", null, "close", t0 + 15, malformedOffset, "{}");
            require(!bReRefute.getFirst().getOk() && "falsification_not_supported".equals(bReRefute.getFirst().getErrorCode()),
                    "B malformed refute after reopen rejected");
            require(svc.sharePayload(ub, pb, t0 + 16) == null && svc.project(ub, pb).getStatus().equals("active") &&
                    svc.project(ub, pb).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "B malformed repeat rejections keep question open");
            Map<String, Object> exReopenB = svc.explainPosition(ub, pb);
            require("active".equals(exReopenB.get("status")) && "".equals(exReopenB.get("conclusion")) &&
                    "needs_more_data".equals(exReopenB.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exReopenB.get("lastAnalysisPublishable")) &&
                    !String.valueOf(exReopenB.get("lastAnalysisObservation")).contains("FPR 0.04 > 0.2*0.16"),
                    "B reopened explain hides stale refutation");
            clock[0] = t0 + 17;
            CuriosityService svcBReopen2 = fresh(store, clock);
            require(svcBReopen2.sharePayload(ub, pb, t0 + 17) == null &&
                    svcBReopen2.project(ub, pb).getStatus().equals("active") &&
                    svcBReopen2.project(ub, pb).getConclusion().isEmpty() &&
                    svcBReopen2.project(ub, pb).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "B reopened state survives reload");
            Map<String, Object> exB2 = svcBReopen2.explainPosition(ub, pb);
            require("active".equals(exB2.get("status")) && "needs_more_data".equals(exB2.get("lastAnalysisDecision")) &&
                    Boolean.FALSE.equals(exB2.get("lastAnalysisPublishable")), "B reloaded explain open/unpublishable");

            // ---------- Scenario C: conflicting aliases stay unpublishable and invisible in explain/journal
            String uc = "hidden24_c";
            configure(svc, uc, t0);
            String tc = createTopic(svc, uc, "Hidden24 alias conflict", t0);
            String pc = createProject(svc, uc, tc, "Можно ли подтвердить вывод при конфликте factor и fc?", t0);
            String ac = createAttempt(svc, uc, pc, "conflict_key", t0);
            CuriosityResult rawC = svc.recordAttemptOutcome(uc, pc, ac, "success",
                    "Сырой вывод: подтверждено при конфликте полей", "", null, null, null, t0, null);
            require(rawC.getOk() && rawC.getMessage().contains("ожидает"), "C raw outcome neutral");
            require(svc.sharePayload(uc, pc, t0 + 1) == null && svc.journalDigest(uc, tc, t0 + 1) == null, "C raw silence");
            Pair<CuriosityResult, ResearchProject> cConfReject = svc.recordAnalysis(uc, pc, ac, "review",
                    "подтверждено при конфликте", "confirm", null, "close", t0 + 2, conflictAlias, "{}");
            require(!cConfReject.getFirst().getOk() && "confirm_not_supported".equals(cConfReject.getFirst().getErrorCode()),
                    "C conflict confirm rejected");
            Pair<CuriosityResult, ResearchProject> cRefReject = svc.recordAnalysis(uc, pc, ac, "review",
                    "опровергнуто при конфликте", "close_falsified", null, "close", t0 + 3, conflictAlias, "{}");
            require(!cRefReject.getFirst().getOk() && "falsification_not_supported".equals(cRefReject.getFirst().getErrorCode()),
                    "C conflict refute rejected");
            Pair<CuriosityResult, ResearchProject> cRev = svc.recordAnalysis(uc, pc, ac, "пересмотр",
                    "неверный вывод при конфликте", "revise_hypothesis", "ложная гипотеза", "шаг",
                    t0 + 4, conflictAlias, "{\"flaws\":[\"factor 0.3 != fc 0.2\"]}");
            require(cRev.getFirst().getOk() && svc.project(uc, pc).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data") &&
                    svc.project(uc, pc).getHypothesis().equals("исходная гипотеза") &&
                    svc.project(uc, pc).getHypothesisVersion() == 1, "C conflict revise coerced, hypothesis kept");
            Pair<CuriosityResult, ResearchProject> cCloseInv = svc.recordAnalysis(uc, pc, ac, "закрытие",
                    "неопределённо при конфликте", "close_inconclusive", null, "шаг",
                    t0 + 5, conflictAlias, "{}");
            require(cCloseInv.getFirst().getOk() && svc.project(uc, pc).getStatus().equals("active") &&
                    svc.project(uc, pc).getConclusion().isEmpty() &&
                    svc.project(uc, pc).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "C conflict close_inconclusive coerced open");
            require(svc.sharePayload(uc, pc, t0 + 6) == null && svc.shouldShareUpdate(uc, pc, t0 + 6) == null &&
                    svc.journalDigest(uc, tc, t0 + 6) == null, "C conflict analysis silent");
            noVisible(svc, uc, pc, "analysis", "hypothesis_changed", "conclusion");
            Map<String, Object> exC = svc.explainPosition(uc, pc);
            require("".equals(exC.get("lastAnalysisDecision")) && Boolean.TRUE.equals(exC.get("lastAnalysisUnverified")) &&
                    Boolean.FALSE.equals(exC.get("lastAnalysisPublishable")), "C conflict explain hidden/unverified");
            require("Сырой результат ожидает проверенного анализа Афины.".equals(attemptView(exC).get("observation")),
                    "C conflict attempt observation hidden");
            clock[0] = t0 + 7;
            CuriosityService svcCReopen = fresh(store, clock);
            Map<String, Object> exCReopen = svcCReopen.explainPosition(uc, pc);
            require(svcCReopen.sharePayload(uc, pc, t0 + 7) == null &&
                    "".equals(exCReopen.get("lastAnalysisDecision")) &&
                    Boolean.TRUE.equals(exCReopen.get("lastAnalysisUnverified")) &&
                    Boolean.FALSE.equals(exCReopen.get("lastAnalysisPublishable")) &&
                    svcCReopen.project(uc, pc).getAttempts().get(0).getAnalysisDecision().equals("needs_more_data"),
                    "C conflict reopen hides conflicting analysis and stays unpublishable");
            require(svcCReopen.journalDigest(uc, tc, t0 + 7) == null, "C conflict journal digest stays silent");
            noVisible(svcCReopen, uc, pc, "analysis", "conclusion", "hypothesis_changed");

            StringBuilder out = new StringBuilder();
            out.append("{\"ok\":true,\"checks\":").append(checks)
               .append(",\"auditPreconditions\":true,\"recalc\":{")
               .append("\"northFpr\":").append(northFpr).append(",\"southFpr\":").append(southFpr)
               .append(",\"reduction\":").append(reduction).append(",\"threshold70\":").append(threshold70)
               .append(",\"threshold80\":").append(threshold80).append("}")
               .append(",\"scenarios\":{\"factor\":true,\"offset\":true,\"aliasConflict\":true}")
               .append(",\"validText\":\"").append(esc(confText)).append("\"")
               .append(",\"validDiary\":\"").append(esc(confDiary)).append("\"")
               .append(",\"validInitiative\":\"").append(esc(confInit)).append("\"")
               .append(",\"negativeText\":\"").append(esc(negText)).append("\"")
               .append(",\"negativeDiary\":\"").append(esc(negDiary)).append("\"")
               .append(",\"negativeInitiative\":\"").append(esc(negInit)).append("\"")
               .append("}");
            System.out.println(out);
        } catch (Throwable t) {
            System.out.println("{\"ok\":false,\"error\":\"" + esc(t.toString()) + "\"}");
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
