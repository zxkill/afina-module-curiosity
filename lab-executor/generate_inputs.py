# -*- coding: utf-8 -*-
"""Write deterministic synthetic speech-pause input for the isolated executor."""
import json, random
from pathlib import Path

def row(idx, rng, kind):
    # Interior pause durations (false candidates) and true phrase end offsets.
    if kind == "long_internal":
        pauses = [rng.choice([260, 320, 420])]
        speech = [rng.randint(220, 300), rng.randint(220, 320)]
    elif kind == "short_command":
        pauses = []
        speech = [rng.randint(180, 320)]
    else:
        pauses = [rng.choice([120, 160, 280])] if rng.random() < 0.35 else []
        speech = [rng.randint(260, 400), rng.randint(240, 360)] if pauses else [rng.randint(260, 500)]
    segments = []
    flags = []
    t = 0
    for i, s in enumerate(speech):
        segments.append(s); flags.append(1); t += s
        if i < len(pauses):
            segments.append(pauses[i]); flags.append(0); t += pauses[i]
    true_end = t
    # trailing final speech + silence measured by wait threshold (not included as a stop before true end)
    segments.append(900); flags.append(0)
    return {"id": f"p{idx}", "segments_ms": segments, "speech_flags": flags, "true_end_ms": true_end}

def main():
    rng = random.Random(42)
    train = [row(i, rng, "long_internal" if i % 3 == 0 else ("short_command" if i % 3 == 1 else "normal")) for i in range(12)]
    heldout = [row(100 + i, rng, "long_internal" if i % 4 == 0 else ("short_command" if i % 4 == 1 else "normal")) for i in range(12)]
    out_dir = Path(r"C:\Projects\AI_Jarvis\afina-module-curiosity\lab-executor\synthetic")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "synthetic_sequences.json").write_text(json.dumps({"train": train, "heldout": heldout}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(str(out_dir / "synthetic_sequences.json"))

if __name__ == "__main__":
    main()
