import dev.afina.modules.curiosity.ExperimentAudit;
import dev.afina.modules.curiosity.ExperimentEvaluator;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonElement;
import kotlinx.serialization.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Independent section-20 evaluator runner; reads fresh hidden cases and prints one JSON object per case. */
public class FreshHiddenAuditRunner {
    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
    private static void strArray(StringBuilder sb, String[] arr) {
        sb.append("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(esc(arr[i])).append("\"");
        }
        sb.append("]");
    }
    public static void main(String[] args) throws Exception {
        String raw = Files.readString(Path.of(args[0]), StandardCharsets.UTF_8);
        JsonObject root = (JsonObject) Json.Default.parseToJsonElement(raw);
        JsonObject cases = root;
        for (Map.Entry<String, JsonElement> e : cases.entrySet()) {
            String id = e.getKey();
            JsonObject result = (JsonObject) ((JsonObject) e.getValue()).get("result");
            ExperimentAudit a = ExperimentEvaluator.INSTANCE.audit(result, "hidden-pass2", "{}");
            StringBuilder sb = new StringBuilder();
            sb.append("{\"id\":\"").append(esc(id)).append("\"");
            sb.append(",\"canConfirm\":").append(a.getCanConfirm());
            sb.append(",\"publishable\":").append(a.getPublishable());
            sb.append(",\"evidencePresent\":").append(a.getEvidencePresent());
            sb.append(",\"criterionPassed\":").append(a.getCriterionPassed() == null ? "null" : a.getCriterionPassed().toString());
            sb.append(",\"recommendedDecision\":\"").append(esc(a.getRecommendedDecision())).append("\"");
            sb.append(",\"blockers\":[");
            boolean first = true;
            for (String b : a.getBlockers()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(esc(b)).append("\"");
            }
            sb.append("],\"dataBlockers\":[");
            first = true;
            for (String b : a.getDataBlockers()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(esc(b)).append("\"");
            }
            sb.append("],\"verified\":{");
            first = true;
            for (Map.Entry<String, Double> d : a.getVerifiedMetrics().entrySet()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(esc(d.getKey())).append("\":").append(d.getValue());
            }
            sb.append("},\"derived\":{");
            first = true;
            for (Map.Entry<String, Double> d : a.getDerived().entrySet()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("\"").append(esc(d.getKey())).append("\":").append(d.getValue());
            }
            sb.append("},\"auditJson\":\"").append(esc(a.toJson())).append("\"}");
            System.out.println(sb);
        }
    }
}
