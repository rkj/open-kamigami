"""Small Play Edits client restricted to one app and its internal testing track."""
import hashlib
import json
import os
import sys
from pathlib import Path
import urllib.error
import urllib.request

PACKAGE = "me.kamyk.openkamigami"
# The Play Edits API names the internal testing track "internal". "qa" is the
# legacy identifier and is absent from this account's live track list, so never
# guess or fall back to another track if "internal" is missing.
TRACK = "internal"
BASE = f"https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{PACKAGE}/edits"
UPLOAD = f"https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/{PACKAGE}/edits"


class PlayError(RuntimeError):
    def __init__(self, message, status=None):
        super().__init__(message)
        self.status = status


class PlayAPI:
    def __init__(self, token):
        self.token = token

    def request(self, method, url, body=None, media=False):
        if body is None:
            data = None
        else:
            data = body if media else json.dumps(body).encode()
        headers = {"Authorization": "Bearer " + self.token}
        if data is not None:
            headers["Content-Type"] = "application/octet-stream" if media else "application/json"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=300 if media else 60) as response:
                value = response.read()
                return json.loads(value) if value else {}
        except urllib.error.HTTPError as error:
            try:
                message = json.loads(error.read()).get("error", {}).get("message", "Request rejected")
            except (ValueError, AttributeError):
                message = "Request rejected"
            raise PlayError(f"Google Play HTTP {error.code}: {str(message)[:500]}", status=error.code) from None
        except (urllib.error.URLError, TimeoutError) as error:
            message = "Google Play request did not complete"
            if url.endswith(":commit"):
                message = "Play commit result is unknown; inspect the track before retrying"
            raise PlayError(message + f" ({type(error).__name__})") from None


def discard(api, url, release_committed=False):
    primary = sys.exc_info()[1]
    try:
        api.request("DELETE", url)
    except PlayError as error:
        if error.status == 404:
            return  # Already invalidated, expired, or committed.
        detail = "Release was committed; " if release_committed else ""
        detail += f"could not discard this workflow's edit: {error}"
        if primary is not None:
            detail = f"{primary}; additionally, {detail}"
        raise PlayError(detail) from primary


def run(api, operation, metadata=None, bundle=None):
    if operation not in ("verify", "validate-bundle", "publish-internal"):
        raise ValueError("Unsupported release operation")
    if operation != "verify":
        if metadata is None or bundle is None or metadata.get("package") != PACKAGE:
            raise ValueError("A verified Open Kamigami bundle is required")
        if hashlib.sha256(bundle).hexdigest() != metadata["sha256"]:
            raise ValueError("Bundle changed after verification")
    edit = api.request("POST", BASE, {})["id"]
    url = BASE + "/" + edit
    committed = False
    try:
        tracks = api.request("GET", url + "/tracks").get("tracks", [])
        print("Play access verified; available track IDs: " + ", ".join(t["track"] for t in tracks))
        if operation == "verify":
            return
        if TRACK not in {t["track"] for t in tracks}:
            raise PlayError("Expected internal testing track internal is absent; inspect Play track configuration before publishing")
        current = api.request("GET", url + "/tracks/" + TRACK).get("releases", [])
        print("Current internal releases: " + (", ".join(
            f"{release.get('status', 'unknown')} " + "/".join(release.get("versionCodes", [])) for release in current) or "none"))
        uploaded = api.request("POST", UPLOAD + f"/{edit}/bundles?uploadType=media", bundle, media=True)
        if uploaded.get("sha256") != metadata["sha256"]:
            raise PlayError("Play stored an unexpected bundle digest")
        version = str(uploaded["versionCode"])
        if version != str(metadata["versionCode"]):
            raise PlayError("Play returned an unexpected version code")
        # This explicit internal release replaces that track's release list.
        api.request("PUT", url + "/tracks/" + TRACK,
                    {"track": TRACK, "releases": [{"versionCodes": [version], "status": "completed"}]})
        api.request("POST", url + ":validate")
        if operation == "validate-bundle":
            print(f"Version code {version} validated; edit will be discarded without publishing")
            return
        # One explicit commit, with no automatic retries or production fallback.
        api.request("POST", url + ":commit")
        committed = True
        print(f"Committed Open Kamigami version code {version} to internal testing only")
        check = api.request("POST", BASE, {})["id"]
        check_url = BASE + "/" + check
        try:
            actual = api.request("GET", check_url + "/tracks/" + TRACK)
            if not any(version in release.get("versionCodes", []) and release.get("status") == "completed"
                       for release in actual.get("releases", [])):
                raise PlayError("Commit returned success but the new internal release was not verified; inspect before retrying")
            print("New version verified in a fresh Play edit")
        finally:
            discard(api, check_url, release_committed=True)
    finally:
        if not committed:
            discard(api, url)


def main():
    token = os.environ.pop("PLAY_ACCESS_TOKEN")
    operation = os.environ["PLAY_OPERATION"]
    metadata = bundle = None
    if operation != "verify":
        metadata = json.loads((Path(os.environ["RUNNER_TEMP"]) / "play-upload/verified.json").read_text())
        bundle = Path(metadata["path"]).read_bytes()
    run(PlayAPI(token), operation, metadata, bundle)


if __name__ == "__main__":
    try:
        main()
    except (PlayError, ValueError) as error:
        raise SystemExit(str(error)) from None
