import os
import unittest
from unittest.mock import patch

from llm import (ClaudeCliProvider, LlmChain, LlmError, LlmResult, LlmUsage,
                 PaidApiApprovalRequired, Provider)


class Fake(Provider):
    def __init__(self, name, paid=False, answer=None, missing=None):
        self.name, self.paid, self.answer, self.missing = name, paid, answer, missing
        self.calls = 0

    def available(self):
        return self.missing

    def complete(self, prompt):
        self.calls += 1
        if self.answer is None:
            raise RuntimeError(f"{self.name} limit doldu")
        return LlmResult(self.answer, self.name, self.paid, 0.01 if self.paid else None)


class LlmChainTest(unittest.TestCase):
    def test_falls_back_through_subscriptions_in_order(self):
        claude, codex, gemini = Fake("claude-cli"), Fake("codex-cli", answer="ok"), Fake("gemini-cli", answer="x")
        result = LlmChain([claude, codex, gemini]).complete("p")
        self.assertEqual(("ok", "codex-cli"), (result.text, result.provider))
        self.assertEqual((1, 1, 0), (claude.calls, codex.calls, gemini.calls))

    def test_paid_api_is_never_called_without_approval(self):
        api = Fake("claude-api", paid=True, answer="pahalı")
        with self.assertRaises(PaidApiApprovalRequired) as ctx:
            LlmChain([Fake("claude-cli"), api]).complete("p")
        self.assertEqual(0, api.calls)
        self.assertIn("claude-api", str(ctx.exception))

    def test_paid_api_used_only_after_approval(self):
        api = Fake("claude-api", paid=True, answer="ok")
        result = LlmChain([Fake("claude-cli"), api]).complete("p", allow_paid=True)
        self.assertTrue(result.paid)
        self.assertEqual(1, api.calls)

    def test_unavailable_providers_are_skipped_and_no_paid_means_plain_error(self):
        with self.assertRaises(LlmError) as ctx:
            LlmChain([Fake("codex-cli", missing="codex kurulu değil"),
                      Fake("claude-api", paid=True, missing="ANTHROPIC_API_KEY tanımlı değil")]).complete("p")
        self.assertNotIsInstance(ctx.exception, PaidApiApprovalRequired)
        self.assertIn("codex kurulu değil", str(ctx.exception))

    def test_usage_summary_reports_paid_calls_and_cost(self):
        usage = LlmUsage()
        usage.add(LlmResult("a", "claude-cli", False))
        usage.add(LlmResult("b", "claude-api", True, 0.1))
        usage.add(LlmResult("c", "claude-api", True, 0.2))
        self.assertEqual({"providers": ["claude-cli", "claude-api"], "paid": True,
                          "paidCalls": 2, "costUsd": 0.3}, usage.summary())

    def test_unknown_chain_entry_is_rejected(self):
        with patch.dict(os.environ, {"LLM_CHAIN": "claude-cli,nope"}):
            with self.assertRaises(ValueError):
                LlmChain.from_env()


    def test_gemini_api_counts_as_free_only_when_user_confirms(self):
        from llm import GeminiApiProvider
        with patch.dict(os.environ, {"GEMINI_API_FREE_TIER": ""}):
            self.assertTrue(GeminiApiProvider().paid)
        with patch.dict(os.environ, {"GEMINI_API_FREE_TIER": "true"}):
            self.assertFalse(GeminiApiProvider().paid)

    def test_default_chain_skips_gemini_cli(self):
        with patch.dict(os.environ, {}, clear=False):
            os.environ.pop("LLM_CHAIN", None)
            names = [p.name for p in LlmChain.from_env().providers]
        self.assertNotIn("gemini-cli", names)
        self.assertEqual(["claude-cli", "codex-cli", "gemini-api"], names[:3])


class CliProviderTest(unittest.TestCase):
    def test_cli_gets_prompt_on_stdin_and_never_sees_api_keys(self):
        captured = {}

        def fake_run(cmd, **kwargs):
            captured.update(cmd=cmd, **kwargs)
            class Proc:
                returncode = 0
                stdout = '{"is_error": false, "result": "cevap"}'
                stderr = ""
            return Proc()

        secrets = {"ANTHROPIC_API_KEY": "x", "OPENAI_API_KEY": "y", "GEMINI_API_KEY": "z"}
        with patch.dict(os.environ, secrets), patch("llm.shutil.which", return_value="claude"), \
                patch("llm.subprocess.run", side_effect=fake_run):
            result = ClaudeCliProvider().complete("merhaba")
        self.assertEqual("cevap", result.text)
        self.assertFalse(result.paid)
        self.assertEqual("merhaba", captured["input"])
        for key in secrets:
            self.assertNotIn(key, captured["env"])

    def test_cli_error_result_raises(self):
        class Proc:
            returncode = 0
            stdout = '{"is_error": true, "result": "usage limit reached"}'
            stderr = ""
        with patch("llm.shutil.which", return_value="claude"), patch("llm.subprocess.run", return_value=Proc()):
            with self.assertRaises(LlmError):
                ClaudeCliProvider().complete("p")


if __name__ == "__main__":
    unittest.main()
