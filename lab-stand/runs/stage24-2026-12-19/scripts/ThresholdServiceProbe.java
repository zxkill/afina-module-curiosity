import dev.afina.modules.curiosity.*;
import kotlin.Pair;
import kotlin.jvm.functions.Function0;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Probe the raw -> share -> recordAnalysis(confirm) -> share path for criterion threshold cases. */
public class ThresholdServiceProbe {
    static class MemoryStore implements CuriosityStore {
        final Map<String, CuriosityState> byUser = new HashMap<>();
        public CuriosityState load(String userId) { return byUser.computeIfAbsent(userId, k -> new CuriosityState()); }
        public void save(String userId, CuriosityState state) { byUser.put(userId, state); }
    }
    static String esc(String s) {
        return String.valueOf(s == null ? "" : s).replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
    public static void main(String[] args) throws Exception {
        JsonObject root = (JsonObject) Json.Default.parseToJsonElement(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
        for (Map.Entry<String, kotlinx.serialization.json.JsonElement> e : root.entrySet()) {
            String cid = e.getKey();
            JsonObject result = (JsonObject) ((JsonObject) e.getValue()).get("result");
            ExperimentAudit audit = ExperimentEvaluator.INSTANCE.audit(result, "independent-code", "{}");
            final long[] clock = {1_809_000_000_000L};
            long now = clock[0];
            MemoryStore store = new MemoryStore();
            CuriosityService svc = new CuriosityService(store, new Function0<Long>() { public Long invoke() { return clock[0]; } });
            String user = "threshold_probe";
            svc.configureLab(user, true, true, 2, 512, 60, 128, 200, false, false, now);
            Pair<CuriosityResult, InterestTopic> tp = svc.createTopic(user, "Threshold topic " + cid, "free_choice",
                    "", "", now, false, "", "", "Can hidden analysis be confirmed from counts?", "motivation",
                    "hypothesis v1", "crit v1", "stop", "resume", false, "", "", "", "", "");
            String tid = tp.getSecond().getId();
            Pair<CuriosityResult, ResearchProject> pp = svc.createProject(user, tid,
                    "Can hidden analysis be confirmed from counts?", "motivation", "hypothesis v1", "crit v1", "stop", "afina", now);
            String pid = pp.getSecond().getId();
            Pair<CuriosityResult, ResearchAttempt> ap = svc.startAttempt(user, pid, "step",
                    Collections.emptyList(), 20, "python exp_threshold.py", 1, 256, 30, 32, "key_" + cid, now,
                    "", "", "");
            String aid = ap.getSecond().getId();
            svc.recordAttemptOutcome(user, pid, aid, "success", "claimed success", "", null, null, null, now, null);
            Map<String, String> before = svc.sharePayload(user, pid, now + 1);
            Pair<CuriosityResult, ResearchProject> rec = svc.recordAnalysis(user, pid, aid, "review",
                    "FPR decrease by 75%.", "confirm", null, "close", now + 2, audit, "{\"decision\":\"confirm\"}");
            boolean accepted = rec.getFirst().getOk();
            ResearchAttempt att = svc.project(user, pid).getAttempts().get(0);
            Map<String, String> after = svc.sharePayload(user, pid, now + 3);
            StringBuilder sb = new StringBuilder();
            sb.append("{\"id\":\"").append(esc(cid)).append("\"");
            sb.append(",\"audit\":{\"canConfirm\":").append(audit.getCanConfirm())
              .append(",\"publishable\":").append(audit.getPublishable())
              .append(",\"criterionPassed\":").append(audit.getCriterionPassed() == null ? "null" : audit.getCriterionPassed().toString())
              .append(",\"recommendedDecision\":\"").append(esc(audit.getRecommendedDecision())).append("\"")
              .append(",\"blockers\":[");
            boolean first = true;
            for (String b : audit.getBlockers()) { if (!first) sb.append(","); first = false; sb.append("\"").append(esc(b)).append("\""); }
            sb.append("]}");
            sb.append(",\"accepted\":").append(accepted)
              .append(",\"errorCode\":\"").append(esc(rec.getFirst().getErrorCode())).append("\"")
              .append(",\"decision\":\"").append(esc(att.getAnalysisDecision())).append("\"")
              .append(",\"before\":").append(before != null)
              .append(",\"after\":").append(after != null)
              .append(",\"text\":\"").append(esc(after == null ? "" : after.get("text"))).append("\"")
              .append(",\"diaryContent\":\"").append(esc(after == null ? "" : after.get("diaryContent"))).append("\"")
              .append(",\"initiativeReason\":\"").append(esc(after == null ? "" : after.get("initiativeReason"))).append("\"}");
            System.out.println(sb);
        }
    }
}
