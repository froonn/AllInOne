"""GVfs (`gio mount`) and optional `rclone mount` helpers for Fedora / GNOME."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
import asyncio
import os
import shutil


def build_dav_uri(host: str, port: int) -> str:
    return f"dav://{host}:{port}/dav/"


def build_http_dav_url(host: str, port: int) -> str:
    return f"http://{host}:{port}/dav/"


def gvfs_base_dir(uid: int | None = None) -> Path:
    effective_uid = os.getuid() if uid is None else uid
    return Path(f"/run/user/{effective_uid}/gvfs")


def find_gvfs_mount_path(
    host: str,
    port: int,
    *,
    gvfs_root: Path | None = None,
) -> Path | None:
    """Locate the mounted GVfs directory for our loopback WebDAV proxy."""
    root = gvfs_root or gvfs_base_dir()
    if not root.is_dir():
        return None
    prefix = f"dav:host={host},port={port},"
    for entry in sorted(root.iterdir()):
        if entry.name.startswith(prefix) and "prefix=%2Fdav" in entry.name:
            return entry
    return None


@dataclass(frozen=True, slots=True)
class MountResult:
    ok: bool
    dav_uri: str
    mount_path: Path | None
    symlink_path: Path | None
    message: str


async def _exec(
    args: list[str],
    *,
    env: dict[str, str] | None = None,
    timeout: float = 15.0,
) -> tuple[int, str, str]:
    proc = await asyncio.create_subprocess_exec(
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
        env=env,
    )
    try:
        out_b, err_b = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        proc.kill()
        try:
            await proc.wait()
        except Exception:
            pass
        return 124, "", "Command timed out"
    return (
        proc.returncode or 0,
        out_b.decode("utf-8", errors="replace").strip(),
        err_b.decode("utf-8", errors="replace").strip(),
    )


def ensure_symlink(target: Path, link_path: Path) -> Path | None:
    """Create or update a symlink pointing to `target`, never clobbering real dirs/files."""
    expanded = link_path.expanduser()
    if expanded.is_symlink():
        if expanded.resolve(strict=False) == target:
            return expanded
        expanded.unlink()
    elif expanded.exists():
        # Never overwrite an existing regular file or directory.
        return None
    expanded.parent.mkdir(parents=True, exist_ok=True)
    expanded.symlink_to(target)
    return expanded


def cleanup_gvfs_symlink(link_path: Path, *, gvfs_root: Path | None = None) -> bool:
    """Remove the convenience symlink only if it points inside GVfs."""
    expanded = link_path.expanduser()
    if not expanded.is_symlink():
        return False
    root_str = str(gvfs_root or gvfs_base_dir())
    raw_target = os.readlink(expanded)
    if raw_target.startswith(root_str):
        expanded.unlink()
        return True
    return False


async def mount_gvfs(
    host: str,
    port: int,
    *,
    symlink_path: str | None = "~/GalaxyS24",
    open_files: bool = False,
) -> MountResult:
    """Mount the local loopback WebDAV proxy via GVfs (`gio mount`)."""
    uri = build_dav_uri(host, port)
    if not shutil.which("gio"):
        return MountResult(False, uri, None, None, "`gio` binary not found in PATH")

    existing = find_gvfs_mount_path(host, port)
    if existing is None:
        code, stdout, stderr = await _exec(["gio", "mount", uri], timeout=15.0)
        if code != 0 and "already mounted" not in (stderr + stdout).lower():
            return MountResult(
                False,
                uri,
                None,
                None,
                stderr or stdout or f"gio mount failed with exit code {code}",
            )
        # Wait briefly for GVfs mountpoint to appear in /run/user/$UID/gvfs.
        for _ in range(10):
            existing = find_gvfs_mount_path(host, port)
            if existing is not None:
                break
            await asyncio.sleep(0.1)

    linked: Path | None = None
    if existing is not None and symlink_path:
        linked = ensure_symlink(existing, Path(symlink_path))

    if open_files:
        await _exec(["gio", "open", uri], timeout=5.0)

    return MountResult(
        ok=True,
        dav_uri=uri,
        mount_path=existing,
        symlink_path=linked,
        message="Mounted via GVfs",
    )


async def umount_gvfs(
    host: str,
    port: int,
    *,
    symlink_path: str | None = "~/GalaxyS24",
) -> MountResult:
    """Unmount the GVfs WebDAV share and clean up the convenience symlink."""
    uri = build_dav_uri(host, port)
    if not shutil.which("gio"):
        return MountResult(False, uri, None, None, "`gio` binary not found in PATH")

    code, stdout, stderr = await _exec(["gio", "mount", "-u", uri], timeout=10.0)
    if symlink_path:
        cleanup_gvfs_symlink(Path(symlink_path))

    if code != 0 and "not mounted" not in (stderr + stdout).lower():
        return MountResult(
            False,
            uri,
            None,
            None,
            stderr or stdout or f"gio mount -u failed with exit code {code}",
        )
    return MountResult(True, uri, None, None, "Unmounted GVfs share")


async def mount_rclone(
    host: str,
    port: int,
    target_dir: Path,
) -> MountResult:
    """Mount via `rclone mount` (FUSE fallback for heavy POSIX / git / IDE access)."""
    http_url = build_http_dav_url(host, port)
    if not shutil.which("rclone"):
        return MountResult(False, http_url, None, None, "`rclone` binary not found in PATH")

    expanded = target_dir.expanduser()
    if expanded.is_symlink():
        cleanup_gvfs_symlink(expanded)
    expanded.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    env["RCLONE_CONFIG_ALLINONE_TYPE"] = "webdav"
    env["RCLONE_CONFIG_ALLINONE_URL"] = http_url
    env["RCLONE_CONFIG_ALLINONE_VENDOR"] = "other"

    code, stdout, stderr = await _exec(
        [
            "rclone",
            "mount",
            "allinone:",
            str(expanded),
            "--vfs-cache-mode",
            "writes",
            "--dir-cache-time",
            "10s",
            "--daemon",
        ],
        env=env,
        timeout=15.0,
    )
    if code != 0:
        return MountResult(
            False,
            http_url,
            None,
            None,
            stderr or stdout or f"rclone mount failed with exit code {code}",
        )
    return MountResult(True, http_url, expanded, None, f"Mounted via rclone at {expanded}")


async def umount_rclone(target_dir: Path) -> MountResult:
    """Unmount an `rclone` FUSE mount via `fusermount3 -u`."""
    expanded = target_dir.expanduser()
    tool = shutil.which("fusermount3") or shutil.which("fusermount")
    if not tool:
        return MountResult(False, str(expanded), None, None, "fusermount3 not found in PATH")
    code, stdout, stderr = await _exec([tool, "-u", str(expanded)], timeout=10.0)
    if code != 0:
        return MountResult(
            False,
            str(expanded),
            None,
            None,
            stderr or stdout or f"{tool} -u failed with exit code {code}",
        )
    return MountResult(True, str(expanded), None, None, f"Unmounted {expanded}")
