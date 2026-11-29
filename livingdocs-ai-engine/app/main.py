import logging
from fastapi import FastAPI, Request
from fastapi.encoders import jsonable_encoder
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.middleware.cors import CORSMiddleware
from app.core.config import get_settings
from app.api.endpoints import router as api_router

settings = get_settings()
logger = logging.getLogger("uvicorn.error")

app = FastAPI(
    title="LivingDocs AI Engine API",
    description="Dịch vụ AI phân tích mã nguồn (AST Extraction), phát hiện sai lệch tài liệu (Drift Detection) và tự động sinh tài liệu hỗ trợ bởi LLM.",
    version="1.0.0",
    docs_url="/docs",
    redoc_url="/redoc"
)

# Exception handler ghi log rõ ràng khi gặp lỗi validation (422)
@app.exception_handler(RequestValidationError)
async def validation_exception_handler(request: Request, exc: RequestValidationError):
    logger.warning(f"[422 Validation Error] Path: {request.url.path} Errors: {exc.errors()}")
    return JSONResponse(
        status_code=422,
        content={"detail": jsonable_encoder(exc.errors()), "message": "Dữ liệu yêu cầu không hợp lệ hoặc thiếu trường bắt buộc."}
    )

# Cấu hình CORS để Spring Boot Backend và Next.js Frontend gọi API thoải mái
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

# Endpoint kiểm tra sức khỏe dịch vụ
@app.get("/health", tags=["Health Check"], summary="Kiểm tra trạng thái dịch vụ")
async def health_check():
    return {
        "status": "UP",
        "service": "livingdocs-ai-engine",
        "mode": settings.mode,
        "version": "1.0.0"
    }

# Đăng ký các router nghiệp vụ
app.include_router(api_router)

if __name__ == "__main__":
    import uvicorn
    uvicorn.run("app.main:app", host=settings.host, port=settings.port, reload=True)
