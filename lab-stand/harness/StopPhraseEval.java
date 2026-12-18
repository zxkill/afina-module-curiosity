import dev.afina.core.wake.StopPhrase;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class StopPhraseEval {
    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.split("\t", -1);
            String transcript = new String(Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            String answer = parts.length > 2 && !parts[2].isEmpty()
                ? new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8) : "";
            boolean matched = StopPhrase.INSTANCE.matches(transcript, answer, 6);
            System.out.println(parts[0] + "\t" + matched);
        }
    }
}
