"""python3 -m unittest discover -s scripts -p 'test_*.py'

Google Play here is a small HTTP server on this machine; nothing leaves it.
"""
import contextlib, hashlib, io, json, os, re, subprocess, sys, tempfile, threading, unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import play

PHONE, WATCH = b"the phone's bundle 1016", b"the watch's bundle 100001016"
SAID_DRAFT = "Only releases with status draft may be created on draft app."


class FakePlay(ThreadingHTTPServer):
    """One app. An edit is a copy of what is live and replaces it at :commit."""

    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler)
        self.live = {"tracks": {"qa": [], "wear:qa": [], "alpha": [{"name": "theirs", "versionCodes": ["1014"], "status": "completed"}]},
                     "bundles": {}}
        self.edits, self.log, self.fail = {}, [], []
        self.burned, self.draft_app, self.in_review, self.listings = set(), False, False, ["en-US", "ru-RU"]
        threading.Thread(target=self.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()

    @property
    def url(self):
        return f"http://127.0.0.1:{self.server_address[1]}"

    def did(self, pattern):
        return [l for l in self.log if re.search(pattern, l)]


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def answer(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def refuse(self, status, message, reason=None):
        self.answer(status, {"error": {"code": status, "message": message, "details": [{"reason": reason}] if reason else []}})

    def handle_any(self):
        s = self.server
        data = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        line = f"{self.command} {self.path}"
        s.log.append(line)
        if self.headers["Authorization"] != "Bearer token":
            return self.refuse(401, "Invalid credentials")
        for f in s.fail:
            if f["times"] and re.search(f["at"], line):
                f["times"] -= 1
                if f.get("after"):  # the work is done, the answer is lost
                    self.work(line, data, quiet=True)
                return self.refuse(f["status"], f["text"])
        self.work(line, data)

    do_GET = do_POST = do_PUT = do_DELETE = handle_any

    def work(self, line, data, quiet=False):
        s, answer = self.server, (lambda *_: None) if quiet else self.answer
        path = self.path.split("/applications/me.lovearound.android", 1)[1]
        if line.startswith("POST") and path == "/edits":
            id = str(len(s.edits) + 1)
            s.edits[id] = json.loads(json.dumps(s.live))
            s.edits[id]["bundles"] = {int(k): v for k, v in s.edits[id]["bundles"].items()}
            return answer(200, {"id": id})
        id, rest = re.fullmatch(r"/edits/(\d+)(.*)", path).groups()
        if id not in s.edits:
            return self.refuse(400, "This Edit has been deleted.")
        edit = s.edits[id]
        if self.command == "DELETE":
            del s.edits[id]
            return answer(200, {})
        if rest == "/tracks":
            return answer(200, {"tracks": [{"track": t, "releases": r} for t, r in edit["tracks"].items()]})
        if rest == "/listings":
            return answer(200, {"listings": [{"language": l} for l in s.listings]})
        if rest == "/bundles":
            return answer(200, {"bundles": [{"versionCode": c, "sha256": h} for c, h in edit["bundles"].items()]})
        if rest == "/bundles?uploadType=media":
            code = int(data.split()[-1])
            if code in edit["bundles"] or code in s.burned:
                return self.refuse(403, f"Version code {code} has already been used.")
            edit["bundles"][code] = hashlib.sha256(data).hexdigest()
            return answer(200, {"versionCode": code})
        if rest.startswith("/tracks/"):
            name = rest[len("/tracks/"):]
            if name not in edit["tracks"]:
                return self.refuse(404, "Track not found.")
            edit["tracks"][name] = json.loads(data)["releases"]
            return answer(200, json.loads(data))
        if rest.startswith(":commit"):
            if s.in_review and rest.endswith("=ERROR_IF_IN_REVIEW"):
                return self.refuse(400, "You already have changes in review.", "CHANGES_ALREADY_IN_REVIEW")
            if s.draft_app and any(r["status"] != "draft" for t in ("qa", "wear:qa") for r in edit["tracks"].get(t, [])):
                return self.refuse(400, SAID_DRAFT)
            s.in_review = False
            s.live = s.edits.pop(id)
            return answer(200, {"id": id})
        raise AssertionError(line)


class Case(unittest.TestCase):
    def setUp(self):
        self.google = FakePlay()
        self.addCleanup(self.google.server_close)
        self.addCleanup(self.google.shutdown)
        self.dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.repo = self.dir / "repo"
        self.repo.mkdir()
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(self.repo)
        self.git("init", "-q", "-b", "main")
        self.first = self.commit("The first one", "app/src/main/A.kt")
        (self.dir / "phone.aab").write_bytes(PHONE)
        (self.dir / "watch.aab").write_bytes(WATCH)

    def git(self, *args):
        return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", *args],
                              check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, subject, *files, text=None):
        for f in files:
            Path(f).parent.mkdir(parents=True, exist_ok=True)
            Path(f).write_text(text or subject)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", subject)
        return self.git("rev-parse", "HEAD")

    def live(self, commit, code=1015, watch_commit=None, status="completed"):
        self.google.live["tracks"]["qa"] = [{"name": f"{code} {commit}", "versionCodes": [str(code)], "status": status}]
        self.google.live["tracks"]["wear:qa"] = [
            {"name": f"{code} {watch_commit or commit}", "versionCodes": [str(play.WATCH + code)], "status": status}]

    def run_main(self, *argv, code=1016):
        out, outputs = io.StringIO(), self.dir / "outputs"
        outputs.write_text("")
        env = {"PLAY_TOKEN": "token", "GITHUB_SHA": self.git("rev-parse", "HEAD"), "VERSION_CODE": str(code), "GITHUB_OUTPUT": str(outputs)}
        with contextlib.redirect_stdout(out):
            status = play.main(list(argv), env, self.google.url, pause=0)
        return status, out.getvalue(), outputs.read_text()

    def check(self, *argv):
        status, said, output = self.run_main("check", *argv)
        return {"send=true\n": True, "send=false\n": False}.get(output, f"{status} {said}")

    def send(self, **kw):
        return self.run_main("send", str(self.dir / "phone.aab"), str(self.dir / "watch.aab"), **kw)[:2]

    def in_tracks(self):
        t = self.google.live["tracks"]
        return [c for n in ("qa", "wear:qa") for r in t.get(n, []) for c in r["versionCodes"]]


class Changes(Case):
    def test_nothing_new(self):
        self.live(self.first)
        self.assertIs(self.check(), False)

    def test_only_docs_tests_and_ci(self):
        self.live(self.first)
        self.commit("Around the apps", "README.md", "wear/README.md", "docs/a.html", ".github/workflows/ci.yml",
                    "scripts/play.py", "app/src/test/java/T.kt", "wear/src/test/java/T.kt", "LICENSE")
        self.assertIs(self.check(), False)

    def test_the_apps_changed(self):
        for f in ("app/src/main/A.kt", "wear/src/main/B.kt", "shared/src/main/assets/i18n/be.json", "app/build.gradle.kts",
                  "gradle.properties", "app/src/main/assets/help.md", "something/new"):
            with self.subTest(f):
                self.live(self.git("rev-parse", "HEAD"))
                self.commit("Change " + f, f)
                self.assertIs(self.check(), True)

    def test_moved_out_of_the_app_is_a_change(self):
        self.live(self.first)
        Path("app/src/test").mkdir(parents=True)
        self.git("mv", "app/src/main/A.kt", "app/src/test/A.kt")
        self.commit("Move")
        self.assertIs(self.check(), True)

    def test_a_change_taken_back(self):
        self.live(self.first)
        self.commit("There", "app/src/main/A.kt")
        self.commit("And back", "app/src/main/A.kt", text="The first one")
        self.assertIs(self.check(), False)

    def test_first_time_by_hand_or_not_the_same_commit(self):
        second = self.commit("Docs", "README.md")
        self.assertIs(self.check(), True)
        self.live("by hand")
        self.assertIs(self.check(), True)
        self.live("f" * 40)  # not in this repository
        self.assertIs(self.check(), True)
        self.live(self.first, watch_commit=second)
        self.assertIs(self.check(), True)

    def test_by_hand_without_changes(self):
        self.live(self.first)
        self.assertIs(self.check("--force"), True)

    def test_looking_changes_nothing(self):
        self.check()
        self.assertEqual(self.google.edits, {})
        self.assertFalse(self.google.did("^PUT|commit|bundles"))

    def test_a_failed_evening_is_sent_the_next_one(self):
        self.live(self.first)
        self.commit("A new heart", "app/src/main/A.kt")
        self.google.in_review = True
        self.assertEqual(self.send()[0], 1)
        self.assertIs(self.check(), True)
        self.google.in_review = False
        self.assertEqual(self.send()[0], 0)
        self.assertIs(self.check(), False)

    def test_somebodys_unfinished_release_stops_it(self):
        self.live(self.first, status="draft")
        status, said, output = self.run_main("check")
        self.assertEqual((status, output), (1, ""))
        self.assertIn("unfinished release", said)


class Sending(Case):
    def test_both_in_one_edit(self):
        self.live(self.first)
        head = self.commit("A new heart", "app/src/main/A.kt")
        self.commit("Docs: not for testers", "README.md")
        head = self.git("rev-parse", "HEAD")
        self.assertEqual(self.send()[0], 0)
        tracks = self.google.live["tracks"]
        self.assertEqual(tracks["qa"], [{"name": f"1016 {head}", "versionCodes": ["1016"], "status": "completed",
                                         "releaseNotes": [{"language": "en-US", "text": "• A new heart"}]}])
        self.assertEqual(tracks["wear:qa"][0]["versionCodes"], ["100001016"])
        self.assertEqual(tracks["alpha"][0]["name"], "theirs")
        self.assertEqual(len(self.google.did(":commit")), 1)
        self.assertLessEqual(len(tracks["qa"][0]["name"]), 50)  # Play Console's limit

    def test_one_bundle_does_not_upload(self):
        self.live(self.first)
        for at in (1, 2):
            with self.subTest(at):
                before, uploads = json.dumps(self.google.live), []
                real = play.Play.call

                def call(it, method, path, body=None, file=None):
                    if file is not None:
                        uploads.append(1)
                        if at == 1 or len(uploads) % 2 == 0:
                            raise play.Refused(500, "Internal error")
                    return real(it, method, path, body, file)

                play.Play.call = call
                try:
                    status, said = self.send()
                finally:
                    play.Play.call = real
                self.assertEqual(status, 1, said)
                self.assertEqual(json.dumps(self.google.live), before)
                self.assertEqual(self.google.edits, {})
                self.assertFalse(self.google.did("commit|^PUT"))

    def test_a_bad_minute(self):
        self.google.fail = [{"at": "upload", "times": 1, "status": 503, "text": "later"}]
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(self.in_tracks(), ["1016", "100001016"])

    def test_the_answer_to_commit_is_lost(self):
        self.google.fail = [{"at": ":commit", "times": 1, "status": 502, "text": "bad gateway", "after": True}]
        status, said = self.send()
        self.assertEqual(status, 0, said)
        self.assertIn("already in internal testing", said)
        self.assertEqual(len(self.google.did(":commit")), 1)

    def test_again_after_success(self):
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(len(self.google.did(":commit")), 1)

    def test_number_uploaded_already(self):
        self.google.live["bundles"] = {1016: hashlib.sha256(PHONE).hexdigest()}
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(len(self.google.did("upload/")), 1)
        self.assertEqual(self.in_tracks(), ["1016", "100001016"])

    def test_number_used_but_not_listed(self):
        self.google.burned = {1016}
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(self.in_tracks(), ["1016", "100001016"])

    def test_number_taken_by_another_build(self):
        self.google.live["bundles"] = {1016: "0" * 64}
        status, said = self.send()
        self.assertEqual(status, 1)
        self.assertIn("another build", said)
        self.assertEqual(self.in_tracks(), [])

    def test_the_wrong_number_inside(self):
        status, said = self.send(code=1017)
        self.assertEqual(status, 1)
        self.assertIn("not 1017", said)
        self.assertEqual(self.in_tracks(), [])

    def test_an_old_run_does_not_go_over_a_newer_build(self):
        self.live(self.first, code=1020)
        self.assertEqual(self.send()[0], 1)
        self.assertEqual(self.in_tracks(), ["1020", "100001020"])

    def test_others_review_is_left_alone(self):
        self.google.in_review = True
        status, said = self.send()
        self.assertEqual(status, 1)
        self.assertIn("left alone", said)
        self.assertTrue(self.google.in_review)
        self.assertEqual(self.in_tracks(), [])
        self.assertEqual(len(self.google.did(":commit")), 1)  # not tried again

    def test_the_app_is_a_draft(self):
        self.google.draft_app = True
        status, said = self.send()
        self.assertEqual(status, 1)
        self.assertIn("::error::The app is still a draft", said)
        self.assertEqual(self.in_tracks(), [])

    def test_no_watch_track(self):
        del self.google.live["tracks"]["wear:qa"]
        status, said = self.send()
        self.assertEqual(status, 1)
        self.assertIn("Wear OS form factor", said)
        self.assertEqual(self.in_tracks(), [])

    def test_the_other_names_of_the_tracks(self):
        t = self.google.live["tracks"]
        t["internal"], t["wear:internal"] = t.pop("qa"), t.pop("wear:qa")
        self.assertEqual(self.send()[0], 0)
        self.assertEqual(t.keys(), self.google.live["tracks"].keys())
        self.assertEqual(self.google.live["tracks"]["wear:internal"][0]["versionCodes"], ["100001016"])
        self.assertIs(self.check(), False)

    def test_no_access(self):
        self.google.fail = [{"at": "POST .*/edits$", "times": 9, "status": 403, "text": "The caller does not have permission"}]
        status, said = self.send()
        self.assertEqual(status, 1)
        self.assertIn("Users and permissions", said)
        self.assertEqual(len(self.google.log), 1)

    def test_no_english_listing_no_notes(self):
        self.live(self.first)
        self.commit("A new heart", "app/src/main/A.kt")
        self.google.listings = ["es-ES"]
        status, said = self.send()
        self.assertEqual(status, 0)
        self.assertNotIn("releaseNotes", self.google.live["tracks"]["qa"][0])
        self.assertIn("without", said)

    def test_notes_fit(self):
        for i in range(30):
            self.commit(f"Change number {i} of the day's thirty", "app/src/main/A.kt")
        text = play.whats_new(self.first, "HEAD")
        self.assertLessEqual(len(text), 500)
        self.assertTrue(text.startswith("• Change number 29"))


class OnlyInternal(Case):
    def test_no_other_track_and_nothing_else_is_written(self):
        it = play.Play("token", self.google.url)
        edit = it.open()
        self.google.log.clear()
        for method, path in (
                *[("PUT", f"/edits/1/tracks/{t}") for t in (
                    "production", "beta", "alpha", "wear:production", "wear:beta", "wear:alpha", "qa/../production", "qa%2F..%2Fbeta", "")],
                ("PATCH", "/edits/1/tracks/production"), ("PATCH", "/edits/1/tracks/qa"), ("POST", "/edits/1/tracks"),
                ("PUT", "/edits/1/listings/en-US"), ("PUT", "/edits/1/testers/qa"), ("DELETE", "/edits/1/listings"),
                ("POST", "/edits/1:commit"), ("POST", "/edits/1:commit?changesInReviewBehavior=CANCEL_IN_REVIEW_AND_SUBMIT")):
            with self.subTest(f"{method} {path}"), self.assertRaises(play.Stop):
                it.call(method, path, {})
        with self.assertRaises(play.Stop):
            edit.put(("production",), {"production": []}, {})
        self.assertEqual(self.google.log, [])

    def test_the_names_are_internal_testing(self):
        self.assertEqual({*play.PHONE_TRACKS, *play.WATCH_TRACKS}, {"qa", "internal", "wear:qa", "wear:internal"})


if __name__ == "__main__":
    unittest.main()
