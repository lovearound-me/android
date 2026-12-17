#!/usr/bin/env python3
"""The evening version to Google Play's internal testing, phone and watch together.

    play.py check [--force]       # is there something to send? send=true|false for the workflow
    play.py send PHONE.aab WATCH.aab

The `release` workflow runs it. PLAY_TOKEN is an access token for the
androidpublisher scope; GITHUB_SHA is the commit; VERSION_CODE the phone's number.

What went last is written in Google Play itself: the release is named
"<number> <commit>", and it appears only together with the builds. So an
evening that failed leaves the old commit there, and the next one sends.

Standard library only. fastlane's supply makes an edit of its own for each
track, and the phone and the watch must go in one edit: both or neither.
"""
import hashlib, json, os, re, subprocess, sys, time
import urllib.error, urllib.parse, urllib.request

PACKAGE = "me.lovearound.android"
WATCH = 100_000_000  # the watch's number is the phone's plus this (wear/build.gradle.kts)

# Internal testing, the only tracks this script may write to. Google's guide names
# them "qa" and "wear:qa" (developers.google.com/android-publisher/tracks); "internal"
# is the name other tools use for the same track. The one Google lists is taken.
PHONE_TRACKS = ("qa", "internal")
WATCH_TRACKS = ("wear:qa", "wear:internal")

# Every request that changes something. Whatever is not here is not sent.
WRITES = [re.compile(p) for p in (
    r"POST /edits",
    r"DELETE /edits/[^/:?]+",
    r"POST /edits/[^/:?]+/bundles",
    r"PUT /edits/[^/:?]+/tracks/(%s)" % "|".join(PHONE_TRACKS + WATCH_TRACKS),
    # Never without ERROR_IF_IN_REVIEW: by default Google takes back whatever is in
    # review (a closed test, say) and sends it again together with ours.
    r"POST /edits/[^/:?]+:commit\?changesInReviewBehavior=ERROR_IF_IN_REVIEW",
)]


class Stop(Exception):
    """Trying again will not help: a person has to do something."""


class Refused(Exception):
    """Google's answer was not 2xx, or there was none (status 0)."""

    def __init__(self, status, text):
        super().__init__(f"Google Play answered {status}: {text}" if status else f"No answer from Google Play: {text}")
        self.status, self.text = status, text


def explain(refused):
    """A Stop in plain words for the answers that will not change by themselves, or None."""
    text = refused.text.lower()
    if "draft app" in text:
        return Stop("The app is still a draft in Google Play, so it takes only draft releases and nothing would "
                    "reach the testers. Finish the app's setup in Play Console (Dashboard) and roll out one "
                    "release there by hand. " + str(refused))
    if "changes_already_in_review" in text or "changes in review" in text:
        return Stop("Google is reviewing other changes of this app, and they were left alone. The next evening "
                    "tries again. " + str(refused))
    if "sent for review automatically" in text:
        return Stop("Google wants a person to send the changes for review: Play Console, Publishing overview. " + str(refused))
    if refused.status in (401, 403) and "already been used" not in text:
        return Stop(f"{refused}. If this is about access: Play Console, Users and permissions, "
                    "the service account, its permissions for this app.")
    return None


class Play:
    def __init__(self, token, base="https://androidpublisher.googleapis.com"):
        self.token, self.base = token, base

    def call(self, method, path, body=None, file=None):
        if method != "GET" and not any(p.fullmatch(f"{method} {path}") for p in WRITES):
            raise Stop(f"Not allowed: {method} {path}. Only internal testing is written to.")
        data, kind = None, "application/json"
        if file is not None:
            data, kind = file, "application/octet-stream"
        elif body is not None:
            data = json.dumps(body).encode()
        elif method == "POST":
            data = b""
        url = f"{self.base}{'/upload' if file is not None else ''}/androidpublisher/v3/applications/{PACKAGE}{path}"
        if file is not None:
            url += "?uploadType=media"
        request = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": f"Bearer {self.token}", "Content-Type": kind})
        try:
            with urllib.request.urlopen(request, timeout=300) as answer:
                return json.loads(answer.read() or b"{}")
        except urllib.error.HTTPError as e:
            with e:
                text = e.read().decode(errors="replace")
            try:
                error = json.loads(text)["error"]
                reasons = [d["reason"] for d in error.get("details", []) if "reason" in d]
                text = " ".join([error["message"], *reasons])
            except (ValueError, KeyError, TypeError):
                text = text[:300]
            raise Refused(e.code, text) from None
        except (OSError, ValueError) as e:  # URLError, timeouts and torn connections are OSErrors
            raise Refused(0, str(e)) from None

    def open(self):
        try:
            return Edit(self, self.call("POST", "/edits")["id"])
        except Refused as e:
            if e.status == 404:
                raise Stop(f"Google Play does not know {PACKAGE} or does not show it to the service account. {e}")
            raise


class Edit:
    """A draft of changes. Nothing is seen by anybody before commit(); left without it, it is thrown away."""

    def __init__(self, play, id):
        self.play, self.path, self.done = play, f"/edits/{id}", False

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if not self.done:
            try:
                self.play.call("DELETE", self.path)
            except Refused:
                pass  # it expires by itself

    def tracks(self):
        found = self.play.call("GET", f"{self.path}/tracks").get("tracks", [])
        return {t["track"]: t.get("releases", []) for t in found}

    def bundles(self):
        found = self.play.call("GET", f"{self.path}/bundles").get("bundles", [])
        return {int(b["versionCode"]): b.get("sha256", "") for b in found}

    def put(self, names, listed, release):
        """The track becomes this one release. A track Google did not list is tried under both its names."""
        for name in [n for n in names if n in listed][:1] or names:
            try:
                return self.play.call("PUT", f"{self.path}/tracks/{name}", {"track": name, "releases": [release]})
            except Refused as e:
                if e.status != 404:
                    raise
                last = e
        raise Stop(f"Google Play has no track {' or '.join(names)}. For the watch: Play Console, Testing, Internal "
                   f"testing, the Wear OS form factor. {last}")

    def commit(self):
        self.play.call("POST", f"{self.path}:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW")
        self.done = True


# ---- what is in the tracks ---------------------------------------------------

def releases(tracks, names):
    return next((tracks[n] for n in names if n in tracks), [])


def codes(release):
    return [int(c) for c in release.get("versionCodes", [])]


def holds(tracks, names, code):
    return any(r.get("status") == "completed" and code in codes(r) for r in releases(tracks, names))


def sent_commit(tracks):
    """The commit both tracks hold now, or None: nothing yet, put there by hand, or not the same one."""
    found = set()
    for names in (PHONE_TRACKS, WATCH_TRACKS):
        out = [r for r in releases(tracks, names) if r.get("status") == "completed" and codes(r)]
        newest = max(out, key=lambda r: max(codes(r)), default={})
        match = re.search(r"\b[0-9a-f]{40}\b", newest.get("name", ""))
        found.add(match and match.group())
    return found.pop() if len(found) == 1 else None


def nobody_at_work(tracks):
    """A release somebody began by hand would be lost under ours."""
    for names in (PHONE_TRACKS, WATCH_TRACKS):
        for r in releases(tracks, names):
            if r.get("status") in ("draft", "inProgress"):
                raise Stop(f"Internal testing holds an unfinished release made by hand: {r.get('name')!r}, {r['status']}. "
                           "Roll it out or discard it in Play Console.")


# ---- what changed --------------------------------------------------------------

def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def matters(path):
    """Is this file part of the apps? What is not known to be outside them, is."""
    if "/src/main/" in path:
        return True
    return not (path.endswith(".md")
                or path in ("LICENSE", ".gitignore")
                or path.startswith((".github/", "docs/", "scripts/"))
                or re.match(r"[^/]+/src/(test|androidTest)/", path))


def known(commit):
    return commit is not None and subprocess.run(
        ["git", "cat-file", "-e", f"{commit}^{{commit}}"], capture_output=True).returncode == 0


def changed(since, head):
    """The apps' files that differ between two commits. A change taken back is no change."""
    return [p for p in git("diff", "--name-only", "--no-renames", "-z", since, head).split("\0") if p and matters(p)]


def whats_new(since, head):
    """The first lines of the commits that touched the apps, newest first, in Google's 500 characters."""
    text = ""
    for entry in git("log", "--no-merges", "--no-renames", "--name-only", "-z", "--format=%x01%s", f"{since}..{head}").split("\x01")[1:]:
        subject, *files = [p.strip("\n") for p in entry.split("\0")]
        line = f"• {subject}\n"
        if any(f and matters(f) for f in files) and len(text) + len(line) <= 500:
            text += line
    return text.strip()


def notes(edit, since, head):
    """The commits are in English, so they are said only where the listing has English."""
    if not known(since):
        return []
    try:
        listings = edit.play.call("GET", f"{edit.path}/listings").get("listings", [])
    except Refused:
        return []
    english = sorted((l["language"] for l in listings if l["language"].split("-")[0] == "en"), key=lambda l: l != "en-US")
    text = whats_new(since, head)
    return [{"language": english[0], "text": text}] if english and text else []


# ---- the two commands --------------------------------------------------------------

def look(play):
    with play.open() as edit:
        return edit.tracks()


def check(play, head, force=False):
    """(send?, why)"""
    tracks = look(play)
    last = sent_commit(tracks)
    if force:
        why = "asked for by hand"
    elif not known(last):
        why = "what is in internal testing now did not come from here, or nothing is there"
    else:
        files = changed(last, head)
        if not files:
            return False, f"nothing in the apps has changed since {last}"
        why = f"{len(files)} files of the apps changed since {last}"
    nobody_at_work(tracks)
    return True, why


def send_once(play, head, code, files):
    numbers = (code, WATCH + code)
    with play.open() as edit:
        tracks = edit.tracks()
        if all(holds(tracks, n, c) for n, c in zip((PHONE_TRACKS, WATCH_TRACKS), numbers)):
            return f"{code} is already in internal testing"
        for names, number in zip((PHONE_TRACKS, WATCH_TRACKS), numbers):
            if any(c > number for r in releases(tracks, names) for c in codes(r)):
                raise Stop(f"Internal testing already holds a build newer than {number}: an old run does not go over it.")
        nobody_at_work(tracks)

        there = edit.bundles()
        for number, data in zip(numbers, files):
            if number in there:
                if there[number] != hashlib.sha256(data).hexdigest():
                    raise Stop(f"Google Play already has another build numbered {number}. Start a new run: it gets a new number.")
                continue
            try:
                got = edit.play.call("POST", f"{edit.path}/bundles", file=data).get("versionCode")
            except Refused as e:
                if "already been used" not in e.text.lower():
                    raise
                # An earlier try of this run brought it: the number is the run's own.
                print(f"{number} was uploaded before, going on with it")
                continue
            if got != number:
                raise Stop(f"The bundle says it is {got}, not {number}")

        said = notes(edit, sent_commit(tracks), head)
        for names, number in zip((PHONE_TRACKS, WATCH_TRACKS), numbers):
            release = {"name": f"{code} {head}", "versionCodes": [str(number)], "status": "completed"}
            if said:
                release["releaseNotes"] = said
            edit.put(names, tracks, release)
        edit.commit()
    return f"{code} and {WATCH + code} are in internal testing" + ("" if said else ", without «What's new»")


def retry(what, pause=20):
    """Google's bad minutes, and an edit thrown away because somebody used Play Console
    meanwhile: from the start, in a new edit. If the commit went through and only its
    answer was lost, the next try finds the builds in the tracks."""
    for left in (2, 1, 0):
        try:
            return what()
        except Refused as e:
            final = explain(e)
            if final:
                raise final from None
            if not left:
                raise
            print(f"{e}. Once more.", flush=True)
            time.sleep(pause)


def main(argv, env=os.environ, base=None, pause=20):
    play = Play(env["PLAY_TOKEN"], *([base] if base else []))
    head = env["GITHUB_SHA"]
    try:
        if argv[:1] == ["check"] and argv[1:] in ([], ["--force"]):
            send, said = retry(lambda: check(play, head, bool(argv[1:])), pause)
            said = f"{'Sending' if send else 'Not sending'}: {said}"
            if env.get("GITHUB_OUTPUT"):
                with open(env["GITHUB_OUTPUT"], "a") as f:
                    f.write(f"send={'true' if send else 'false'}\n")
        elif argv[:1] == ["send"] and len(argv) == 3:
            code = int(env["VERSION_CODE"])
            files = []
            for name in argv[1:]:
                with open(name, "rb") as f:
                    files.append(f.read())
            said = retry(lambda: send_once(play, head, code, files), pause)
            # Not on Google's word alone: what do the tracks hold now?
            tracks = retry(lambda: look(play), pause)
            if not (holds(tracks, PHONE_TRACKS, code) and holds(tracks, WATCH_TRACKS, WATCH + code)):
                raise Stop(f"Google took the edit, but internal testing does not show {code} as rolled out. Look in Play Console.")
        else:
            sys.exit(__doc__)
    except (Stop, Refused) as e:
        print("::error::" + str(e).replace("%", "%25").replace("\r", " ").replace("\n", " "))
        return 1
    print(said)
    if env.get("GITHUB_STEP_SUMMARY"):
        with open(env["GITHUB_STEP_SUMMARY"], "a") as f:
            f.write(said + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
