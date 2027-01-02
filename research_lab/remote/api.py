"""FastAPI v1 transport. All endpoints and WebSocket upgrades require bearer auth."""
from contextlib import asynccontextmanager
import asyncio
from hashlib import sha256
from hmac import compare_digest
from threading import BoundedSemaphore
from typing import Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Query, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, ConfigDict
from starlette.concurrency import run_in_threadpool

from research_lab import RULESET
from . import API_VERSION
from .config import Config
from .inference import ResearchState
from .worker import ResearchWorker, Busy, Conflict

MAX_BODY = 16 * 1024


class BodyLimit:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] not in {"POST", "PUT", "PATCH"}:
            await self.app(scope, receive, send)
            return
        body = bytearray()
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            chunk = message.get("body", b"")
            if len(body) + len(chunk) > MAX_BODY:
                await JSONResponse({"detail": "request body too large"}, 413)(scope, receive, send)
                return
            body.extend(chunk)
            if not message.get("more_body"):
                break
        delivered = False

        async def replay_receive():
            nonlocal delivered
            if not delivered:
                delivered = True
                return {"type": "http.request", "body": bytes(body), "more_body": False}
            return await receive()

        await self.app(scope, replay_receive, send)


class InferenceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    state: ResearchState
    seed: int = Field(default=0, ge=0, le=2**32 - 1)


class TrainRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    episodes: int = Field(ge=1, le=100_000)
    evaluation_seed: int = Field(default=2027, ge=0, le=2**32 - 1)


def make_app(config: Config) -> FastAPI:
    if not config.tokens or any(len(t) < 32 for t in config.tokens):
        raise ValueError("server requires a random token")
    hashes = tuple(sha256(t.encode()).digest() for t in config.tokens)
    sockets = BoundedSemaphore(config.max_websockets)

    def authorized(header: str | None) -> bool:
        if header is None or not header.startswith("Bearer ") or len(header) > 263:
            return False
        candidate = sha256(header[7:].encode()).digest()
        matched = False
        for expected in hashes:
            matched |= compare_digest(expected, candidate)
        return matched

    def auth(authorization: str | None = Header(default=None)):
        if not authorized(authorization):
            raise HTTPException(401, "authentication required", headers={"WWW-Authenticate": "Bearer"})

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        app.state.worker = ResearchWorker(config)
        try:
            yield
        finally:
            await run_in_threadpool(app.state.worker.close)

    app = FastAPI(title="TFT AI Research Lab", version=API_VERSION,
                  docs_url=None, redoc_url=None, openapi_url=None,
                  lifespan=lifespan)
    app.add_middleware(BodyLimit)

    def worker() -> ResearchWorker:
        return app.state.worker

    @app.get("/v1/health", dependencies=[Depends(auth)])
    def health():
        return {"status": "ok", "api_version": API_VERSION, "ruleset": RULESET}

    @app.get("/v1/status", dependencies=[Depends(auth)])
    def status():
        return worker().status()

    @app.post("/v1/infer", dependencies=[Depends(auth)])
    def infer(request: InferenceRequest):
        try:
            return worker().infer(request.state, request.seed)
        except Busy as exc:
            raise HTTPException(429, str(exc), headers={"Retry-After": "1"}) from exc

    @app.post("/v1/training/start", dependencies=[Depends(auth)])
    def train(request: TrainRequest):
        try:
            return worker().start(request.episodes, request.evaluation_seed)
        except Conflict as exc:
            raise HTTPException(409, str(exc)) from exc

    @app.post("/v1/training/{action}", dependencies=[Depends(auth)])
    def control(action: Literal["pause", "resume", "stop"]):
        try:
            return worker().control(action)
        except Conflict as exc:
            raise HTTPException(409, str(exc)) from exc

    @app.get("/v1/models", dependencies=[Depends(auth)])
    def models():
        return {"models": worker().models()}

    @app.post("/v1/models/{model_id}/activate", dependencies=[Depends(auth)])
    def activate(model_id: str):
        try:
            return worker().activate(model_id)
        except (ValueError, FileNotFoundError) as exc:
            raise HTTPException(404, "model unavailable") from exc

    @app.get("/v1/history", dependencies=[Depends(auth)])
    def history(limit: int = Query(20, ge=1, le=100)):
        return {"experiments": worker().history.experiments(limit)}

    @app.get("/v1/logs", dependencies=[Depends(auth)])
    def logs(limit: int = Query(30, ge=1, le=100)):
        return {"logs": worker().history.logs(limit)}

    @app.get("/v1/inferences", dependencies=[Depends(auth)])
    def inferences(limit: int = Query(20, ge=1, le=100)):
        return {"inferences": worker().history.inferences(limit)}

    @app.websocket("/v1/ws")
    async def stream(websocket: WebSocket):
        if not authorized(websocket.headers.get("Authorization")):
            await websocket.close(code=1008)
            return
        if not sockets.acquire(blocking=False):
            await websocket.close(code=1013)
            return
        try:
            await websocket.accept()
            while True:
                data = await run_in_threadpool(worker().status)
                await websocket.send_json({"type": "status", "data": data})
                try:
                    message = await asyncio.wait_for(websocket.receive(), timeout=2)
                    if message["type"] == "websocket.disconnect":
                        break
                    # Status channel is server-to-client only.
                    await websocket.close(code=1008)
                    break
                except asyncio.TimeoutError:
                    continue
        except (WebSocketDisconnect, RuntimeError):
            pass
        finally:
            sockets.release()

    return app
