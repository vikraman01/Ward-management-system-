# Ward Manager Pyrogram uploader

This optional service uploads and retrieves imaging files through a dedicated Telegram **user session** using Pyrogram. Its session string stays on the uploader host; it must never be placed in the Android app configuration.

## Configure with environment variables (recommended)

1. Create a dedicated Telegram account for archive uploads (preferably not your personal account).
2. Obtain `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` from https://my.telegram.org.
3. Generate a Pyrogram session string in a trusted, private environment. Treat it like the account password.
4. Copy the environment template and fill in the values:

   ```bash
   cd telegram-uploader
   cp .env.example .env
   ```

   Required variables:

   | Variable | Purpose |
   | --- | --- |
   | `TELEGRAM_API_ID` | Telegram application API ID |
   | `TELEGRAM_API_HASH` | Telegram application API hash |
   | `TELEGRAM_SESSION_STRING` | Pyrogram user session string |
   | `TELEGRAM_CHANNEL_ID` | Destination channel ID; add the user account as an administrator with permission to post |
   | `UPLOADER_ACCESS_KEY` | Long random secret shared with the Android app's backend URL configuration |

   Optional variables: `PROTECT_CONTENT` (default `true`) and `MAX_UPLOAD_BYTES` (default 2 GiB).

5. Keep the private `.env` file on the server only. It is ignored by Git. Never commit it, paste it into chat, or include it in logs.

Environment variables take precedence over matching values in `config.json`. The uploader can run from environment variables alone; a private JSON config remains supported for compatibility.

## Alternative: private JSON config

Copy `config.example.json` to `config.json` and fill in `api_id`, `api_hash`, `session_string`, `channel_id`, and `access_key`. The JSON config is ignored by Git as well. You can set `WARD_MANAGER_CONFIG` to point to a private config file stored elsewhere.

## Run

Python 3.10+:

```bash
cd telegram-uploader
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
# Edit .env with real credentials before continuing.
uvicorn main:app --host 0.0.0.0 --port 8000 --env-file .env
```

The `python-dotenv` dependency enables Uvicorn's `--env-file` option. On Windows, activate the virtual environment with `.venv\\Scripts\\activate`; the remaining commands are the same.

Put the service behind HTTPS (for example, a reverse proxy with a valid TLS certificate). Do not expose it over plain HTTP to the public internet.

## Android configuration

The Android app imports JSON, not `.env` files:

- For direct Bot API uploads, copy `android/bot-api-config.example.json` to a private JSON file, replace the bot token and channel ID, then import it in Ward Manager.
- For Telethon running directly on Android, use `android/telethon-config.example.json`. This requires a Telethon StringSession and is separate from this Pyrogram service.
- To use this Pyrogram uploader, add only its HTTPS endpoint and `UPLOADER_ACCESS_KEY` value to the app's imported JSON:

```json
{
  "pyrogram_backend": {
    "base_url": "https://YOUR-UPLOADER-HOST",
    "api_key": "SAME_VALUE_AS_UPLOADER_ACCESS_KEY"
  }
}
```

**Do not put `TELEGRAM_SESSION_STRING`, `TELEGRAM_API_HASH`, or the uploader's Telegram user credentials in the Android JSON.** Only the endpoint and the separate uploader API key belong there. Keep the Bot API token and Telethon StringSession private too.

The existing Bot API fields remain supported. Files within the Bot API upload limit continue through the bot; larger files can use this service. The app stores Pyrogram uploads as `pyrogram:<message_id>` references and retrieves them through the authenticated backend.

## API

- `GET /health`: basic service health.
- `POST /upload`: authenticated multipart upload. Returns a Telegram message reference.
- `GET /download/{message_id}`: authenticated download from the configured channel.

The service uses a single configured destination channel and session. Use a dedicated account, restrict server access, rotate the access key if exposed, and back up the account's Telegram session securely. Do not use identifiable patient data until institutional approval, access controls, retention rules and security review are in place.
