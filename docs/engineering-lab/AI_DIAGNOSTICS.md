# AI Diagnostics (Evidence-First Local RAG)
Implemented in `src/buds_lab/engineering_lab/ai_diagnostic.py`.
Sanitizes untrusted strings against prompt injection (`sanitize_untrusted_text`), separates `OBSERVED_FACT`, `RULE_BASED_INFERENCE`, `AI_HYPOTHESIS`, `SUGGESTED_TEST`, and `HUMAN_CONFIRMED_RESULT`, and enforces read-only proposals behind `SafetyGate`.
