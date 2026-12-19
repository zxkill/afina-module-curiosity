# Старый live4: исправленное объяснение и сверка

Исправленное объяснение старого live4-опыта (по первичному result.json, seed 42, один синтетический holdout, sigma=0.35, метки y заданы индексом, задержка синтетическая 20+0.1*i мс): для порога 0.6 FPR = 15/200 = 0.075 против 26/200 = 0.13 у порога 0.4; recall = 152/200 = 0.76 против 178/200 = 0.89; lat_n = 39.268421… мс — это среднее измеренных синтетических значений только по 152 обнаруженным TP (measured_n=152, imputed_n=48, positives=200). 48 пропущенных FN в знаменатель этого среднего НЕ входят; вменённое значение 100 мс в 39.268 мс не добавлено. Если вменить каждому из 48 пропусков по 100 мс и делить на все 200 положительных событий, получилось бы (152×39.268421… + 48×100)/200 = 53.844 мс (синтетическая величина, не измерение). Критерий recall не выполнен даже в ослабленной проверке (0.76 < 0.89), поэтому конкретная пара фиксированных порогов 0.4/0.6 на одном уровне шума не проходит. Но это не опровергает всю исходную гипотезу: исходные критерии v1 требовали подбора порога по ROC, снижения FPR ≥30%, допуска −5 п.п. recall и проверки на двух уровнях SNR; выполненный вариант v2 проверял только фиксированные пороги и один уровень шума, поэтому ROC/two-SNR часть остаётся непроверенной и открытой. Ограничения: синтетические данные, один seed и уровень шума, метки и задержка заданы индексом, применимость только к этой синтетической постановке.

## Проверки

{
  "explanation_checks": {
    "mentions_152_measured": true,
    "mentions_48_missed": true,
    "mentions_200_denominator": true,
    "mentions_39_268": true,
    "mentions_53_844": true,
    "states_primary_measured_only": true,
    "states_synthetic_limitation": true,
    "distinguishes_variant_vs_hypothesis": true,
    "numeric_53_844_matches": true,
    "numeric_39_268_matches": true
  },
  "criteria_diff": {
    "roc_threshold_selection_with_two_snr_levels_tested": false,
    "original_requires": [
      "threshold selected by ROC (max F1 or fixed 5% FPR)",
      "FPR reduction >= 30% vs baseline",
      "recall not lower than baseline minus 5 percentage points",
      "mean detection latency <= 100 ms",
      "reproduced on two SNR levels (e.g. 5 and 15 dB)"
    ],
    "executed_checks": [
      "fixed thresholds 0.4 vs 0.6 on one noise level sigma=0.35 (seed 42)",
      "fpr_n <= fpr_b (any non-increase, not >=30% reduction)",
      "rec_n >= rec_b (stricter than original -5pp tolerance)",
      "lat_n <= 100 ms (numeric bound matches only for candidate n)"
    ],
    "matches": {
      "fpr_reduction_30pct": false,
      "recall_tolerance_5pp": false,
      "latency_100ms_bound": true,
      "two_snr_levels": false,
      "roc_selected_threshold": false
    }
  },
  "sources": {
    "scriptPath": "C:\\Projects\\AI_Jarvis\\afina-004-artifacts\\live4\\executor_artifacts\\new_cycle\\exp_5ee9e6f132b74e57.py",
    "scriptSha256": "58bb8d8f1d8403a1debd5b1d95add1ca9042a441d3e919623fc5e615975fc221",
    "resultWrapperPath": "C:\\Projects\\AI_Jarvis\\afina-004-artifacts\\live4\\executor_artifacts\\new_cycle\\job_0d52733bd9194cdf_result.json",
    "resultWrapperSha256": "d58051b60d1dfe40e2aaa2770e993aa4a626bba311adb429c3496dfa7087350a",
    "chooserPath": "C:\\Projects\\AI_Jarvis\\afina-004-artifacts\\live4\\new_cycle_choose.json",
    "chooserSha256": "3fd036d4051c534354da0f3822839ad506b2c92d112d949829fe3bc915264629",
    "experimentLivePath": "C:\\Projects\\AI_Jarvis\\afina-004-artifacts\\live4\\new_cycle_experiment_live.json",
    "experimentLiveSha256": "fc38dbb1317a8a61b5b289a35168fa3db0d6af689c308d81d324240b123a457b",
    "revocationLivePath": "C:\\Projects\\AI_Jarvis\\afina-004-artifacts\\live4\\new_cycle_revocation_live.json",
    "revocationLiveSha256": "8f23b5736f042c6d7140207750aef795605ccebc438a25d9a237d063b2999787",
    "expectedResultSha256": "0407951af399b61a09b2ad97bf8ac0442ec7467049cc779f87186210f89ef471",
    "recalculatedResultRawSha256": "0407951af399b61a09b2ad97bf8ac0442ec7467049cc779f87186210f89ef471",
    "recalculatedResultMatchesSaved": true,
    "recalculatedResultExactHashMatch": true
  }
}
