"""Async subprocess helper with a hard timeout and no shell."""
import asyncio
from typing import List, Tuple


async def run(cmd: List[str], timeout: float) -> Tuple[int, str, str]:
    """Returns (returncode, stdout, stderr). 127 = not found, 124 = timed out."""
    try:
        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdin=asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
    except FileNotFoundError:
        return 127, "", f"{cmd[0]}: command not found"
    except PermissionError as exc:
        return 126, "", f"{cmd[0]}: {exc}"
    try:
        out, err = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        try:
            proc.kill()
        except ProcessLookupError:
            pass
        await proc.wait()
        return 124, "", f"{cmd[0]}: timed out after {timeout:g}s"
    return (
        proc.returncode if proc.returncode is not None else 1,
        out.decode("utf-8", "replace"),
        err.decode("utf-8", "replace"),
    )
