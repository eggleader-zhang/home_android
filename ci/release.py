"""Sign a tested commit, boot it on the device matrix and publish immutable assets."""

import base64
import fcntl
import hashlib
import json
import os
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

base = Path.home() / ".config/home-android"
mirror = Path.home() / "docker/home_project/backend-prod/data/android-releases"
api = "https://gitea.eggleader.site/api/v1/repos/eggleader/home_android"


def run(*args, **kwargs):
    return subprocess.check_output(list(map(str, args)), **kwargs)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def save(dst, data):
    with tempfile.NamedTemporaryFile(dir=dst.parent, delete=False) as temp:
        temp.write(data)
        temp.flush()
        os.fsync(temp.fileno())
    os.replace(temp.name, dst)


def encode(data):
    return base64.b64encode(data).decode("ascii")


def stage(tag, commit, version):
    directory = base / "staged" / tag
    target = directory / f"home-android-{tag}.apk"
    code = version["code"]
    certificate = (base / "apk.sha256").read_text().strip()
    meta = Path("candidate/badging").read_text()
    for fragment in ["package: name='com.eggleader.home' ", f"versionCode='{code}'",
                     f"versionName='{version['version']}'", "sdkVersion:'26'", "targetSdkVersion:'37'"]:
        require(fragment in meta, f"Manifest mismatch: {fragment}")
    signing = ("java", "-jar", base / "tools/android-16/lib/apksigner.jar")
    if not directory.is_dir():
        directory.parent.mkdir(exist_ok=True)
        temp = Path(tempfile.mkdtemp(dir=directory.parent))
        apk = temp / target.name
        run(*signing, "sign", "--ks", base / "signing/egg-home.p12",
            "--ks-key-alias", "egg-home", "--ks-pass", f"file:{base / 'private/apk.pass'}",
            "--v4-signing-enabled", "false", "--out", apk, "candidate/app-release-unsigned.apk")
        now = int(time.time())
        digest = sha(apk.read_bytes())
        notes = Path("ci/release-notes.md").read_text().strip()
        require(0 < len(notes) <= 4000, "Missing release notes")
        info = dict(versionCode=code, version=version["version"], package="com.eggleader.home",
                    minSdk=26, channel="stable", size=apk.stat().st_size, sha256=digest,
                    certificate=certificate, issued=now, expires=now+365*86400, revision=commit, notes=notes)
        payload = json.dumps(info, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
        sig = run("openssl", "dgst", "-sha256", "-sign", base / "signing/catalog.pem",
                  "-passin", f"file:{base / 'private/catalog.pass'}", input=payload)
        (temp / "latest.json").write_text(json.dumps(dict(payload=encode(payload), signature=encode(sig))))
        (temp / "SHA256SUMS").write_text(f"{digest}  {apk.name}\n")
        (temp / "CHANGELOG.md").write_text(notes + "\n")
        temp.rename(directory)
    envelope = json.loads((directory / "latest.json").read_bytes())
    payload = base64.b64decode(envelope["payload"])
    with tempfile.TemporaryDirectory() as tmp:
        key = Path(tmp) / "key.der"
        key.write_bytes(base64.b64decode((base / "catalog.pub").read_bytes()))
        sig = Path(tmp) / "catalog.sig"
        sig.write_bytes(base64.b64decode(envelope["signature"]))
        run("openssl","dgst","-sha256","-keyform","DER","-verify",key,"-signature",sig,input=payload)
    info = json.loads(payload)
    require(info["revision"] == commit and info["versionCode"] == code and
            info["expires"] > time.time() and info["sha256"] == sha(target.read_bytes()),
            "Staged release differs or has expired. Use a new version.")
    signer = run(*signing, "verify", "--verbose", "--print-certs", target).decode()
    require(f"Signer #1 certificate SHA-256 digest: {certificate}" in signer, "APK signer mismatch")
    print("Verified signed APK", info["sha256"], commit, flush=True)
    return target, info


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def publish(token, tag, target, info):
    opener = urllib.request.build_opener(NoRedirect())

    def call(path, method="GET", data=None, binary=False):
        headers = {"Authorization": f"token {token}", "Accept": "application/json"}
        if data is not None:
            headers["Content-Type"] = "application/octet-stream" if binary else "application/json"
        req = urllib.request.Request(api + path,
            data=data if binary or data is None else json.dumps(data).encode(),
            headers=headers, method=method)
        with opener.open(req, timeout=120) as response:
            return json.load(response)

    require(call("")["private"], "Target repository must remain private")
    try:
        release = call("/releases/tags/" + tag)
    except urllib.error.HTTPError as exc:
        if exc.code != 404:
            raise
        # A failed draft upload can be resumed by ID on the next run.
        release = next((r for r in call("/releases?limit=50") if r["tag_name"] == tag), None)
        if not release:
            release = call("/releases", "POST", {
                "tag_name":tag, "target_commitish":info["revision"], "name":"EGG Home " + tag,
                "body":info["notes"] + "\n\nCommit " + info["revision"], "draft":True, "prerelease":False,
            })
    path = "/releases/" + str(release["id"])
    for asset in sorted(target.parent.iterdir()):
        require(asset.name in {target.name, "latest.json", "SHA256SUMS", "CHANGELOG.md"}, "Unexpected asset")
        data = asset.read_bytes()
        existing = next((a for a in call(path + "/assets") if a["name"] == asset.name), None)
        if not existing:
            require(release["draft"], "Cannot add files to an existing public release")
            existing = call(path + "/assets?name=" + urllib.parse.quote(asset.name), "POST", data, True)
        require(existing["size"] == len(data), "Release asset length differs")
        digest = existing.get("digest")
        if digest:
            require(digest.removeprefix("sha256:") == sha(data), "Release asset content differs")
        print("Gitea asset", asset.name, existing["size"], flush=True)
    if release["draft"]:
        release = call(path, "PATCH", {"draft":False})
    require(not release["draft"] and release["tag_name"] == tag, "Release was not published")


def main():
    os.umask(0o077)
    token = os.environ.pop("RELEASE_TOKEN")
    require(token and os.environ["GITHUB_REPOSITORY"] == "eggleader/home_android", "Wrong repository")
    subprocess.run(["bash","ci/prepare-release.sh"], check=True)
    tag = os.environ["GITHUB_REF"].removeprefix("refs/tags/")
    commit = run("git","rev-parse","HEAD").decode().strip()
    ledger = json.loads(Path("ci/versions.json").read_text())
    state = base / "issued.json"
    with (base / "publication.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        # Codes 1 and 2 were debug-only. Code 3 stopped at tag verification
        # in run 765 and must never be reissued under a different commit.
        old = json.loads(state.read_text()) if state.exists() else {"ledger":[
            {"code":1,"version":"1.0.0"},{"code":2,"version":"1.0.1"},{"code":3,"version":"1.1.0"}
        ]}
        require(ledger[:len(old["ledger"])] == old["ledger"], "Version rollback or reused code")
        require(len(ledger) == len(old["ledger"])+1 or
                (old["ledger"] == ledger and old.get("revision") == commit), "Wrong release order")
        target, info = stage(tag, commit, ledger[-1])
        previous = []
        if old.get("file") and old.get("revision") != commit:
            previous = [old["file"]]
        elif not old.get("file"):
            # First signed version has no previous compatible APK.
            previous = [str(target)]
        subprocess.run(["bash","ci/run-devices.sh", str(target), *previous], check=True)
        require(mirror.is_dir(), "Backend release mount must be in place")
        publish(token, tag, target, info)
        save(state, json.dumps(dict(ledger=ledger, revision=commit, file=str(target))).encode())
        destination = mirror / (info["sha256"] + ".apk")
        save(destination, target.read_bytes())
        save(mirror / "latest.json", (target.parent / "latest.json").read_bytes())
        print("Stable catalog activated", tag, commit, info["sha256"])


if __name__ == "__main__":
    main()
