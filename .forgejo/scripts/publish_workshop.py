"""
Build the mod in the Steam Workshop layout and upload it through SteamCMD.

The Workshop item ID lives in workshop/published_file_id.txt, where 0 means the mod is
not published yet. A new item starts private, and an update leaves the visibility set on
the Workshop page as it is. SteamCMD asks for the password and the Steam Guard code
itself, so the script never sees them.
"""

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

REPOSITORY_ROOT: Path = Path(__file__).resolve().parents[2]
BUILD_SCRIPT_PATH: Path = REPOSITORY_ROOT / ".forgejo" / "scripts" / "build.py"
# Must match the layout that build.py writes with --workshop.
CONTENT_FOLDER: Path = REPOSITORY_ROOT / "build" / "Contents"
VDF_PATH: Path = REPOSITORY_ROOT / "build" / "workshop_item.vdf"
# SteamCMD installs and updates itself under the home folder, and the NixOS package does
# so inside the Steam root of the desktop client, which can break the running client. A
# home folder of its own keeps the two apart, and it lies outside build, which every
# build clears, so the login that SteamCMD caches survives between publications.
STEAMCMD_HOME: Path = Path.home() / ".local" / "share" / "CleanFrameInPZ" / "steamcmd"
PREVIEW_PATH: Path = REPOSITORY_ROOT / "common" / "poster.png"
MOD_INFO_PATH: Path = REPOSITORY_ROOT / "42" / "mod.info"
WORKSHOP_FOLDER: Path = REPOSITORY_ROOT / "workshop"
PUBLISHED_FILE_ID_PATH: Path = WORKSHOP_FOLDER / "published_file_id.txt"
ENGLISH_DESCRIPTION_PATH: Path = WORKSHOP_FOLDER / "description_en.bbcode"
UKRAINIAN_DESCRIPTION_PATH: Path = WORKSHOP_FOLDER / "description_uk.bbcode"
# The Steam app ID of Project Zomboid.
APP_ID: str = "108600"
# k_ERemoteStoragePublishedFileVisibilityPrivate from
# https://partner.steamgames.com/doc/api/ISteamRemoteStorage#ERemoteStoragePublishedFileVisibility
PRIVATE_VISIBILITY: str = "2"
MOD_NAME_PATTERN: re.Pattern[str] = re.compile(r"^name=([^\r\n]+)$", re.MULTILINE)
PUBLISHED_FILE_ID_PATTERN: re.Pattern[str] = re.compile(
    r'"publishedfileid"\s+"([0-9]+)"'
)


def read_published_file_id() -> str:
    """
    Return the Workshop item ID stored in the repository, 0 for an unpublished mod.
    """
    published_file_id: str = PUBLISHED_FILE_ID_PATH.read_text(encoding="utf-8").strip()
    if not published_file_id.isdigit():
        message: str = (
            f"{PUBLISHED_FILE_ID_PATH.relative_to(REPOSITORY_ROOT)} must hold only "
            f"digits, it holds {published_file_id!r}."
        )
        raise ValueError(message)
    return published_file_id


def read_title() -> str:
    """
    Return the mod name from mod.info, which is also the Workshop item title.
    """
    match: re.Match[str] | None = MOD_NAME_PATTERN.search(
        MOD_INFO_PATH.read_text(encoding="utf-8")
    )
    if match is None:
        message: str = f"{MOD_INFO_PATH.relative_to(REPOSITORY_ROOT)} has no name line."
        raise ValueError(message)
    return match.group(1).strip()


def read_description() -> str:
    """
    Join the English and the Ukrainian descriptions with a horizontal rule between them.
    """
    english_description: str = ENGLISH_DESCRIPTION_PATH.read_text(encoding="utf-8")
    ukrainian_description: str = UKRAINIAN_DESCRIPTION_PATH.read_text(encoding="utf-8")
    description: str = (
        f"{english_description.strip()}\n\n[hr][/hr]\n\n{ukrainian_description.strip()}"
    )
    return description


def quote_vdf_value(value: str) -> str:
    """
    Return a value as a quoted VDF string.
    """
    return f'"{value}"'


def write_vdf(published_file_id: str, change_note: str) -> None:
    """
    Write the VDF file that tells SteamCMD what to upload.
    """
    fields: dict[str, str] = {
        "appid": APP_ID,
        "publishedfileid": published_file_id,
        "contentfolder": str(CONTENT_FOLDER),
        "previewfile": str(PREVIEW_PATH),
        "title": read_title(),
        "description": read_description(),
        "changenote": change_note,
    }
    # SteamCMD updates only the fields the VDF has, so an update keeps the visibility
    # chosen on the Workshop page.
    if published_file_id == "0":
        fields["visibility"] = PRIVATE_VISIBILITY
    # SteamCMD reads the VDF without escape sequences, so a double quote would end the
    # value early and cut the rest of it off.
    for key, value in fields.items():
        if '"' in value:
            message: str = f"The {key} field has a double quote, remove it."
            raise ValueError(message)
    lines: list[str] = ['"workshopitem"', "{"]
    lines += [
        f"\t{quote_vdf_value(key)}\t{quote_vdf_value(value)}"
        for key, value in fields.items()
    ]
    lines.append("}")
    VDF_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")


def read_vdf_published_file_id() -> str:
    """
    Return the Workshop item ID from the VDF file, where SteamCMD writes a new one.
    """
    match: re.Match[str] | None = PUBLISHED_FILE_ID_PATTERN.search(
        VDF_PATH.read_text(encoding="utf-8")
    )
    if match is None:
        message: str = (
            f"{VDF_PATH.relative_to(REPOSITORY_ROOT)} has no publishedfileid."
        )
        raise ValueError(message)
    return match.group(1)


def find_steamcmd() -> str:
    """
    Return the full path of SteamCMD on the PATH.
    """
    path: str | None = shutil.which("steamcmd")
    if path is None:
        message: str = "steamcmd is not on the PATH."
        raise FileNotFoundError(message)
    return path


def main() -> None:
    """
    Build the mod, upload it through SteamCMD and record the ID of a new item.
    """
    parser: argparse.ArgumentParser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "version", help="The release version written into mod.info, such as 1.0.0."
    )
    parser.add_argument(
        "--steam-login", required=True, help="The Steam account that uploads the mod."
    )
    parser.add_argument(
        "--change-note", required=True, help="The text of the Workshop change note."
    )
    arguments: argparse.Namespace = parser.parse_args()

    published_file_id: str = read_published_file_id()
    steamcmd_path: str = find_steamcmd()
    # The command consists of the running interpreter and a script of the repository.
    subprocess.run(  # noqa: S603
        [sys.executable, str(BUILD_SCRIPT_PATH), arguments.version, "--workshop"],
        check=True,
    )
    write_vdf(published_file_id, arguments.change_note)
    print(f"Wrote {VDF_PATH.relative_to(REPOSITORY_ROOT)}.")
    STEAMCMD_HOME.mkdir(parents=True, exist_ok=True)
    steamcmd_environment: dict[str, str] = {
        **os.environ,
        "HOME": str(STEAMCMD_HOME),
    }
    # The command consists of SteamCMD, the account name and a path of the repository.
    subprocess.run(  # noqa: S603
        [
            steamcmd_path,
            "+login",
            arguments.steam_login,
            "+workshop_build_item",
            str(VDF_PATH),
            "+quit",
        ],
        check=True,
        env=steamcmd_environment,
    )

    uploaded_file_id: str = read_vdf_published_file_id()
    if published_file_id == "0":
        if uploaded_file_id == "0":
            message: str = "SteamCMD finished, but the upload did not create an item."
            raise ValueError(message)
        PUBLISHED_FILE_ID_PATH.write_text(f"{uploaded_file_id}\n", encoding="utf-8")
        print(
            f"Wrote the new item ID to "
            f"{PUBLISHED_FILE_ID_PATH.relative_to(REPOSITORY_ROOT)}, commit it."
        )
    elif uploaded_file_id != published_file_id:
        message = (
            f"SteamCMD changed the item ID from {published_file_id} "
            f"to {uploaded_file_id}."
        )
        raise ValueError(message)
    print(
        "Published to "
        f"https://steamcommunity.com/sharedfiles/filedetails/?id={uploaded_file_id}."
    )


if __name__ == "__main__":
    main()
