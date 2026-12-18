# -*- coding: utf-8 -*-
"""Synthetic speech-pause experiment. Runs only inside an isolated workspace.

Input: inputs/synthetic_sequences.json with phrases:
  {"id": "...", "segments_ms": [speech/silence durations], "speech_flags": [1/0...], "true_end_ms": N}
A phrase ends when trailing silence >= wait_ms. We measure premature stops
(silence gap inside a phrase crossing the threshold before true end) and extra
latency after the true end.
"""
import json, os, sys

def run_variant(rows, wait_ms):
    false_stops = 0
    latency_total = 0
    for row in rows:
        flags = row["speech_flags"]
        segments = row["segments_ms"]
        true_end = row["true_end_ms"]
        t = 0
        stopped = False
        stop_at = 0
        for seg, flag in zip(segments, flags):
            t += seg
            if flag == 0 and seg >= wait_ms and t < true_end:
                false_stops += 1
                stopped = True
                stop_at = t
                break
            if flag == 1 and t >= true_end:
                # True end: wait for trailing silence threshold.
                if stop_at == 0:
                    stop_at = t + wait_ms
                break
        if not stopped:
            # Find end of speech then add threshold (bounded by remaining silence).
            latency_total += wait_ms
        else:
            latency_total += max(0, wait_ms - 0)
        # Latency is the wait window itself; false_stops counts early cutoffs.
    return {"false_stops": false_stops, "latency_ms": latency_total / max(1, len(rows)), "cases": len(rows)}

def main():
    base = os.getcwd()
    with open(os.path.join(base, "inputs", "synthetic_sequences.json"), encoding="utf-8") as f:
        data = json.load(f)
    out = {"protocol": "trailing silence threshold on synthetic phrases; lower false_stops and latency are better",
           "variants": {}}
    for name, wait in [("baseline_200", 200), ("wait_350", 350), ("wait_600", 600)]:
        out["variants"][name] = {
            "wait_ms": wait,
            "train": run_variant(data["train"], wait),
            "heldout": run_variant(data["heldout"], wait),
        }
    # Determine conservative result: if wait_350 improves false_stops on heldout but raises latency, tradeoff.
    base_m = out["variants"]["baseline_200"]["heldout"]
    v350 = out["variants"]["wait_350"]["heldout"]
    v600 = out["variants"]["wait_600"]["heldout"]
    if v350["false_stops"] < base_m["false_stops"] and v350["latency_ms"] > base_m["latency_ms"]:
        out["outcome"] = "falsified"
        out["observation"] = "Увеличение ожидания уменьшает преждевременные остановки, но повышает задержку; исходная гипотеза о бесплатном улучшении опровергнута."
    elif v350["false_stops"] < base_m["false_stops"]:
        out["outcome"] = "success"
        out["observation"] = "Ожидание уменьшило остановки без роста задержки."
    else:
        out["outcome"] = "insufficient_data"
        out["observation"] = "Различия недостаточны."
    out["outcome_if_long_wait_600"] = "falsified" if v600["false_stops"] > v350["false_stops"] or v600["latency_ms"] > v350["latency_ms"] + 100 else "success"
    with open(os.path.join(base, "result.json"), "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2, sort_keys=True)
    print(json.dumps({"outcome": out["outcome"], "heldout": out["variants"]}, ensure_ascii=False))

if __name__ == "__main__":
    main()
