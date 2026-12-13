"""
Publish the Forgejo release for the pushed tag with the mod archive attached.

The release name is the tag followed by the first line of the tag message, and its
description is the rest of the message followed by the release notes from the file
given as the first argument. The second argument is the archive to attach.

The release is created as a draft and published only after the archive is attached,
so a failed upload never leaves players a release without the mod.
"""

import json
import os
import sys
import urllib.parse
import urllib.request
import uuid
from pathlib import Path
from typing import Any


def send_request(
    path: str, method: str, body: bytes | None, content_type: str
) -> dict[str, Any]:
    """
    Send a request to the repository API of the server that runs the workflow.

    The decoded JSON answer is returned.
    """
    server_url: str = os.environ["FORGEJO_SERVER_URL"]
    repository: str = os.environ["FORGEJO_REPOSITORY"]
    request: urllib.request.Request = urllib.request.Request(
        f"{server_url}/api/v1/repos/{repository}{path}",
        data=body,
        headers={
            "Authorization": f"token {os.environ['RELEASE_TOKEN']}",
            "Content-Type": content_type,
        },
        method=method,
    )
    with urllib.request.urlopen(request) as response:
        return json.load(response)


def call_api(
    path: str, method: str, payload: dict[str, str | bool] | None = None
) -> dict[str, Any]:
    """
    Send a request with an optional JSON payload and return the decoded answer.
    """
    body: bytes | None = json.dumps(payload).encode() if payload is not None else None
    return send_request(
        path=path, method=method, body=body, content_type="application/json"
    )


def upload_asset(release_id: int, asset: Path) -> None:
    """
    Attach a file to a release as a multipart form upload.
    """
    boundary: str = uuid.uuid4().hex
    body: bytes = (
        f"--{boundary}\r\n"
        'Content-Disposition: form-data; name="attachment"; '
        f'filename="{asset.name}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n".encode()
        + asset.read_bytes()
        + f"\r\n--{boundary}--\r\n".encode()
    )
    send_request(
        path=f"/releases/{release_id}/assets?name={urllib.parse.quote(asset.name)}",
        method="POST",
        body=body,
        content_type=f"multipart/form-data; boundary={boundary}",
    )


def read_tag_message(tag: str) -> tuple[str, str]:
    """
    Return the title and the introduction from the message of an annotated tag.
    """
    tag_data: dict[str, Any] = call_api(path=f"/tags/{tag}", method="GET")
    # The API gives a lightweight tag the message of its commit, and only an annotated
    # tag is an object of its own.
    if tag_data["id"] == tag_data["commit"]["sha"]:
        message: str = f"Tag {tag} is not annotated, so the release has no title."
        raise ValueError(message)
    tag_message: str = tag_data["message"].strip()
    if not tag_message:
        message = f"Tag {tag} has no message, so the release has no title."
        raise ValueError(message)
    title, _, introduction = tag_message.partition("\n")
    if not introduction.strip():
        message = f"Tag {tag} has no introduction after its title."
        raise ValueError(message)
    return title.strip(), introduction.strip()


def main() -> None:
    """
    Read the tag message and the release notes, then publish the release.
    """
    tag: str = os.environ["FORGEJO_REF_NAME"]
    title, introduction = read_tag_message(tag)
    notes: str = Path(sys.argv[1]).read_text(encoding="utf-8").strip()
    if not notes:
        message: str = f"Release {tag} has no commits since the previous release."
        raise ValueError(message)
    asset: Path = Path(sys.argv[2])
    if not asset.is_file():
        message = f"The archive {asset} does not exist."
        raise ValueError(message)
    name: str = f"{tag} {title}"
    release: dict[str, Any] = call_api(
        path="/releases",
        method="POST",
        payload={
            "tag_name": tag,
            "name": name,
            "body": f"{introduction}\n\n{notes}",
            "draft": True,
        },
    )
    upload_asset(release_id=release["id"], asset=asset)
    call_api(
        path=f"/releases/{release['id']}", method="PATCH", payload={"draft": False}
    )
    print(f"Published the release {name} with {asset.name}.")


if __name__ == "__main__":
    main()
