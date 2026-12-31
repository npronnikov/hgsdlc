import codecs
import os
import tempfile
from collections.abc import AsyncIterable
from email.message import Message
from email.utils import collapse_rfc2231_value
from pathlib import Path

from hg_mcp.errors import HgError

PREVIEW_BYTES = 64 * 1024
DEFAULT_MAX_BYTES = 256 * 1024 * 1024


def destination() -> tuple[Path, int]:
    directory = os.getenv("HG_DOWNLOAD_DIR")
    if not directory:
        raise HgError("DOWNLOAD_DIR_REQUIRED", "Настройте существующий каталог HG_DOWNLOAD_DIR.")
    try:
        maximum = int(os.getenv("HG_MAX_DOWNLOAD_BYTES", str(DEFAULT_MAX_BYTES)))
        if maximum < 0:
            raise ValueError
        root = Path(directory).resolve(strict=True)
        if not root.is_dir():
            raise NotADirectoryError
        return root, maximum
    except (NotADirectoryError, FileNotFoundError):
        raise HgError("DOWNLOAD_DIR_REQUIRED", "Укажите существующий каталог HG_DOWNLOAD_DIR.") from None
    except ValueError:
        raise HgError("SIZE_LIMIT", "Проверьте HG_MAX_DOWNLOAD_BYTES.") from None
    except (OSError, RuntimeError):
        raise HgError("FILE_IO_ERROR", "Проверьте каталог загрузки.") from None


def filename(disposition: str, fallback: str) -> str:
    message = Message()
    message["Content-Disposition"] = disposition
    params = message.get_params(header="content-disposition") or []
    # Prefer RFC 5987 filename* over the compatibility filename emitted by Spring.
    names = [value for key, value in params if key == "filename"]
    return collapse_rfc2231_value(names[-1]) if names else fallback


def safe_filename(name: str) -> str:
    safe = "".join(c if c.isalnum() or c in "._-" else "_" for c in name)
    # Truncate on UTF-8 character boundaries below common filesystem component limits.
    return safe.encode()[:200].decode(errors="ignore").strip(".") or "artifact.bin"


async def save_chunks(
    root: Path, name: str, chunks: AsyncIterable[bytes], length: int | None, limit: int,
) -> Path:
    if length is not None and not 0 <= length <= limit:
        raise ValueError("SIZE_LIMIT")
    directory = Path(tempfile.mkdtemp(prefix="hg-", dir=root.resolve(strict=True)))
    target = directory / safe_filename(name)
    part = directory / ".part"
    total = 0
    try:
        with part.open("xb") as file:
            async for chunk in chunks:
                total += len(chunk)
                if total > limit:
                    raise ValueError("SIZE_LIMIT")
                file.write(chunk)
        if length is not None and length != total:
            raise ValueError("INCOMPLETE_DOWNLOAD")
        part.replace(target)
        return target
    except BaseException:
        part.unlink(missing_ok=True)
        directory.rmdir()
        raise


async def preview(chunks: AsyncIterable[bytes], media_type: str, length: int | None) -> dict:
    sample = bytearray()
    async for chunk in chunks:
        sample.extend(memoryview(chunk)[:PREVIEW_BYTES + 1 - len(sample)])
        if len(sample) > PREVIEW_BYTES:
            break
    truncated = len(sample) > PREVIEW_BYTES
    if length is not None and (length < len(sample) or (not truncated and length != len(sample))):
        raise ValueError("INCOMPLETE_DOWNLOAD")
    textual = (
        media_type.startswith("text/") or media_type.endswith(("+json", "+xml"))
        or media_type in {"", "application/json", "application/xml", "application/octet-stream"}
    )
    if textual and 0 not in sample:
        try:
            decoder = codecs.getincrementaldecoder("utf-8")(errors="strict")
            content = decoder.decode(sample[:PREVIEW_BYTES], final=not truncated)
            return {"content": content, "binary": False, "truncated": truncated}
        except UnicodeDecodeError:
            pass
    return {"binary": True, "truncated": truncated}
