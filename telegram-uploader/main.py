import hmac
import json
import os
import tempfile
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import FileResponse
from pyrogram import Client
from starlette.background import BackgroundTask

CONFIG_PATH = Path(os.environ.get("WARD_MANAGER_CONFIG", "config.json"))
config = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
client = Client(
    "ward_manager_uploader",
    api_id=int(config["api_id"]),
    api_hash=config["api_hash"],
    session_string=config["session_string"],
)
MAX_UPLOAD_BYTES = int(config.get("max_upload_bytes", 2 * 1024 * 1024 * 1024))


@asynccontextmanager
async def lifespan(app: FastAPI):
    await client.start()
    try:
        yield
    finally:
        await client.stop()


app = FastAPI(title="Ward Manager Pyrogram Uploader", version="1.0.0", lifespan=lifespan)


def authorize(provided: str | None):
    expected = str(config.get("access_key", ""))
    if not expected or not provided or not hmac.compare_digest(provided, expected):
        raise HTTPException(status_code=401, detail="Invalid uploader API key")


@app.get("/health")
async def health():
    return {"ok": True, "service": "ward-manager-pyrogram"}


@app.post("/upload")
async def upload_document(
    file: UploadFile = File(...),
    patient_name: str = Form(""),
    patient_age: str = Form(""),
    patient_sex: str = Form(""),
    patient_ip: str = Form(""),
    study_date: str = Form(""),
    view: str = Form(""),
    notes: str = Form(""),
    protect_content: bool = Form(True),
    x_api_key: str | None = Header(default=None, alias="X-API-Key"),
):
    authorize(x_api_key)
    temp_path = None
    try:
        suffix = Path(file.filename or "image.bin").suffix[:12]
        with tempfile.NamedTemporaryFile(prefix="wardmanager_", suffix=suffix, delete=False) as tmp:
            temp_path = tmp.name
            total = 0
            while chunk := await file.read(1024 * 1024):
                total += len(chunk)
                if total > MAX_UPLOAD_BYTES:
                    raise HTTPException(status_code=413, detail="File exceeds configured upload limit")
                tmp.write(chunk)
        if total == 0:
            raise HTTPException(status_code=400, detail="Empty upload")
        if patient_name.strip() or patient_ip.strip() or patient_age.strip() or patient_sex.strip() or notes.strip():
            caption = (
                f"Patient: {patient_name or 'Not recorded'}\n"
                f"Age: {patient_age or 'Not recorded'}\n"
                f"Sex: {patient_sex or 'Not recorded'}\n"
                f"IP No: {patient_ip or 'Not recorded'}\n"
                f"Date: {study_date}\nStudy: {view}"
            )
            if notes.strip():
                caption += f"\nNotes: {notes.strip()}"
        else:
            caption = f"Ward Manager imaging backup\nDate: {study_date}\nStudy: {view}"
        message = await client.send_document(
            chat_id=config["channel_id"],
            document=temp_path,
            caption=caption[:1024],
            protect_content=protect_content and bool(config.get("protect_content", True)),
        )
        return {
            "ok": True,
            "telegram_ref": f"pyrogram:{message.id}",
            "message_id": message.id,
            "chat_id": str(message.chat.id),
            "file_name": file.filename,
            "size": total,
        }
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Telegram upload failed: {exc}") from exc
    finally:
        await file.close()
        if temp_path:
            Path(temp_path).unlink(missing_ok=True)


@app.get("/download/{message_id}")
async def download_document(
    message_id: int,
    x_api_key: str | None = Header(default=None, alias="X-API-Key"),
):
    authorize(x_api_key)
    temp_path = None
    try:
        message = await client.get_messages(config["channel_id"], message_id)
        if not message or message.empty or not (message.document or message.video or message.photo):
            raise HTTPException(status_code=404, detail="Telegram media message not found")
        with tempfile.NamedTemporaryFile(prefix="wardmanager_download_", delete=False) as tmp:
            temp_path = tmp.name
        downloaded = await client.download_media(message, file_name=temp_path)
        if not downloaded:
            raise HTTPException(status_code=502, detail="Telegram media download failed")
        media = message.document or message.video or message.photo
        filename = getattr(media, "file_name", None) or f"telegram_{message_id}"
        return FileResponse(
            downloaded,
            filename=filename,
            background=BackgroundTask(Path(downloaded).unlink, missing_ok=True),
        )
    except HTTPException:
        if temp_path:
            Path(temp_path).unlink(missing_ok=True)
        raise
    except Exception as exc:
        if temp_path:
            Path(temp_path).unlink(missing_ok=True)
        raise HTTPException(status_code=502, detail=f"Telegram retrieval failed: {exc}") from exc
