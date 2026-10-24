import contextlib
import io
import hashlib
import unittest
from publish import BASE, PACKAGE, TRACK, PlayError, run


class FakeAPI:
    def __init__(self, track=TRACK, fail_upload=False):
        self.calls = []
        self.track = track
        self.fail_upload = fail_upload
        self.edits = 0

    def request(self, method, url, body=None, media=False):
        self.calls.append((method, url, body))
        if method == "POST" and url == BASE:
            self.edits += 1
            return {"id": "test-edit-" + str(self.edits)}
        if method == "GET" and url.endswith("/tracks"):
            return {"tracks": [{"track": self.track}]}
        if "/bundles?" in url:
            if self.fail_upload:
                raise PlayError("Synthetic upload failure", 400)
            return {"versionCode": 3, "sha256": hashlib.sha256(b"synthetic signed-bundle fixture").hexdigest()}
        if method == "GET" and "/tracks/" in url:
            return {"track": self.track, "releases": [{"status": "completed", "versionCodes": ["3"]}]}
        return {}


class PublishingSafetyTest(unittest.TestCase):
    def setUp(self):
        output = contextlib.redirect_stdout(io.StringIO())
        output.__enter__()
        self.addCleanup(output.__exit__, None, None, None)
        self.bundle = b"synthetic signed-bundle fixture"
        self.metadata = {"package": PACKAGE, "versionCode": 3, "sha256": hashlib.sha256(self.bundle).hexdigest()}

    def test_verify_never_uploads_updates_or_commits(self):
        api = FakeAPI()
        run(api, "verify")
        self.assertEqual([c[0] for c in api.calls], ["POST", "GET", "DELETE"])
        self.assertFalse(any(":commit" in c[1] or "/bundles" in c[1] for c in api.calls))

    def test_bundle_validation_discards_without_publishing(self):
        api = FakeAPI()
        run(api, "validate-bundle", self.metadata, self.bundle)
        self.assertTrue(any(c[1].endswith(":validate") for c in api.calls))
        self.assertFalse(any(c[1].endswith(":commit") for c in api.calls))
        self.assertEqual(api.calls[-1][0], "DELETE")

    def test_publish_commits_only_internal_and_checks_fresh_snapshot(self):
        api = FakeAPI()
        run(api, "publish-internal", self.metadata, self.bundle)
        updates = [c for c in api.calls if c[0] == "PUT"]
        self.assertEqual(len(updates), 1)
        self.assertTrue(updates[0][1].endswith("/tracks/" + TRACK))
        self.assertEqual(updates[0][2]["releases"][0]["versionCodes"], ["3"])
        self.assertEqual(sum(c[1].endswith(":commit") for c in api.calls), 1)
        self.assertEqual(api.edits, 2)
        self.assertEqual(api.calls[-1][0], "DELETE")

    def test_missing_internal_track_never_uploads_or_falls_back_to_production(self):
        api = FakeAPI(track="production")
        with self.assertRaises(PlayError):
            run(api, "publish-internal", self.metadata, self.bundle)
        self.assertEqual([c[0] for c in api.calls], ["POST", "GET", "DELETE"])

    def test_legacy_qa_track_is_not_used(self):
        api = FakeAPI(track="qa")
        with self.assertRaises(PlayError):
            run(api, "publish-internal", self.metadata, self.bundle)
        self.assertFalse(any("/bundles" in c[1] or c[0] == "PUT" for c in api.calls))

    def test_failed_upload_discards_its_edit_and_does_not_commit(self):
        api = FakeAPI(fail_upload=True)
        with self.assertRaises(PlayError):
            run(api, "publish-internal", self.metadata, self.bundle)
        self.assertEqual(api.calls[-1][0], "DELETE")
        self.assertFalse(any(c[1].endswith(":commit") for c in api.calls))

    def test_changed_bundle_rejected_before_any_api_request(self):
        api = FakeAPI()
        with self.assertRaises(ValueError):
            run(api, "publish-internal", self.metadata, b"different artifact")
        self.assertEqual(api.calls, [])

    def test_wrong_uploaded_digest_never_updates_or_commits(self):
        class WrongDigest(FakeAPI):
            def request(self, method, url, body=None, media=False):
                result = super().request(method, url, body, media)
                if "/bundles?" in url:
                    result["sha256"] = "0" * 64
                return result
        api = WrongDigest()
        with self.assertRaises(PlayError):
            run(api, "publish-internal", self.metadata, self.bundle)
        self.assertFalse(any(c[0] == "PUT" or c[1].endswith(":commit") for c in api.calls))
        self.assertEqual(api.calls[-1][0], "DELETE")

    def test_wrong_package_rejected_before_any_api_request(self):
        api = FakeAPI()
        with self.assertRaises(ValueError):
            run(api, "publish-internal", dict(self.metadata, package="another.app"), self.bundle)
        self.assertEqual(api.calls, [])

    def test_arbitrary_operation_cannot_select_production(self):
        api = FakeAPI()
        with self.assertRaises(ValueError):
            run(api, "production", self.metadata, self.bundle)
        self.assertEqual(api.calls, [])

    def test_cleanup_error_is_not_reported_as_success(self):
        class CleanupFailure(FakeAPI):
            def request(self, method, url, body=None, media=False):
                if method == "DELETE":
                    raise PlayError("Synthetic delete failure", 403)
                return super().request(method, url, body, media)
        with self.assertRaises(PlayError):
            run(CleanupFailure(), "verify")


if __name__ == "__main__":
    unittest.main()
