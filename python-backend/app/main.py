"""FastAPI 应用入口：装配依赖、挂载 API 与前端静态页面。"""
from __future__ import annotations

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from app.agent.orchestrator import AgentOrchestrator
from app.agent.validator import ResultValidator
from app.api.routes import router as api_router
from app.cache import Cache
from app.config import BASE_DIR, get_settings
from app.db import SessionLocal
from app.retrieval.embedder import create_embedder
from app.retrieval.hybrid import StandardRetriever
from app.retrieval.index import VectorIndex
from app.services.work_order_service import WorkOrderService

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
logger = logging.getLogger("app.main")


@asynccontextmanager
async def lifespan(app: FastAPI):
    settings = get_settings()
    cache = Cache(settings)
    embedder = create_embedder(settings)
    index = VectorIndex.load()
    retriever = StandardRetriever(SessionLocal, embedder, index)
    validator = ResultValidator(SessionLocal)
    orchestrator = AgentOrchestrator(settings, SessionLocal, retriever, cache=cache, validator=validator)

    app.state.settings = settings
    app.state.cache = cache
    app.state.retriever = retriever
    app.state.validator = validator
    app.state.orchestrator = orchestrator
    app.state.work_order_service = WorkOrderService(SessionLocal, cache, validator)

    logger.info(
        "启动完成：cache=%s llm=%s embedder=%s vector_index=%s",
        cache.backend,
        settings.llm_model if orchestrator.llm is not None else "fallback",
        embedder.name,
        index.size if index is not None else 0,
    )
    yield


def create_app() -> FastAPI:
    settings = get_settings()
    app = FastAPI(
        title=settings.app_name,
        version=settings.app_version,
        description="基于真实设备台账、检查标准与历史工单的港口设备检修智能体（单 Agent + 6 工具 + 混合检索 + 降级兜底）",
        lifespan=lifespan,
    )
    app.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origin_list,
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )
    app.include_router(api_router)

    web_dir = BASE_DIR / "web"
    assets_dir = web_dir / "assets"
    if assets_dir.is_dir():
        app.mount("/assets", StaticFiles(directory=assets_dir), name="assets")
    app.mount("/static", StaticFiles(directory=web_dir), name="static")

    @app.get("/", include_in_schema=False)
    def index() -> FileResponse:
        return FileResponse(web_dir / "index.html")

    return app


app = create_app()