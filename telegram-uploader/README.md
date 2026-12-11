# Ward Manager Pyrogram uploader

This service uploads large CXR/CT files to a Telegram channel using a dedicated Telegram user session. The session string is read only by this backend from its private `config.json`.

## Configure

1. Create a dedicated Telegram account for archive uploads (preferably not your personal account).
2. Obtain Telegram API credentials from https://my.telegram.org.
3. Generate a Pyrogram session string in a trusted, private environment. Treat it like the account password.
4. Copy `config.example.json` to `config.json` on the server and fill in:
   - `api_id`, `api_hash`, `session_string`
   - `channel_id` for the destination channel; add the account as an administrator with permission to post.
   - `access_key`: a long random secret shared with the Android app configuration.
5. Never commit `config.json`, session strings, API hashes or access keys. The folder's `.gitignore` excludes the private config.

## Run

Python 3.10+:

```bash
cd telegram-uploader
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp config.example.json config.json
# Edit config.json with real credentials
uvicorn main:app --host 0.0.0.0 --port 8000
```

Put the service behind HTTPS (for example, a reverse proxy with a valid TLS certificate). Do not expose the service over plain HTTP to the public internet. Configure `WARD_MANAGER_CONFIG` if the private config is stored outside this directory.

## Android config

Add this object to the app's imported Telegram config JSON. It contains only the HTTPS endpoint and its API key; **do not put the Pyrogram session string in the Android config**:

```json
{
  "pyrogram_backend": {
    "base_url": "https://YOUR-UPLOADER-HOST",
    "api_key": "SAME_LONG_RANDOM_ACCESS_KEY"
  }
}
```

The existing Bot API fields remain supported. Files up to the Bot API's 50 MB app limit continue through the bot. Larger files use this service. The app stores Pyrogram uploads as `pyrogram:<message_id>` references and retrieves them through the authenticated backend.

## API

- `GET /health`: basic service health.
- `POST /upload`: authenticated multipart upload. Returns a Telegram message reference.
- `GET /download/{message_id}`: authenticated download from the configured channel.

The service uses a single configured destination channel and session. Use a dedicated account, restrict server access, rotate the access key if exposed, and back up the account's Telegram session securely. Do not use identifiable patient data until institutional approval, access controls, retention rules and security review are in place.
