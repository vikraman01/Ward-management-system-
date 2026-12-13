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


def _env_bool(name: str, default: bool) -> bool:
    value = os.environ.get(name)
    if value is None:
        return default
    normalized = value.strip().lower()
    if normalized in {"1", "true", "yes", "on"}:
        return True
    if normalized in {"0", "false", "no", "off"}:
        return False
    raise RuntimeError(f"{name} must be true or false")


def load_config() -> dict:
    """Load private JSON config, with environment variables taking precedence."""
    if CONFIG_PATH.is_file():
        values = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    else:
        if os.environ.get("WARD_MANAGER_CONFIG"):
            raise FileNotFoundError(f"WARD_MANAGER_CONFIG file does not exist: {CONFIG_PATH}")
        values = {}
    if not isinstance(values, dict):
        raise RuntimeError("Telegram uploader config must be a JSON object")

    env_values = {
        "api_id": "TELEGRAM_API_ID",
        "api_hash": "TELEGRAM_API_HASH",
        "session_string": "TELEGRAM_SESSION_STRING",
        "channel_id": "TELEGRAM_CHANNEL_ID",
        "access_key": "UPLOADER_ACCESS_KEY",
        "max_upload_bytes": "MAX_UPLOAD_BYTES",
    }
    for config_key, env_key in env_values.items():
        value = os.environ.get(env_key)
        if value is not None and value.strip():
            values[config_key] = value.strip()

    if "PROTECT_CONTENT" in os.environ:
        values["protect_content"] = _env_bool("PROTECT_CONTENT", True)

    required = ("api_id", "api_hash", "session_string", "channel_id", "access_key")
    missing = [key for key in required if not str(values.get(key, "")).strip()]
    if missing:
        raise RuntimeError(
            "Missing required Telegram uploader settings: "
            + ", ".join(missing)
            + ". Copy .env.example to .env or configure config.json."
        )

    try:
        values["api_id"] = int(values["api_id"])
        values["max_upload_bytes"] = int(values.get("max_upload_bytes", 2 * 1024 * 1024 * 1024))
    except (TypeError, ValueError) as exc:
        raise RuntimeError("TELEGRAM_API_ID and MAX_UPLOAD_BYTES must be integers") from exc
    if values["api_id"] <= 0:
        raise RuntimeError("TELEGRAM_API_ID must be a positive integer")
    if values["max_upload_bytes"] <= 0:
        raise RuntimeError("MAX_UPLOAD_BYTES must be a positive integer")
    protect_value = values.get("protect_content", True)
    if isinstance(protect_value, str):
        normalized = protect_value.strip().lower()
        if normalized in {"1", "true", "yes", "on"}:
            protect_value = True
        elif normalized in {"0", "false", "no", "off"}:
            protect_value = False
        else:
            raise RuntimeError("PROTECT_CONTENT must be true or false")
    if not isinstance(protect_value, bool):
        raise RuntimeError("protect_content must be a boolean")
    values["protect_content"] = protect_value
    return values


config = load_config()
MAX_UPLOAD_BYTES = config["max_upload_bytes"]
client = Client(
    "ward_manager_uploader",
    api_id=config["api_id"],
    api_hash=config["api_hash"],
    session_string=config["session_string"],
)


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
