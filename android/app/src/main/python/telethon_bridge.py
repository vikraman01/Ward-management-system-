"""Telethon bridge used by Ward Manager through Chaquopy.

Only StringSession is used: Telethon does not persist a plaintext session database.
Each operation creates and closes its own asyncio event loop/client connection.
"""
import asyncio
from telethon import TelegramClient
from telethon.sessions import StringSession


def _client(api_id, api_hash, session_string):
    return TelegramClient(StringSession(session_string), int(api_id), str(api_hash))


async def _resolve_channel(client, channel_id):
    value = str(channel_id).strip()
    try:
        return await client.get_entity(int(value))
    except (ValueError, TypeError):
        return await client.get_entity(value)
    except Exception:
        # A private channel ID may need its access hash. Search dialogs so
        # Telethon can use the entity cache populated by the account session.
        target = int(value)
        async for dialog in client.iter_dialogs():
            if int(dialog.id) == target:
                return dialog.entity
            raw_id = getattr(dialog.entity, "id", None)
            if raw_id is not None and (int(raw_id) == target or int(raw_id) == abs(target) % 1000000000000):
                return dialog.entity
        raise RuntimeError("Configured channel was not found in this Telegram account's dialogs. Confirm membership and channel_id.")


async def _run_connection(api_id, api_hash, session_string, operation):
    client = _client(api_id, api_hash, session_string)
    try:
        await client.connect()
        if not await client.is_user_authorized():
            raise RuntimeError("Telegram session is not authorized. Import a valid StringSession.")
        return await operation(client)
    finally:
        if client.is_connected():
            await client.disconnect()


def test_connection(api_id, api_hash, session_string, channel_id):
    async def operation(client):
        me = await client.get_me()
        channel = await _resolve_channel(client, channel_id)
        title = getattr(channel, "title", None) or getattr(channel, "username", None) or str(channel_id)
        return "%s|%s" % (getattr(me, "username", None) or getattr(me, "first_name", "Telegram account"), title)
    return asyncio.run(_run_connection(api_id, api_hash, session_string, operation))


def upload(api_id, api_hash, session_string, channel_id, file_path, caption):
    async def operation(client):
        channel = await client.get_entity(int(channel_id))
        message = await client.send_file(
            channel,
            file_path,
            caption=caption,
            force_document=True,
            progress_callback=None,
        )
        if isinstance(message, list):
            message = message[0]
        return str(message.id)
    return asyncio.run(_run_connection(api_id, api_hash, session_string, operation))


def download(api_id, api_hash, session_string, channel_id, message_id, output_path):
    async def operation(client):
        channel = await client.get_entity(int(channel_id))
        message = await client.get_messages(channel, ids=int(message_id))
        if message is None or not message.media:
            raise RuntimeError("Telegram message or media was not found in the configured channel.")
        result = await client.download_media(message, file=output_path)
        if not result:
            raise RuntimeError("Telegram did not return a downloaded file.")
        return str(result)
    return asyncio.run(_run_connection(api_id, api_hash, session_string, operation))
