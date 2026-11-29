import re
from typing import List, Optional, Any, Literal
from pydantic import BaseModel, Field, model_validator, field_validator

class AstExtractRequest(BaseModel):
    model_config = {"extra": "ignore"}

    repository_id: Optional[int] = Field(default=1, description="ID kho lưu trữ trong hệ thống")
    file_path: Optional[str] = Field(default="Unknown.java", description="Đường dẫn tương đối của file nguồn Java (vd: src/main/java/.../UserService.java)")
    source_code: Optional[str] = Field(default="", description="Nội dung mã nguồn Java cần phân tích AST")
    commit_hash: Optional[str] = Field(default="mock-commit-hash-001", description="Mã băm commit của mã nguồn")

    @model_validator(mode="before")
    @classmethod
    def normalize_ast_extract(cls, data: Any) -> Any:
        if isinstance(data, dict):
            if data.get("repository_id") is None and data.get("repositoryId") is not None:
                data["repository_id"] = data.get("repositoryId")
            fp = data.get("file_path") or data.get("filePath")
            data["file_path"] = str(fp) if fp is not None else "Unknown.java"
            sc = data.get("source_code") if data.get("source_code") is not None else data.get("sourceCode")
            data["source_code"] = str(sc) if sc is not None else ""
            ch = data.get("commit_hash") or data.get("commitHash")
            data["commit_hash"] = str(ch) if ch is not None else "mock-commit-hash-001"
        return data

class CodeEntityItem(BaseModel):
    model_config = {"extra": "ignore"}

    entity_type: Optional[str] = Field(default="METHOD", description="Loại phần tử mã: CLASS, INTERFACE, ENUM, METHOD, CONSTRUCTOR")
    class_name: Optional[str] = Field(default=None, description="Tên lớp cha hoặc chính lớp này")
    method_name: Optional[str] = Field(default=None, description="Tên hàm/phương thức nếu là METHOD")
    signature: Optional[str] = Field(default="", description="Chữ ký đầy đủ của class/method")
    return_type: Optional[str] = Field(default=None, description="Kiểu dữ liệu trả về nếu là method")
    parameters: Optional[str] = Field(default=None, description="Danh sách tham số (vd: String email, String password)")
    start_line: Optional[int] = Field(default=1, description="Dòng bắt đầu trong file mã nguồn")
    end_line: Optional[int] = Field(default=1, description="Dòng kết thúc trong file mã nguồn")
    doc_status: Optional[str] = Field(default="UNDOCUMENTED", description="Trạng thái tài liệu: DOCUMENTED, UNDOCUMENTED, DRIFTED")
    javadoc: Optional[str] = Field(default=None, description="Tài liệu Javadoc bóc tách từ mã nguồn nếu có")
    annotations: Optional[List[str]] = Field(default=[], description="Danh sách các annotation của class hoặc method (vd: @RestController, @GetMapping)")
    call_targets: Optional[List[str]] = Field(default=[], description="Danh sách các hàm/phương thức được gọi từ entity này")
    extends_class: Optional[str] = Field(default=None, description="Lớp cha kế thừa nếu là Class")
    implements_interfaces: Optional[List[str]] = Field(default=[], description="Danh sách interfaces triển khai")
    imports: Optional[List[str]] = Field(default=[], description="Danh sách thư viện imports liên quan")

    @model_validator(mode="before")
    @classmethod
    def normalize_entity(cls, data: Any) -> Any:
        if isinstance(data, dict):
            if not data.get("entity_type"):
                data["entity_type"] = data.get("entityType") or "METHOD"
            if not data.get("class_name"):
                data["class_name"] = data.get("className")
            if not data.get("method_name"):
                data["method_name"] = data.get("methodName")
            if not data.get("signature"):
                data["signature"] = data.get("sig") or f"{data.get('entity_type', 'METHOD')} {data.get('method_name') or 'element'}()"
            if not data.get("return_type"):
                data["return_type"] = data.get("returnType")
            if data.get("start_line") is None:
                val = data.get("startLine")
                try:
                    data["start_line"] = int(val) if val is not None else 1
                except (ValueError, TypeError):
                    data["start_line"] = 1
            if data.get("end_line") is None:
                val = data.get("endLine")
                try:
                    data["end_line"] = int(val) if val is not None else max(1, int(data.get("start_line") or 1))
                except (ValueError, TypeError):
                    data["end_line"] = max(1, int(data.get("start_line") or 1))
            if not data.get("doc_status"):
                data["doc_status"] = data.get("docStatus") or "UNDOCUMENTED"
            if data.get("annotations") is None:
                data["annotations"] = []
        return data


class AstExtractResponse(BaseModel):
    status: str = Field(default="success")
    mode: str = Field(..., description="Chế độ xử lý: mock hoặc real")
    file_path: str
    commit_hash: str
    total_entities: int
    entities: List[CodeEntityItem]
    imports: Optional[List[str]] = Field(default=[], description="Danh sách imports của file")
    extends_class: Optional[str] = Field(default=None, description="Lớp cha kế thừa nếu có")
    implements_interfaces: Optional[List[str]] = Field(default=[], description="Danh sách interface triển khai")
    call_targets: Optional[List[str]] = Field(default=[], description="Toàn bộ danh sách hàm được gọi trong file")

class AiRuntimeSettings(BaseModel):
    """Cấu hình AI Runtime linh hoạt truyền từ Backend/Settings UI."""
    model_config = {"extra": "ignore", "populate_by_name": True}

    cloud_provider: Optional[str] = Field(default=None, alias="cloudProvider", description="Nhà cung cấp đám mây: gemini")
    api_key: Optional[str] = Field(default=None, alias="apiKey", description="Khóa API Gemini")
    local_ai_url: Optional[str] = Field(default=None, alias="localAiUrl", description="URL dịch vụ Ollama cục bộ")
    local_model: Optional[str] = Field(default=None, alias="localModel", description="Mô hình Ollama cục bộ")
    routing_mode: Optional[str] = Field(default=None, alias="routingMode", description="Chế độ định tuyến: auto, local_only, cloud_only")


class DocGenerateRequest(AiRuntimeSettings):

    template_type: Optional[str] = Field(default="API_REFERENCE", description="Loại mẫu tài liệu: API_REFERENCE, README, MODULE_GUIDE, ADR")
    file_path: Optional[str] = Field(default="README.md", description="Đường dẫn file nguồn tương ứng")
    class_name: Optional[str] = Field(default=None, description="Tên lớp chính cần sinh tài liệu")
    entities: Optional[List[CodeEntityItem]] = Field(default=[], description="Danh sách các entity bóc tách từ AST")
    source_code: Optional[str] = Field(default=None, description="Mã nguồn tham chiếu nếu có")
    commit_hash: Optional[str] = Field(default=None, description="Mã băm commit của mã nguồn")
    provider: Optional[str] = Field(default=None, description="Nhà cung cấp AI: 'auto', 'gemini', hoặc 'ollama' (chạy offline GPU)")

    @model_validator(mode="before")
    @classmethod
    def normalize_request(cls, data: Any) -> Any:
        if isinstance(data, dict):
            if not data.get("file_path"):
                data["file_path"] = data.get("target_path") or data.get("filePath") or data.get("targetPath") or "README.md"
            if not data.get("template_type"):
                data["template_type"] = data.get("templateType") or "API_REFERENCE"
            if not data.get("class_name"):
                data["class_name"] = data.get("className")
            if not data.get("source_code"):
                data["source_code"] = data.get("sourceCode")
            if not data.get("commit_hash"):
                data["commit_hash"] = data.get("commitHash")
            if data.get("entities") is None:
                data["entities"] = []
        return data

class GroundingEvidence(BaseModel):
    file_path: str
    class_name: Optional[str] = None
    method_name: Optional[str] = None
    start_line: Optional[int] = None
    end_line: Optional[int] = None
    commit_hash: Optional[str] = None
    signature: Optional[str] = None
    entity_type: Optional[str] = None

class DocGenerateResponse(BaseModel):
    status: str = Field(default="success")
    mode: str = Field(..., description="Chế độ xử lý: mock hoặc real")
    template_type: str
    file_path: str
    generated_content: str = Field(..., description="Nội dung Markdown tài liệu được sinh")
    confidence_score: float = Field(..., description="Điểm tin cậy của tài liệu sinh bởi AI (0.0 đến 1.0)")
    grounding_evidence: List[GroundingEvidence] = Field(default=[], description="Bằng chứng xác thực liên kết mã nguồn")


# --- Schemas cho Pipeline đối chiếu Code phát hiện hàm thay đổi từ PR (Thành viên 2) ---

class FileDiffItem(BaseModel):
    file_path: str = Field(..., description="Đường dẫn tương đối của file Java (vd: src/main/java/.../UserService.java)")
    base_code: Optional[str] = Field(default="", description="Nội dung mã nguồn ở commit cũ (base)")
    head_code: Optional[str] = Field(default="", description="Nội dung mã nguồn ở commit mới (head)")

class AstDiffRequest(BaseModel):
    repository_id: Optional[int] = Field(default=1, description="ID kho lưu trữ trong hệ thống")
    pr_number: Optional[int] = Field(default=None, description="Số hiệu Pull Request nếu có")
    base_commit_hash: Optional[str] = Field(default="base-hash", description="Mã băm commit base")
    head_commit_hash: Optional[str] = Field(default="head-hash", description="Mã băm commit head")
    files: List[FileDiffItem] = Field(..., description="Danh sách các file cần đối chiếu AST")

class AffectedEntityItem(BaseModel):
    entity_type: str = Field(..., description="METHOD hoặc CONSTRUCTOR")
    class_name: Optional[str] = Field(None, description="Tên class chứa hàm")
    method_name: str = Field(..., description="Tên hàm")
    change_type: str = Field(..., description="DELETED, ADDED, RENAMED, PARAM_CHANGED, RETURN_TYPE_CHANGED, SIGNATURE_CHANGED, BODY_CHANGED")
    impact_level: str = Field(default="MEDIUM", description="Mức độ nghiêm trọng: LOW, MEDIUM, HIGH, CRITICAL")
    old_signature: Optional[str] = None
    new_signature: Optional[str] = None
    old_parameters: Optional[str] = None
    new_parameters: Optional[str] = None
    old_return_type: Optional[str] = None
    new_return_type: Optional[str] = None
    start_line: Optional[int] = None
    end_line: Optional[int] = None
    details: Optional[str] = None

class DiffSummary(BaseModel):
    added: int = 0
    deleted: int = 0
    renamed: int = 0
    modified: int = 0

class FileDiffResult(BaseModel):
    file_path: str
    file_status: str = Field(..., description="MODIFIED, ADDED, DELETED, UNCHANGED")
    class_name: Optional[str] = None
    total_affected: int = 0
    summary: DiffSummary
    affected_entities: List[AffectedEntityItem] = []

class AstDiffResponse(BaseModel):
    status: str = Field(default="success")
    repository_id: Optional[int] = None
    pr_number: Optional[int] = None
    base_commit_hash: str
    head_commit_hash: str
    total_files_analyzed: int
    total_affected_entities: int
    files: List[FileDiffResult]


# ---------------------------------------------------------------------------
# Schemas cho Endpoint /v1/drift/analyze — Phân tích sai lệch ngữ nghĩa (S4-09)
# ---------------------------------------------------------------------------

class DriftAnalyzeRequest(AiRuntimeSettings):
    """Dữ liệu đầu vào gửi Gemini phân tích sai lệch tài liệu."""
    code_diff: str = Field(
        ...,
        description="Code diff (unified diff format) thể hiện thay đổi mã nguồn từ Pull Request/Commit."
    )
    current_doc: str = Field(
        ...,
        description="Nội dung tài liệu hiện tại (Markdown hoặc plain text) đang được lưu trong hệ thống."
    )
    entity_name: Optional[str] = Field(
        default=None,
        description="Tên thực thể mã đang được tài liệu hóa (vd: OrderService, processPayment)."
    )
    entity_type: Optional[str] = Field(
        default=None,
        description="Loại thực thể: CLASS, METHOD, CONSTRUCTOR, ENDPOINT, MODULE."
    )
    file_path: Optional[str] = Field(
        default=None,
        description="Đường dẫn file nguồn Java/Python tương ứng."
    )
    document_id: Optional[int] = Field(
        default=None,
        description="ID tài liệu trong hệ thống LivingDocs."
    )
    repository_id: Optional[int] = Field(
        default=None,
        description="ID kho lưu trữ trong hệ thống."
    )
    pr_number: Optional[int] = Field(
        default=None,
        description="Số Pull Request kích hoạt phân tích."
    )
    commit_hash: Optional[str] = Field(
        default=None,
        description="Mã băm commit head của Pull Request."
    )


class DriftSuggestion(BaseModel):
    """Một đề xuất sửa đổi cụ thể cho một phần của tài liệu."""
    section: str = Field(..., description="Tên mục hoặc heading trong tài liệu cần cập nhật.")
    old_text: str = Field(..., description="Đoạn văn bản cũ cần thay thế.")
    suggested_text: str = Field(..., description="Đoạn văn bản mới AI đề xuất thay thế.")
    reason: str = Field(..., description="Lý do kỹ thuật cần cập nhật đoạn này.")


class DriftAnalyzeResponse(BaseModel):
    """Kết quả phân tích sai lệch tài liệu ngữ nghĩa từ Gemini."""
    status: str = Field(default="success")
    mode: str = Field(default="real", description="Chế độ: real (Gemini API) hoặc mock.")
    entity_name: Optional[str] = Field(None, description="Tên thực thể được phân tích.")
    entity_type: Optional[str] = Field(None, description="Loại thực thể được phân tích.")
    drift_score: float = Field(
        ...,
        ge=0.0, le=1.0,
        description="Điểm sai lệch ngữ nghĩa từ 0.0 (nhất quán) đến 1.0 (hoàn toàn lỗi thời)."
    )
    severity: str = Field(
        ...,
        description="Mức độ: LOW (<0.25), MEDIUM (0.25-0.55), HIGH (0.55-0.80), CRITICAL (>0.80)."
    )
    classification: str = Field(
        ...,
        description="Phân loại: REFERENCE, SIGNATURE hoặc SEMANTIC."
    )
    is_drifted: bool = Field(
        ...,
        description="True nếu tài liệu bị coi là lỗi thời (drift_score >= 0.25)."
    )
    explanation: str = Field(
        ...,
        description="Giải thích từ AI về nguyên nhân sai lệch."
    )
    affected_sections: List[str] = Field(
        default=[],
        description="Danh sách các mục trong tài liệu bị ảnh hưởng."
    )
    suggestions: List[DriftSuggestion] = Field(
        default=[],
        description="Danh sách đề xuất sửa đổi cụ thể cho từng phần tài liệu bị ảnh hưởng."
    )
    model_used: str = Field(
        default="gemini-3.8-flash",
        description="Tên model Gemini đã sử dụng."
    )


# ---------------------------------------------------------------------------
# Schemas cho Endpoint /v1/docs/rewrite-suggestion — AI Gợi ý viết lại tài liệu (S4-10)
# ---------------------------------------------------------------------------

class DocSectionDiffItem(BaseModel):
    """Chi tiết thay đổi ở từng section được AI viết lại."""
    section_title: str = Field(..., description="Tiêu đề mục hoặc heading (vd: 2.1. processPayment)")
    status: str = Field(default="MODIFIED", description="MODIFIED (đã sửa đổi) hoặc UNCHANGED (giữ nguyên)")
    old_content: str = Field(default="", description="Nội dung cũ của section này")
    suggested_content: str = Field(default="", description="Nội dung mới do AI gợi ý viết lại")
    reason: str = Field(default="", description="Lý do kỹ thuật viết lại section này")
    new_content: Optional[str] = Field(default=None, description="Tương đương suggested_content")
    change_reason: Optional[str] = Field(default=None, description="Tương đương reason")

    @model_validator(mode="before")
    @classmethod
    def sync_aliases(cls, data: Any) -> Any:
        if isinstance(data, dict):
            # Sync suggested_content <-> new_content
            if "suggested_content" in data and not data.get("new_content"):
                data["new_content"] = data["suggested_content"]
            elif "new_content" in data and not data.get("suggested_content"):
                data["suggested_content"] = data["new_content"]
            elif "suggested_content" not in data and "new_content" not in data:
                data["suggested_content"] = ""
                data["new_content"] = ""

            # Sync reason <-> change_reason
            if "reason" in data and not data.get("change_reason"):
                data["change_reason"] = data["reason"]
            elif "change_reason" in data and not data.get("reason"):
                data["reason"] = data["change_reason"]
            elif "reason" not in data and "change_reason" not in data:
                data["reason"] = ""
                data["change_reason"] = ""
        return data


class DocRewriteRequest(AiRuntimeSettings):
    """Yêu cầu AI viết lại tài liệu dựa trên code diff mới."""
    current_doc: str = Field(
        ...,
        description="Toàn bộ nội dung tài liệu Markdown hiện tại cần cập nhật"
    )
    code_diff: str = Field(
        ...,
        description="Unified code diff hoặc danh sách thay đổi mã nguồn mới nhất"
    )
    affected_sections: Optional[List[str]] = Field(
        default=[],
        description="Danh sách các phần tài liệu bị ảnh hưởng cần viết lại"
    )
    file_path: Optional[str] = Field(
        default=None,
        description="Đường dẫn file mã nguồn tương ứng (vd: src/main/java/.../OrderService.java)"
    )
    entity_name: Optional[str] = Field(
        default=None,
        description="Tên thực thể mã nguồn chính (vd: OrderService)"
    )
    commit_hash: Optional[str] = Field(
        default="head-commit",
        description="Mã băm commit của phiên bản code mới"
    )
    instruction: Optional[str] = Field(
        default=None,
        description="Yêu cầu bổ sung cho AI (vd: nhấn mạnh ngoại lệ, giữ phong cách ngắn gọn...)"
    )


class DocRewriteResponse(BaseModel):
    """Kết quả tài liệu đã được AI viết lại thông minh."""
    status: str = Field(default="success")
    mode: str = Field(default="real", description="Chế độ xử lý: real, smart-rewrite-fallback hoặc mock")
    original_doc_length: int = Field(..., description="Số ký tự của tài liệu ban đầu")
    rewritten_doc_length: int = Field(..., description="Số ký tự của tài liệu sau khi viết lại")
    updated_doc: str = Field(
        ...,
        description="Toàn bộ nội dung tài liệu Markdown đã cập nhật, giữ nguyên các phần không bị ảnh hưởng"
    )
    summary_of_changes: str = Field(
        ...,
        description="Tóm tắt ngắn gọn các điểm đã cập nhật trong tài liệu (1-3 câu)"
    )
    modified_sections_count: int = Field(
        ...,
        description="Số lượng mục/section đã được cập nhật nội dung mới"
    )
    unchanged_sections_count: int = Field(
        ...,
        description="Số lượng mục/section được giữ nguyên hoàn toàn"
    )
    section_diffs: List[DocSectionDiffItem] = Field(
        default=[],
        description="Chi tiết đối chiếu từng section cũ và mới"
    )
    suggestions: List[DocSectionDiffItem] = Field(
        default=[],
        description="Danh sách các mục đề xuất viết lại (chứa section_title, old_content, suggested_content, reason)"
    )
    model_used: str = Field(
        default="gemini-3.8-flash",
        description="Model Gemini hoặc thuật toán phân tích đã thực hiện viết lại"
    )


class ChatMessageItem(BaseModel):
    role: str = Field(default="user", description="Vai trò: user, assistant, system")
    content: str = Field(..., description="Nội dung tin nhắn")


class ContextChunkItem(BaseModel):
    model_config = {"extra": "ignore", "populate_by_name": True}
    source_path: Optional[str] = Field(default=None, alias="sourcePath", description="Đường dẫn file tài liệu")
    title: Optional[str] = Field(default=None, description="Tiêu đề mục hoặc heading")
    content: str = Field(..., description="Nội dung trích đoạn ngữ cảnh")


class ChatCodeEntityItem(BaseModel):
    model_config = {"extra": "ignore", "populate_by_name": True}
    file_path: Optional[str] = Field(default=None, alias="filePath", description="Đường dẫn file mã nguồn")
    signature: Optional[str] = Field(default=None, description="Chữ ký hàm/lớp")
    docstring: Optional[str] = Field(default=None, description="Tài liệu/comment của thực thể")


class ChatRequest(AiRuntimeSettings):
    message: str = Field(..., description="Câu hỏi hoặc yêu cầu của người dùng")
    history: Optional[List[ChatMessageItem]] = Field(default=[], description="Lịch sử các tin nhắn trước")
    system_prompt: Optional[str] = Field(default=None, description="System prompt tùy chỉnh nếu có")
    context_chunks: Optional[List[ContextChunkItem]] = Field(default=[], alias="contextChunks", description="Danh sách các đoạn tri thức Markdown")
    code_entities: Optional[List[ChatCodeEntityItem]] = Field(default=[], alias="codeEntities", description="Danh sách các thực thể code AST")


class ChatResponse(BaseModel):
    status: str = Field(default="success")
    reply: str = Field(..., description="Nội dung câu trả lời của trợ lý AI")
    provider: str = Field(default="gemini", description="Mô hình / dịch vụ AI xử lý: gemini, ollama, fallback")
    model: str = Field(default="gemini-3.8-flash", description="Tên mô hình cụ thể")
    citations: List[str] = Field(default=[], description="Danh sách các nguồn tài liệu hoặc mã nguồn được trích dẫn")


_CONTROL_CHARS_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")


class TextToSqlContext(BaseModel):
    model_config = {"extra": "ignore", "populate_by_name": True}

    workspace_id: Optional[int] = Field(default=None, alias="workspaceId")
    repository_id: Optional[int] = Field(default=None, alias="repositoryId")
    user_id: Optional[int] = Field(default=None, alias="userId")


class TextToSqlRequest(AiRuntimeSettings):
    question: str = Field(..., description="Câu hỏi của người dùng")
    schema_ddl: Optional[str] = Field(default=None, alias="schemaDdl")
    context: Optional[TextToSqlContext] = Field(default=None)
    history: Optional[List[ChatMessageItem]] = Field(default=[])
    context_chunks: Optional[List[ContextChunkItem]] = Field(default=[], alias="contextChunks")
    code_entities: Optional[List[ChatCodeEntityItem]] = Field(default=[], alias="codeEntities")
    provider: Optional[str] = Field(default=None)

    @field_validator("question")
    @classmethod
    def validate_question(cls, value: str) -> str:
        cleaned = _CONTROL_CHARS_RE.sub("", value or "").strip()
        if not cleaned:
            raise ValueError("question must not be blank")
        return cleaned


class TextToSqlResponse(BaseModel):
    status: str = Field(default="success")
    intent: Literal["SQL_QUERY", "GENERAL_CHAT"]
    sql: Optional[str] = Field(default=None)
    reply: Optional[str] = Field(default=None)
    provider: str = Field(default="gemini")
    model: str = Field(default="gemini-3.8-flash")
    citations: List[str] = Field(default=[])


# ---------------------------------------------------------------------------
# Schemas cho Endpoint /v1/embeddings — Vector Embedding 768 chiều (R1)
# ---------------------------------------------------------------------------

class EmbeddingRequest(AiRuntimeSettings):
    text: str = Field(..., description="Văn bản cần tạo vector embedding")
    provider: Optional[str] = Field(default="auto", description="Nhà cung cấp: auto, gemini, hoặc ollama")


class EmbeddingResponse(BaseModel):
    embedding: List[float] = Field(..., description="Vector embedding 768 chiều chuẩn hóa L2")
    dimension: int = Field(default=768, description="Số chiều của vector")
    provider: str = Field(..., description="Nhà cung cấp đã tạo embedding: gemini hoặc ollama")
    model: str = Field(..., description="Tên mô hình đã sử dụng")


# ---------------------------------------------------------------------------
# Schemas cho Endpoint /v1/rag/chunk — Phân đoạn Markdown & Code AST (R1)
# ---------------------------------------------------------------------------

class RagChunkItem(BaseModel):
    chunk_id: str = Field(..., description="ID định danh duy nhất của chunk")
    title: str = Field(..., description="Tiêu đề mục hoặc chữ ký hàm/lớp")
    chunk_type: str = Field(..., description="Loại chunk: HEADING hoặc CODE_ENTITY")
    content: str = Field(..., description="Nội dung văn bản của chunk")
    start_line: int = Field(default=1, description="Dòng bắt đầu")
    end_line: int = Field(default=1, description="Dòng kết thúc")
    char_count: int = Field(..., description="Số lượng ký tự")


class RagChunkRequest(BaseModel):
    model_config = {"extra": "ignore", "populate_by_name": True}

    content: str = Field(..., description="Nội dung cần phân đoạn (Markdown hoặc Mã nguồn)")
    content_type: str = Field(default="MARKDOWN", description="MARKDOWN hoặc CODE")
    source_path: Optional[str] = Field(default="document.md", alias="sourcePath", description="Đường dẫn file nguồn")
    max_chunk_size: int = Field(default=1500, alias="maxChunkSize", description="Kích thước tối đa mỗi chunk (ký tự)")


class RagChunkResponse(BaseModel):
    chunks: List[RagChunkItem] = Field(default=[], description="Danh sách các chunk sau khi phân đoạn")
    total_chunks: int = Field(..., description="Tổng số chunk tạo thành")


