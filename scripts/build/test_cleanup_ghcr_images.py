"""Unit tests for scripts/build/cleanup-ghcr-images.py."""

import importlib.util
import io
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import patch

MODULE_PATH = Path(__file__).with_name("cleanup-ghcr-images.py")
SPEC = importlib.util.spec_from_file_location("cleanup_ghcr_images", MODULE_PATH)
cleanup_ghcr_images = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(cleanup_ghcr_images)


def _http_error(code: int) -> urllib.error.HTTPError:
    return urllib.error.HTTPError(
        url="https://ghcr.io/v2/freerouting/freerouting/manifests/sha256:deadbeef",
        code=code,
        msg="error",
        hdrs=None,
        fp=io.BytesIO(b""),
    )


class CleanupGhcrImagesTest(unittest.TestCase):
    def test_collect_referenced_digests_skips_missing_404_manifests(self) -> None:
        root_digest = "sha256:1111"
        present_child = "sha256:2222"
        missing_child = "sha256:3333"

        def fake_fetch(_image: str, reference: str, _token: str) -> dict:
            if reference == root_digest:
                return {
                    "manifests": [
                        {"digest": present_child},
                        {"digest": missing_child},
                    ]
                }
            if reference == present_child:
                return {"config": {"digest": "sha256:cfg"}}
            if reference == missing_child:
                raise _http_error(404)
            raise AssertionError(f"Unexpected reference: {reference}")

        with patch.object(cleanup_ghcr_images, "fetch_ghcr_manifest", side_effect=fake_fetch):
            protected = cleanup_ghcr_images.collect_referenced_digests(
                "freerouting/freerouting",
                [root_digest],
                "token",
            )

        self.assertEqual(protected, {root_digest, present_child, missing_child})

    def test_collect_referenced_digests_reraises_non_404_errors(self) -> None:
        with patch.object(
            cleanup_ghcr_images,
            "fetch_ghcr_manifest",
            side_effect=_http_error(500),
        ):
            with self.assertRaises(urllib.error.HTTPError):
                cleanup_ghcr_images.collect_referenced_digests(
                    "freerouting/freerouting",
                    ["sha256:1111"],
                    "token",
                )

    def test_fetch_tag_revision_returns_none_on_missing_child_manifest(self) -> None:
        def fake_fetch(_image: str, reference: str, _token: str) -> dict:
            if reference == "nightly":
                return {"manifests": [{"digest": "sha256:missing"}]}
            raise _http_error(404)

        with patch.object(cleanup_ghcr_images, "fetch_ghcr_manifest", side_effect=fake_fetch):
            self.assertIsNone(
                cleanup_ghcr_images.fetch_tag_revision(
                    "freerouting/freerouting", "nightly", "token"
                )
            )

    def test_fetch_tag_revision_reraises_non_404_on_child_manifest(self) -> None:
        def fake_fetch(_image: str, reference: str, _token: str) -> dict:
            if reference == "nightly":
                return {"manifests": [{"digest": "sha256:err"}]}
            raise _http_error(500)

        with patch.object(cleanup_ghcr_images, "fetch_ghcr_manifest", side_effect=fake_fetch):
            with self.assertRaises(urllib.error.HTTPError):
                cleanup_ghcr_images.fetch_tag_revision(
                    "freerouting/freerouting", "nightly", "token"
                )


if __name__ == "__main__":
    unittest.main()
