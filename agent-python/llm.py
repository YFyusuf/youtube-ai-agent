"""Metin üretimi için yedekli LLM zinciri.

Sağlayıcılar LLM_CHAIN sırasıyla denenir; biri başarısız olursa (limit doldu,
kredi bitti, giriş yok, ağ hatası) sıradakine geçilir.

İki tür sağlayıcı var:
- Abonelik (CLI): claude / codex komut satırı araçları, kullanıcının
  kendi abonelik girişiyle çalışır. Ek ücret yok.
- Ücretli API: anahtar ile çalışır, her çağrı faturalanır. Kullanıcı onayı
  (allow_paid=True) olmadan ASLA çağrılmaz; onay yoksa PaidApiApprovalRequired
  fırlatılır ve üst katman kullanıcıya sorar.
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import tempfile
from dataclasses import dataclass, field
from pathlib import Path

# gemini-cli varsayılan zincirde yok: Google kişisel hesap girişini CLI'de kapattı
# (Antigravity'ye yönlendiriyor). Gemini, API anahtarıyla zincirde kalıyor.
DEFAULT_CHAIN = "claude-cli,codex-cli,gemini-api,claude-api,openai-api"
CLI_TIMEOUT_SECONDS = 600

# CLI'ler bu değişkenleri görürse aboneliği değil ücretli API'yi kullanır.
# .env dosyası os.environ'a yüklendiği için alt süreçten mutlaka silinir.
_API_KEY_VARS = (
    "ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "OPENAI_API_KEY", "CODEX_API_KEY",
    "GEMINI_API_KEY", "GOOGLE_API_KEY", "GOOGLE_GENAI_USE_VERTEXAI", "GOOGLE_CLOUD_PROJECT",
)


class LlmError(Exception):
    """Hiçbir sağlayıcı cevap üretemedi."""


class PaidApiApprovalRequired(LlmError):
    """Abonelikler tükendi; devam etmek ücretli API onayı gerektiriyor."""


@dataclass
class LlmResult:
    text: str
    provider: str
    paid: bool
    cost_usd: float | None = None


@dataclass
class LlmUsage:
    """Bir uç noktanın (ör. script, 3 deneme) yaptığı tüm LLM çağrılarının özeti."""
    results: list[LlmResult] = field(default_factory=list)

    def add(self, result: LlmResult) -> str:
        self.results.append(result)
        return result.text

    def summary(self) -> dict:
        paid = [r for r in self.results if r.paid]
        costs = [r.cost_usd for r in paid if r.cost_usd is not None]
        return {
            "providers": list(dict.fromkeys(r.provider for r in self.results)),
            "paid": bool(paid),
            "paidCalls": len(paid),
            "costUsd": round(sum(costs), 4) if costs else None,
        }


class Provider:
    name: str = ""
    paid: bool = False

    def available(self) -> str | None:
        """Kullanılamıyorsa sebebini döner; kullanılabilirse None."""
        return None

    def complete(self, prompt: str) -> LlmResult:
        raise NotImplementedError


# ---------------------------------------------------------------------
# Abonelik sağlayıcıları (CLI)
# ---------------------------------------------------------------------

class CliProvider(Provider):
    executable: str = ""

    def available(self) -> str | None:
        return None if shutil.which(self.executable) else f"{self.executable} kurulu değil"

    def command(self, workdir: Path) -> list[str]:
        raise NotImplementedError

    def parse(self, stdout: str, workdir: Path) -> str:
        return stdout

    def complete(self, prompt: str) -> LlmResult:
        env = {k: v for k, v in os.environ.items() if k not in _API_KEY_VARS}
        # Boş geçici klasör: CLI proje dosyalarını görmesin, oraya yazamasın
        with tempfile.TemporaryDirectory(prefix="llm-") as tmp:
            workdir = Path(tmp)
            cmd = self.command(workdir)
            cmd[0] = shutil.which(cmd[0]) or cmd[0]
            # Prompt stdin'den gider: Windows'ta argüman uzunluğu/tırnak sorunları olmaz
            proc = subprocess.run(
                cmd, input=prompt, capture_output=True, text=True, encoding="utf-8",
                errors="replace", cwd=workdir, env=env, timeout=CLI_TIMEOUT_SECONDS,
            )
            if proc.returncode != 0:
                raise LlmError(_short(proc.stderr or proc.stdout) or f"çıkış kodu {proc.returncode}")
            text = self.parse(proc.stdout, workdir).strip()
        if not text:
            raise LlmError("boş cevap")
        return LlmResult(text=text, provider=self.name, paid=False)


class ClaudeCliProvider(CliProvider):
    name = "claude-cli"
    executable = "claude"

    def command(self, workdir: Path) -> list[str]:
        cmd = ["claude", "-p", "--output-format", "json", "--tools", "",
               "--no-session-persistence"]
        if model := os.getenv("CLAUDE_CLI_MODEL"):
            cmd += ["--model", model]
        return cmd

    def parse(self, stdout: str, workdir: Path) -> str:
        data = json.loads(stdout)
        if data.get("is_error"):
            raise LlmError(_short(str(data.get("result"))))
        return data.get("result") or ""


class CodexCliProvider(CliProvider):
    name = "codex-cli"
    executable = "codex"

    def command(self, workdir: Path) -> list[str]:
        cmd = ["codex", "exec", "--skip-git-repo-check", "--sandbox", "read-only", "--ephemeral",
               "--output-last-message", str(workdir / "answer.txt")]
        if model := os.getenv("CODEX_CLI_MODEL"):
            cmd += ["--model", model]
        return cmd + ["-"]  # "-": prompt stdin'den

    def parse(self, stdout: str, workdir: Path) -> str:
        answer = workdir / "answer.txt"
        return answer.read_text(encoding="utf-8") if answer.exists() else ""


class GeminiCliProvider(CliProvider):
    name = "gemini-cli"
    executable = "gemini"

    def command(self, workdir: Path) -> list[str]:
        # -p metni stdin'deki prompt'un sonuna eklenir ve headless modu açar;
        # plan modu salt-okunur: araçlarla dosya değiştiremez
        cmd = ["gemini", "-p", "Follow the instructions above.", "--output-format", "json",
               "--approval-mode", "plan"]
        if model := os.getenv("GEMINI_CLI_MODEL"):
            cmd += ["--model", model]
        return cmd

    def parse(self, stdout: str, workdir: Path) -> str:
        data = json.loads(stdout)
        if data.get("error"):
            raise LlmError(_short(str(data["error"])))
        return data.get("response") or ""


# ---------------------------------------------------------------------
# Ücretli API sağlayıcıları (paket yoksa ya da anahtar yoksa atlanır)
# ---------------------------------------------------------------------

class ApiProvider(Provider):
    paid = True
    key_var: str = ""
    package: str = ""

    def available(self) -> str | None:
        if not os.getenv(self.key_var):
            return f"{self.key_var} tanımlı değil"
        try:
            __import__(self.package)
        except ImportError:
            return f"'{self.package}' paketi kurulu değil"
        return None


class AnthropicApiProvider(ApiProvider):
    name = "claude-api"
    key_var = "ANTHROPIC_API_KEY"
    package = "anthropic"
    # Claude Opus 5.5 fiyatı ($/1M token)
    PRICE_IN, PRICE_OUT = 4.0, 20.0

    def complete(self, prompt: str) -> LlmResult:
        import anthropic
        model = os.getenv("CLAUDE_API_MODEL", "claude-opus-5-5")
        client = anthropic.Anthropic(api_key=os.getenv(self.key_var))
        response = client.beta.messages.create(
            model=model,
            max_tokens=16000,
            # Reddedilirse sunucu tarafında uygun modele yönlendir
            betas=["server-side-fallback-2026-07-01"],
            fallbacks="default",
            output_config={"effort": os.getenv("CLAUDE_API_EFFORT", "medium")},
            messages=[{"role": "user", "content": prompt}],
        )
        if response.stop_reason == "refusal":
            raise LlmError("Claude isteği reddetti")
        text = "".join(b.text for b in response.content if b.type == "text")
        cost = None
        if model == "claude-opus-5-5":
            cost = (response.usage.input_tokens * self.PRICE_IN
                    + response.usage.output_tokens * self.PRICE_OUT) / 1_000_000
        return LlmResult(text=text, provider=self.name, paid=True, cost_usd=cost)


class OpenAiApiProvider(ApiProvider):
    name = "openai-api"
    key_var = "OPENAI_API_KEY"
    package = "openai"

    def complete(self, prompt: str) -> LlmResult:
        from openai import OpenAI
        client = OpenAI(api_key=os.getenv(self.key_var))
        response = client.responses.create(model=os.getenv("OPENAI_API_MODEL", "gpt-6.2-sol"), input=prompt)
        return LlmResult(text=response.output_text, provider=self.name, paid=True)


class GeminiApiProvider(ApiProvider):
    name = "gemini-api"
    key_var = "GEMINI_API_KEY"
    package = "google.genai"

    def __init__(self):
        # Anahtar faturalandırması KAPALI bir projeden (AI Studio ücretsiz katman)
        # geliyorsa kota dolunca hata verir, para çekmez. Bunu sadece kullanıcı
        # doğrulayıp GEMINI_API_FREE_TIER=true yazarsa ücretsiz sayarız.
        self.paid = os.getenv("GEMINI_API_FREE_TIER", "").lower() != "true"

    def complete(self, prompt: str) -> LlmResult:
        from google import genai
        client = genai.Client(api_key=os.getenv(self.key_var))
        response = client.models.generate_content(
            model=os.getenv("GEMINI_API_MODEL", "gemini-2.5-flash"), contents=prompt)
        return LlmResult(text=response.text or "", provider=self.name, paid=self.paid)


PROVIDERS: dict[str, type[Provider]] = {
    p.name: p for p in (ClaudeCliProvider, CodexCliProvider, GeminiCliProvider,
                        AnthropicApiProvider, OpenAiApiProvider, GeminiApiProvider)
}


class LlmChain:
    def __init__(self, providers: list[Provider]):
        self.providers = providers

    @classmethod
    def from_env(cls) -> "LlmChain":
        names = [n.strip() for n in os.getenv("LLM_CHAIN", DEFAULT_CHAIN).split(",") if n.strip()]
        unknown = [n for n in names if n not in PROVIDERS]
        if unknown:
            raise ValueError(f"LLM_CHAIN içinde bilinmeyen sağlayıcı: {unknown}")
        return cls([PROVIDERS[n]() for n in names])

    def complete(self, prompt: str, allow_paid: bool = False) -> LlmResult:
        failures: list[str] = []
        paid_waiting: list[str] = []
        for provider in self.providers:
            reason = provider.available()
            if reason:
                failures.append(f"{provider.name}: {reason}")
                continue
            if provider.paid and not allow_paid:
                paid_waiting.append(provider.name)
                continue
            try:
                result = provider.complete(prompt)
                if not result.text.strip():
                    raise LlmError("boş cevap")
                if result.paid:
                    cost = f"~${result.cost_usd:.4f}" if result.cost_usd is not None else "maliyet bilinmiyor"
                    print(f"[ÜCRETLİ API] {provider.name} kullanıldı ({cost})")
                return result
            except Exception as ex:  # sağlayıcı ne fırlatırsa fırlatsın sıradakine geç
                failures.append(f"{provider.name}: {_short(str(ex)) or type(ex).__name__}")
        detail = "; ".join(failures)
        if paid_waiting:
            raise PaidApiApprovalRequired(
                "Abonelikle çalışan modeller cevap veremedi. Ücretli API ile devam etmek için "
                f"onayın gerekiyor ({', '.join(paid_waiting)}). Ayrıntı: {detail}")
        raise LlmError(f"Hiçbir model cevap veremedi. {detail}")


def _short(text: str, limit: int = 200) -> str:
    return " ".join((text or "").split())[:limit]
