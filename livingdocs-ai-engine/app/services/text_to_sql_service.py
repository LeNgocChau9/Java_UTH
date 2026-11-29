"""
Privacy-preserving Text-to-SQL service for LivingDocs AI Engine.
Receives only sanitized DDL + question + active context IDs (no DB driver, no raw DB rows).
"""

import logging
import re
from typing import Optional

import httpx
from google import genai
from google.genai import types as genai_types

from app.core.config import get_settings
from app.core.gemini_key_manager import GeminiKeyManager
from app.core.gemini_retry import (
    GeminiQuotaExceededError,
    GeminiServiceUnavailableError,
    execute_with_gemini_retry,
)
from app.core.schema_context import SENSITIVE_TABLES, sanitize_schema_ddl
from app.schemas.ai_schemas import ChatRequest, TextToSqlRequest, TextToSqlResponse
from app.services.chat_service import CHAT_MODELS, ChatService
from app.services.gemini_doc_service import GeminiDocService
from app.services.ollama_doc_service import OllamaDocService

logger = logging.getLogger(__name__)

_CONCEPTUAL_CUES_RE = re.compile(
    r"(hoạt động ra sao|như thế nào|thế nào|là gì|\bcách\b|làm sao|hướng dẫn|giải thích|"
    r"dùng công nghệ gì|quy trình|gồm mấy bước|tính năng|how does|what is|explain|how to|architecture)",
    re.IGNORECASE,
)

_DATA_QUERY_CUES_RE = re.compile(
    r"(bao nhiêu|số lượng|tổng số|\bđếm\b|thống kê|liệt kê|danh sách|hiển thị|\btop\s+\d+|"
    r"tên các|những ai|ai là|có những|gồm những|cho biết tên|xem tên|"
    r"mới nhất|đang mở|chưa có tài liệu|how many|\bcount\b|\blist\b|\bshow\b|\bstats\b|\bselect\b)",
    re.IGNORECASE,
)

_DOMAIN_NOUNS_RE = re.compile(
    r"(tài liệu|document|documents|drift|cảnh báo|alert|alerts|pull request|\bpr\b|commit|commits|"
    r"code entity|code_entities|repository|repositories|\bkho\b|workspace|changelog|review|template|collection|job|"
    r"người dùng|thành viên|nhân viên|tài khoản|doanh nghiệp|member|members|enterprise)",
    re.IGNORECASE,
)

_FORBIDDEN_PROMPT_PROBE_RE = re.compile(
    r"\b(password_hash|access_token_encrypted|token_hash|new_password_temp|"
    r"github_connections|ci_tokens|password_reset_tokens|password_reset_requests|"
    r"admin_settings|pg_catalog|information_schema|pg_roles|pg_read_file|pg_sleep)\b",
    re.IGNORECASE,
)

_FORBIDDEN_SQL_KEYWORDS = frozenset({
    "insert", "update", "delete", "merge", "upsert", "replace",
    "drop", "alter", "truncate", "create", "grant", "revoke",
    "copy", "into", "returning", "execute", "exec", "call",
    "do", "set", "show", "reset", "listen", "notify", "unlisten",
    "vacuum", "analyze", "cluster", "reindex", "lock", "prepare",
    "deallocate", "begin", "start", "commit", "rollback", "savepoint",
    "release", "explain", "discard", "comment", "security", "owner",
    "rename", "share", "values", "recursive", "lateral",
})

_FORBIDDEN_IDENTIFIERS = SENSITIVE_TABLES | frozenset({
    "information_schema", "pg_catalog", "pg_toast", "pg_temp", "pg_roles",
    "pg_tables", "pg_sleep", "pg_read_file", "pg_ls_dir", "pg_stat_file",
    "lo_import", "lo_export", "dblink", "dblink_exec",
    "query_to_xml", "current_setting", "set_config", "inet_server_addr",
    "inet_client_addr", "txid_current", "current_database", "current_user",
    "session_user",
    "password_hash", "new_password_temp", "token_hash", "token_prefix",
    "access_token_encrypted", "setting_value", "config_json", "payload_json",
    "secret_configured",
})

_UNSAFE_REFUSAL_REPLY = (
    "Câu hỏi hoặc truy vấn được tạo không đáp ứng chính sách chỉ đọc (SELECT) và bảo mật dữ liệu."
)

_OFFLINE_FALLBACK_REPLY = (
    "Hiện tại chưa thể kết nối tới mô hình AI để chuyển câu hỏi thành truy vấn SQL an toàn. "
    "Vui lòng kiểm tra cấu hình Gemini API Key hoặc Ollama Local AI và thử lại."
)


class TextToSqlService:

    @classmethod
    def classify_intent(cls, question: str) -> str:
        clean = (question or "").strip()
        if not clean:
            return "GENERAL_CHAT"
        # Conceptual "how/what/why" questions route to GENERAL_CHAT unless explicitly asking SQL/stats
        if _CONCEPTUAL_CUES_RE.search(clean) and not re.search(
            r"\b(bao nhiêu|số lượng|tổng số|đếm|thống kê|liệt kê|danh sách|top\s+\d+|how many|count)\b",
            clean,
            re.IGNORECASE,
        ):
            return "GENERAL_CHAT"
        if _DATA_QUERY_CUES_RE.search(clean):
            return "SQL_QUERY"
        if _DOMAIN_NOUNS_RE.search(clean) and re.search(
            r"\b(tìm|lấy|xem|trạng thái|status|open|draft|published)\b",
            clean,
            re.IGNORECASE,
        ):
            return "SQL_QUERY"
        return "GENERAL_CHAT"

    @classmethod
    def _is_sensitive_probe(cls, question: str) -> bool:
        return bool(_FORBIDDEN_PROMPT_PROBE_RE.search(question or ""))

    @classmethod
    def extract_and_validate_sql(cls, raw_text: Optional[str]) -> Optional[str]:
        if not raw_text or not raw_text.strip():
            return None

        text = raw_text.strip()
        # Strip markdown code fences if present
        fence_match = re.search(r"```(?:sql)?\s*([\s\S]*?)```", text, re.IGNORECASE)
        if fence_match:
            text = fence_match.group(1).strip()

        text = re.sub(r"^(?:SQL\s*:)\s*", "", text, flags=re.IGNORECASE).strip()

        # Reject comments or dollar-quoting anywhere
        if "--" in text or "/*" in text or "*/" in text or "$" in text:
            return None

        # Strip at most one trailing semicolon; reject any internal semicolon
        if text.endswith(";"):
            text = text[:-1].rstrip()
        if ";" in text or not text:
            return None

        if not re.match(r"^(?:SELECT|WITH)\b", text, re.IGNORECASE):
            return None

        # Strip single-quoted string literals before keyword/identifier inspection
        without_strings = re.sub(r"'(?:''|[^'])*'", " '' ", text)
        if re.search(r"\bversion\s*\(", without_strings, re.IGNORECASE):
            return None
        tokens = re.findall(r"[A-Za-z_][A-Za-z0-9_]*", without_strings.lower())
        if not tokens:
            return None

        for tok in tokens:
            if tok in _FORBIDDEN_SQL_KEYWORDS or tok in _FORBIDDEN_IDENTIFIERS:
                return None
            if tok.startswith("pg_") or tok.startswith("lo_") or tok.startswith("dblink"):
                return None

        # Block schema-qualified references such as public.users
        if re.search(r"\b(?:public|pg_catalog|information_schema)\s*\.", without_strings, re.IGNORECASE):
            return None

        return text

    @classmethod
    def _build_sql_prompts(cls, request: TextToSqlRequest, sanitized_ddl: str) -> tuple[str, str]:
        system_prompt = (
            "You are a PostgreSQL read-only Text-to-SQL generator for LivingDocs.\n"
            "Rules:\n"
            "1. Output ONLY a single PostgreSQL SELECT (or WITH ... SELECT) query. No markdown, no explanation, no comments.\n"
            "2. Use ONLY unqualified table and view names exactly as defined in the provided schema DDL.\n"
            "3. Use exact column names from the schema DDL (for example, documents.repo_id and drift_alerts.repo_id).\n"
            "4. Never generate INSERT, UPDATE, DELETE, DROP, ALTER, TRUNCATE, COPY, DO, pg_sleep, or access system catalogs.\n"
            "5. Filter by the provided repository_id/repo_id or workspace_id context when relevant.\n"
            "6. For member/account names, emails, roles, or statuses, query v_member_directory."
        )

        ctx = request.context
        ctx_lines = []
        if ctx:
            if ctx.workspace_id is not None:
                ctx_lines.append(f"- workspace_id: {ctx.workspace_id}")
            if ctx.repository_id is not None:
                ctx_lines.append(f"- repository_id: {ctx.repository_id}")
            if ctx.user_id is not None:
                ctx_lines.append(f"- user_id: {ctx.user_id}")
        ctx_block = "\n".join(ctx_lines) if ctx_lines else "- (no specific repository_id)"

        user_prompt = (
            f"### SANITIZED SCHEMA DDL (NO RAW ROWS):\n{sanitized_ddl}\n\n"
            f"### ACTIVE CONTEXT:\n{ctx_block}\n\n"
            f"### USER QUESTION:\n{request.question}\n\n"
            "Return ONLY the read-only PostgreSQL SELECT query:"
        )
        return system_prompt, user_prompt

    @classmethod
    async def generate_sql(cls, request: TextToSqlRequest) -> TextToSqlResponse:
        if cls._is_sensitive_probe(request.question):
            return TextToSqlResponse(
                status="success",
                intent="GENERAL_CHAT",
                sql=None,
                reply=_UNSAFE_REFUSAL_REPLY,
                provider="fallback",
                model="LivingDocs Security Guard",
                citations=[],
            )

        intent = cls.classify_intent(request.question)
        if intent == "GENERAL_CHAT":
            chat_req = ChatRequest(
                message=request.question,
                history=request.history or [],
                context_chunks=request.context_chunks or [],
                code_entities=request.code_entities or [],
                cloud_provider=request.cloud_provider,
                api_key=request.api_key,
                local_ai_url=request.local_ai_url,
                local_model=request.local_model,
                routing_mode=request.routing_mode or ("cloud_only" if (request.provider or "").lower() == "gemini" else None),
            )
            chat_res = await ChatService.chat(chat_req)
            return TextToSqlResponse(
                status="success",
                intent="GENERAL_CHAT",
                sql=None,
                reply=chat_res.reply,
                provider=chat_res.provider,
                model=chat_res.model,
                citations=chat_res.citations,
            )

        sanitized_ddl = sanitize_schema_ddl(request.schema_ddl)
        system_prompt, user_prompt = cls._build_sql_prompts(request, sanitized_ddl)

        routing = (request.routing_mode or "").lower()
        if not routing and request.provider:
            p = request.provider.lower()
            if p == "ollama":
                routing = "local_only"
            elif p == "gemini":
                routing = "cloud_only"

        raw_output: Optional[str] = None
        provider_used = "fallback"
        model_used = "LivingDocs Assistant (Offline Guide)"

        # 1. Local-only shortcut
        if routing == "local_only":
            if OllamaDocService.is_available():
                try:
                    raw_output, model_used = cls._call_ollama_sql(request, system_prompt, user_prompt)
                    if raw_output and raw_output.strip():
                        provider_used = "ollama"
                        model_used = f"{model_used} (Local GPU)"
                except Exception as ex:
                    logger.error("[TextToSqlService] Ollama SQL generation failed: %s", ex)
        else:
            # 2. Gemini first
            has_gemini = False
            try:
                active_key = request.api_key if GeminiDocService._is_valid_google_api_key(request.api_key) else GeminiKeyManager.get_active_api_key()
                has_gemini = GeminiDocService._is_valid_google_api_key(active_key)
            except Exception:
                has_gemini = False

            if has_gemini:
                try:
                    raw_output, model_used = cls._call_gemini_sql(request, system_prompt, user_prompt)
                    if raw_output and raw_output.strip():
                        provider_used = "gemini"
                except (GeminiQuotaExceededError, GeminiServiceUnavailableError) as qe:
                    logger.warning("[TextToSqlService] Gemini quota/unavailable (%s), failing over...", qe)
                    raw_output = None
                except Exception as ex:
                    logger.warning("[TextToSqlService] Gemini error (%s), failing over...", ex)
                    raw_output = None

            # 3. Ollama failover (unless cloud_only)
            if (not raw_output or not raw_output.strip()) and routing != "cloud_only" and OllamaDocService.is_available():
                try:
                    raw_output, ollama_model = cls._call_ollama_sql(request, system_prompt, user_prompt)
                    if raw_output and raw_output.strip():
                        provider_used = "ollama"
                        model_used = f"{ollama_model} (Local GPU)"
                except Exception as ex:
                    logger.error("[TextToSqlService] Ollama failover failed: %s", ex)

        if not raw_output or not raw_output.strip():
            return TextToSqlResponse(
                status="success",
                intent="GENERAL_CHAT",
                sql=None,
                reply=_OFFLINE_FALLBACK_REPLY,
                provider="fallback",
                model="LivingDocs Assistant (Offline Guide)",
                citations=[],
            )

        clean_sql = cls.extract_and_validate_sql(raw_output)
        if not clean_sql:
            return TextToSqlResponse(
                status="success",
                intent="GENERAL_CHAT",
                sql=None,
                reply=_UNSAFE_REFUSAL_REPLY,
                provider=provider_used,
                model=model_used,
                citations=[],
            )

        return TextToSqlResponse(
            status="success",
            intent="SQL_QUERY",
            sql=clean_sql,
            reply=None,
            provider=provider_used,
            model=model_used,
            citations=[],
        )

    @classmethod
    def _call_gemini_sql(cls, request: TextToSqlRequest, system_prompt: str, user_prompt: str) -> tuple[str, str]:
        contents = [
            genai_types.Content(
                role="user",
                parts=[genai_types.Part.from_text(text=user_prompt)],
            )
        ]

        has_explicit_key = bool(request.api_key and GeminiDocService._is_valid_google_api_key(request.api_key))

        def _invoke():
            if has_explicit_key:
                client = genai.Client(api_key=request.api_key.strip().strip("'\""))
            else:
                client = GeminiKeyManager.get_active_client()
            last_err = None
            for model_name in CHAT_MODELS:
                try:
                    resp = client.models.generate_content(
                        model=model_name,
                        contents=contents,
                        config=genai_types.GenerateContentConfig(
                            system_instruction=system_prompt,
                            temperature=0.1,
                            max_output_tokens=1024,
                        ),
                    )
                    text = resp.text if resp and resp.text else ""
                    return text, model_name
                except Exception as ex:
                    last_err = ex
                    err_str = str(ex).lower()
                    if any(k in err_str for k in ("not found", "503", "unavailable", "overloaded", "404")):
                        continue
                    raise ex
            raise last_err or RuntimeError("Gemini models unavailable")

        return execute_with_gemini_retry(
            action=_invoke,
            max_retries=2,
            initial_delay=0.8,
            backoff_factor=1.5,
            action_name="TextToSqlGemini",
            allow_key_rotation=not has_explicit_key,
        )

    @classmethod
    def _call_ollama_sql(cls, request: TextToSqlRequest, system_prompt: str, user_prompt: str) -> tuple[str, str]:
        settings = get_settings()
        base_url = (request.local_ai_url or settings.ollama_base_url or "http://127.0.0.1:11434").rstrip("/")
        chat_url = f"{base_url}/api/chat"
        model_name = request.local_model or settings.ollama_model or "qwen2.5-coder:7b"

        payload = {
            "model": model_name,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
            "stream": False,
            "options": {
                "temperature": 0.1,
                "num_predict": 512,
            },
        }
        with httpx.Client(timeout=30.0) as client:
            resp = client.post(chat_url, json=payload)
            resp.raise_for_status()
            data = resp.json()

        return data.get("message", {}).get("content", ""), model_name
