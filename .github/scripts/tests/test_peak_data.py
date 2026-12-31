# SPDX-FileCopyrightText: 2026 The yamamuki Authors
# SPDX-License-Identifier: MIT

"""peak_data.py の単体テスト。通信はせず、Release の取得は差し替える。

python3 -m unittest discover -s .github/scripts/tests（リポジトリの直下で実行）
"""

import gzip
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import peak_data as pd  # noqa: E402

STABLE_OLD = "osm-peaks-20261007T071401Z-37585754546-1"
STABLE_NEW = "osm-peaks-20261101T032300Z-40000000000-1"
DEV = "osm-peaks-dev-20261009T095556Z-37914319482-1"
GSI_DEV = "gsi-peaks-dev-20261018T115950Z-39125416076-1"
GSI_STABLE = "gsi-peaks-20261101T000000Z-40000000001-1"
# yamamuki-data#97 からの試用版（Pre-release）。正式版と同じ形のタグで、正式公開しても同じタグのまま。
TRIAL = "osm-peaks-20261111T230049Z-43034503942-2"


def manifest_bytes(tag, count=14035, schema=5, data_schema=5):
    dataset, channel = pd.parse_tag(tag)
    version = tag.removeprefix(f"{dataset}-dev-" if channel == "dev" else f"{dataset}-")
    manifest = {
        "schemaVersion": schema, "dataSchemaVersion": data_schema, "name": "山頂", "version": version,
        "fileName": f"{dataset}.json.gz",
        "downloadUrl": f"https://github.com/shohei0205/yamamuki-data/releases/download/{tag}/{dataset}.json.gz",
        "sha256": "0" * 64, "sizeBytes": 505256, "pointCount": count,
    }
    if schema >= 6:
        # 版 6 は形式の名前が入り、件数と出典が metadata にまとまる。
        del manifest["pointCount"]
        manifest = {"schemaFormat": "yamamuki-manifest", **manifest, "dataSchemaFormat": "yamamuki-points",
                    "metadata": {"sources": [{"name": dataset, "license": "ODbL-1.0"}], "pointCount": count}}
    return (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode()


def entry(tag, sha="a" * 64):
    return {"manifestUrl": f"{pd.manifest_url_prefix(pd.parse_tag(tag)[0])}{tag}.json", "manifestSha256": sha}


def catalog(**datasets):
    return {"schemaVersion": 1, "datasets": {name.replace("_", "-"): value for name, value in datasets.items()}}


class SiteTestCase(unittest.TestCase):
    """一時フォルダに site/data/ を作り、カタログの stable が STABLE_OLD を指し、current.json は廃止済みの状態から始める。"""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        for dataset in pd.DATASETS:
            (self.root / pd.manifests_dir(dataset)).mkdir(parents=True)
        data = manifest_bytes(STABLE_OLD)
        pd.manifest_path(self.root, STABLE_OLD).write_bytes(data)
        pd.write_catalog(self.root, catalog(osm_peaks={"stable": pd.entry_for(STABLE_OLD, data)}))
        pd.write_json(pd.pointer_path(self.root), pd.RETIRED_POINTER)
        self.releases = {
            STABLE_NEW: (manifest_bytes(STABLE_NEW, count=14100), {"html_url": "https://example.invalid/r", "body": ""}),
            DEV: (manifest_bytes(DEV, count=14038), {"prerelease": True, "html_url": "https://example.invalid/d"}),
            GSI_DEV: (manifest_bytes(GSI_DEV, count=17225, schema=6, data_schema=6), {"prerelease": True}),
            GSI_STABLE: (manifest_bytes(GSI_STABLE, count=17300, schema=6, data_schema=6), {}),
            TRIAL: (manifest_bytes(TRIAL, count=14096, schema=6, data_schema=6), {"prerelease": True}),
        }
        patcher = mock.patch.object(pd, "release_manifest", side_effect=lambda tag: self.releases[tag])
        patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(self.tmp.cleanup)

    def catalog(self):
        return pd.read_catalog(self.root)

    def tags(self):
        return pd.validate_catalog(self.catalog())

    def pointer(self):
        return pd.read_pointer(self.root)


class ParseTagTest(unittest.TestCase):
    def test_reads_dataset_and_channel(self):
        self.assertEqual(("osm-peaks", "stable"), pd.parse_tag(STABLE_OLD))
        self.assertEqual(("osm-peaks", "dev"), pd.parse_tag(DEV))
        self.assertEqual(("gsi-peaks", "dev"), pd.parse_tag(GSI_DEV))
        self.assertEqual(("gsi-peaks", "stable"), pd.parse_tag(GSI_STABLE))

    def test_rejects_other_releases(self):
        for tag in ("peaks-20261007T084736Z-37595744056-1", "issue-60-gsi-json-20261014-3d694f2", "osm-peaks-dev-x"):
            with self.subTest(tag=tag):
                self.assertIsNone(pd.parse_tag(tag))


class ValidateCatalogTest(unittest.TestCase):
    def test_accepts_osm_and_gsi(self):
        tags = pd.validate_catalog(catalog(osm_peaks={"stable": entry(STABLE_OLD), "dev": entry(DEV)},
                                           gsi_peaks={"dev": entry(GSI_DEV)}))
        self.assertEqual({"osm-peaks": {"stable": STABLE_OLD, "dev": DEV}, "gsi-peaks": {"dev": GSI_DEV}}, tags)

    def test_rejects_url_outside_manifests_of_the_dataset(self):
        bad = {"manifestUrl": "https://shohei0205.github.io/yamamuki-data/peaks/manifest.json", "manifestSha256": "a" * 64}
        # gsi-peaks の manifest を osm-peaks の置き場所から指すのも、osm-peaks に gsi-peaks を書くのも受け付けない。
        wrong_dir = {"manifestUrl": f"{pd.manifest_url_prefix('osm-peaks')}{GSI_DEV}.json", "manifestSha256": "a" * 64}
        for value in (catalog(osm_peaks={"stable": bad}),
                      catalog(osm_peaks={"stable": entry(STABLE_OLD)}, gsi_peaks={"dev": wrong_dir}),
                      catalog(osm_peaks={"stable": entry(STABLE_OLD), "dev": entry(GSI_DEV)})):
            with self.subTest(catalog=value), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(value)

    def test_rejects_dev_release_in_stable(self):
        with self.assertRaises(pd.PeakDataError):
            pd.validate_catalog(catalog(osm_peaks={"stable": entry(DEV)}))

    def test_requires_osm_stable_and_known_keys(self):
        for value in (catalog(osm_peaks={"dev": entry(DEV)}),
                      catalog(gsi_peaks={"dev": entry(GSI_DEV)}),
                      catalog(osm_peaks={"stable": entry(STABLE_OLD)}, gsi_peaks={}),
                      catalog(osm_peaks={"stable": entry(STABLE_OLD), "beta": entry(DEV)}),
                      catalog(osm_peaks={"stable": entry(STABLE_OLD)}, other={"dev": entry(DEV)}),
                      {**catalog(osm_peaks={"stable": entry(STABLE_OLD)}), "schemaVersion": 2},
                      {**catalog(osm_peaks={"stable": entry(STABLE_OLD)}), "extra": 1}):
            with self.subTest(catalog=value), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(value)


class ValidateRetiredPointerTest(unittest.TestCase):
    def test_accepts_only_retired_content(self):
        pd.validate_retired_pointer({"schemaVersion": 999})
        for pointer in ({"schemaVersion": 1, "stable": entry(STABLE_OLD)},
                        {"schemaVersion": 999, "stable": entry(STABLE_OLD)},
                        {"schemaVersion": 1000}, []):
            with self.subTest(pointer=pointer), self.assertRaises(pd.PeakDataError):
                pd.validate_retired_pointer(pointer)


class ValidateManifestTest(unittest.TestCase):
    def test_stable_accepts_v5_and_v6_but_not_newer(self):
        # 版 6 は 0.8.0 から読める。0.6.0・0.7.0 のサポートは終えたので stable にも使える。
        self.assertEqual(6, pd.validate_manifest(manifest_bytes(STABLE_NEW, schema=6, data_schema=6),
                                                 STABLE_NEW, "stable")["schemaVersion"])
        self.assertEqual(5, pd.validate_manifest(manifest_bytes(STABLE_NEW), STABLE_NEW, "stable")["schemaVersion"])
        with self.assertRaises(pd.PeakDataError):
            pd.validate_manifest(manifest_bytes(STABLE_NEW, schema=7, data_schema=7), STABLE_NEW, "stable")

    def test_reads_count_of_v6_from_metadata(self):
        manifest = pd.validate_manifest(manifest_bytes(DEV, count=14038, schema=6, data_schema=6), DEV, "dev")
        self.assertEqual(14038, pd.point_count(manifest))
        self.assertEqual(14035, pd.point_count(json.loads(manifest_bytes(STABLE_OLD))))

    def test_rejects_v6_of_other_formats_or_without_count(self):
        def broken(change):
            manifest = json.loads(manifest_bytes(DEV, schema=6, data_schema=6))
            change(manifest)
            return json.dumps(manifest).encode()

        for name, change in (("schemaFormat", lambda m: m.update(schemaFormat="other")),
                             ("dataSchemaFormat", lambda m: m.update(dataSchemaFormat="other")),
                             ("metadata なし", lambda m: m.pop("metadata")),
                             ("件数なし", lambda m: m["metadata"].pop("pointCount")),
                             ("件数が文字列", lambda m: m["metadata"].update(pointCount="14038")),
                             ("件数が真偽値", lambda m: m["metadata"].update(pointCount=True))):
            with self.subTest(name), self.assertRaises(pd.PeakDataError):
                pd.validate_manifest(broken(change), DEV, "dev")

    def test_rejects_version_not_matching_tag(self):
        with self.assertRaises(pd.PeakDataError):
            pd.validate_manifest(manifest_bytes(STABLE_OLD), STABLE_NEW, "stable")

    def test_rejects_file_name_of_other_dataset(self):
        manifest = json.loads(manifest_bytes(DEV, schema=6, data_schema=6))
        manifest["fileName"] = "gsi-peaks.json.gz"
        manifest["downloadUrl"] = manifest["downloadUrl"].replace("osm-peaks.json.gz", "gsi-peaks.json.gz")
        with self.assertRaises(pd.PeakDataError):
            pd.validate_manifest(json.dumps(manifest).encode(), DEV, "dev")

    def test_gsi_stable_needs_v6_but_not_the_app_format(self):
        self.assertEqual(6, pd.validate_manifest(manifest_bytes(GSI_STABLE, schema=6, data_schema=6),
                                                 GSI_STABLE, "stable")["schemaVersion"])
        with self.assertRaises(pd.PeakDataError):
            pd.validate_manifest(manifest_bytes(GSI_DEV), GSI_DEV, "dev")


class SwapTest(SiteTestCase):
    def test_stable_copies_manifest_and_points_to_it(self):
        result = pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, False)
        self.assertTrue(result["changed"])
        self.assertEqual(f"data/stable/{STABLE_NEW}", result["branch"])
        data = pd.manifest_path(self.root, STABLE_NEW).read_bytes()
        self.assertEqual(self.releases[STABLE_NEW][0], data)
        self.assertEqual(pd.entry_for(STABLE_NEW, data), self.catalog()["datasets"]["osm-peaks"]["stable"])
        # 廃止した current.json は書き換えない。
        self.assertEqual(pd.RETIRED_POINTER, self.pointer())
        self.assertIn("+65", "\n".join(result["body"]))
        self.assertNotIn("current.json", "\n".join(result["body"]))
        # 前の版のコピーは残す。
        self.assertTrue(pd.manifest_path(self.root, STABLE_OLD).exists())

    def test_same_version_does_nothing(self):
        self.releases[STABLE_OLD] = (manifest_bytes(STABLE_OLD), {})
        self.assertFalse(pd.swap(self.root, "osm-peaks", "stable", STABLE_OLD, False)["changed"])

    def test_stable_refuses_dev_release(self):
        with self.assertRaises(pd.PeakDataError):
            pd.swap(self.root, "osm-peaks", "stable", DEV, False)

    def test_dev_writes_only_catalog(self):
        before = pd.pointer_path(self.root).read_bytes()
        pd.swap(self.root, "osm-peaks", "dev", DEV, False)
        self.assertEqual(DEV, self.tags()["osm-peaks"]["dev"])
        self.assertEqual(before, pd.pointer_path(self.root).read_bytes())

    def test_dev_then_stable_with_remove_dev(self):
        pd.swap(self.root, "osm-peaks", "dev", DEV, False)
        result = pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, True)
        self.assertNotIn("dev", self.catalog()["datasets"]["osm-peaks"])
        self.assertIn("dev", "\n".join(result["body"]))

    def test_remove_dev(self):
        self.assertFalse(pd.swap(self.root, "osm-peaks", "remove-dev", "", False)["changed"])
        pd.swap(self.root, "osm-peaks", "dev", DEV, False)
        self.assertTrue(pd.swap(self.root, "osm-peaks", "remove-dev", "", False)["changed"])
        self.assertEqual(["stable"], list(self.catalog()["datasets"]["osm-peaks"]))

    def test_works_without_pointer(self):
        pd.pointer_path(self.root).unlink()
        self.assertTrue(pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, False)["changed"])
        self.assertIsNone(self.pointer())

    def test_refuses_to_overwrite_existing_copy(self):
        pd.manifest_path(self.root, STABLE_NEW).write_bytes(b"{}\n")
        with self.assertRaises(pd.PeakDataError):
            pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, False)

    def test_latest_tag_is_used_when_tag_is_empty(self):
        with mock.patch.object(pd, "latest_tag", return_value=STABLE_NEW) as latest:
            pd.swap(self.root, "osm-peaks", "stable", "", False)
        latest.assert_called_once_with("osm-peaks")

    def test_dev_requires_tag(self):
        # 試用版は採用しなかったものも Pre-release のまま残るので、dev は最新を選ばずタグの指定を求める。
        for dataset in pd.DATASETS:
            with self.subTest(dataset=dataset), mock.patch.object(pd, "latest_tag") as latest, \
                    self.assertRaises(pd.PeakDataError):
                pd.swap(self.root, dataset, "dev", "", False)
            latest.assert_not_called()

    def test_trial_release_goes_to_dev_then_stable_with_same_copy(self):
        # 試用版（Pre-release）を dev で試し、正式公開のあと同じタグを stable にする。
        pd.swap(self.root, "osm-peaks", "dev", TRIAL, False)
        self.assertEqual(TRIAL, self.tags()["osm-peaks"]["dev"])
        with self.assertRaises(pd.PeakDataError):
            pd.swap(self.root, "osm-peaks", "stable", TRIAL, True)
        self.releases[TRIAL] = (self.releases[TRIAL][0], {})
        result = pd.swap(self.root, "osm-peaks", "stable", TRIAL, True)
        self.assertTrue(result["changed"])
        self.assertEqual({"osm-peaks": {"stable": TRIAL}}, self.tags())
        self.assertEqual(pd.RETIRED_POINTER, self.pointer())


class SwapGsiTest(SiteTestCase):
    def test_dev_adds_gsi_without_touching_osm(self):
        before = pd.pointer_path(self.root).read_bytes()
        result = pd.swap(self.root, "gsi-peaks", "dev", GSI_DEV, False)
        self.assertTrue(result["changed"])
        self.assertEqual({"osm-peaks": {"stable": STABLE_OLD}, "gsi-peaks": {"dev": GSI_DEV}}, self.tags())
        self.assertEqual(self.releases[GSI_DEV][0], (self.root / pd.manifests_dir("gsi-peaks") / f"{GSI_DEV}.json").read_bytes())
        self.assertEqual(before, pd.pointer_path(self.root).read_bytes())
        self.assertIn("設定の「山データ」から選べる", "\n".join(result["body"]))

    def test_stable_does_not_touch_pointer(self):
        before = pd.pointer_path(self.root).read_bytes()
        pd.swap(self.root, "gsi-peaks", "stable", GSI_STABLE, False)
        self.assertEqual(GSI_STABLE, self.tags()["gsi-peaks"]["stable"])
        self.assertEqual(before, pd.pointer_path(self.root).read_bytes())

    def test_refuses_tag_of_other_dataset(self):
        for dataset, tag in (("gsi-peaks", DEV), ("osm-peaks", GSI_DEV)):
            with self.subTest(dataset=dataset), self.assertRaises(pd.PeakDataError):
                pd.swap(self.root, dataset, "dev", tag, False)

    def test_remove_dev_drops_empty_dataset(self):
        pd.swap(self.root, "gsi-peaks", "dev", GSI_DEV, False)
        result = pd.swap(self.root, "gsi-peaks", "remove-dev", "", False)
        self.assertEqual("data/remove-dev/gsi-peaks", result["branch"])
        self.assertNotIn("gsi-peaks", self.catalog()["datasets"])


class CheckDataTest(unittest.TestCase):
    def check(self, document):
        body = gzip.compress(json.dumps(document).encode())
        manifest = {"downloadUrl": "https://example.invalid/osm-peaks.json.gz", "sizeBytes": len(body),
                    "sha256": hashlib.sha256(body).hexdigest()}
        with mock.patch.object(pd, "http_get", return_value=body):
            return pd.check_data(manifest, DEV)

    def test_counts_array_of_v5_and_points_of_v6(self):
        self.assertEqual(2, self.check([{"osmId": 1}, {"osmId": 2}]))
        self.assertEqual(3, self.check({"schemaFormat": "yamamuki-points", "schemaVersion": 6, "metadata": {},
                                        "points": [{"id": "osm:1"}, {"id": "osm:2"}, {"id": "gsi-vector:3"}]}))

    def test_rejects_document_without_points(self):
        for document in ({"schemaVersion": 6}, {"points": {}}, "文字列"):
            with self.subTest(document=document), self.assertRaises(pd.PeakDataError):
                self.check(document)


class SwapV6Test(SiteTestCase):
    def test_dev_accepts_v6_and_compares_count_with_v5(self):
        self.releases[DEV] = (manifest_bytes(DEV, count=14000, schema=6, data_schema=6), {"prerelease": True})
        result = pd.swap(self.root, "osm-peaks", "dev", DEV, False)
        self.assertTrue(result["changed"])
        body = "\n".join(result["body"])
        self.assertIn("14,000 件", body)
        self.assertIn("schemaVersion 6", body)
        self.assertEqual(DEV, self.tags()["osm-peaks"]["dev"])

    def test_stable_accepts_v6(self):
        self.releases[STABLE_NEW] = (manifest_bytes(STABLE_NEW, count=14096, schema=6, data_schema=6), {})
        result = pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, False)
        self.assertEqual(STABLE_NEW, self.tags()["osm-peaks"]["stable"])
        self.assertIn("schemaVersion 6", "\n".join(result["body"]))


class CheckTest(SiteTestCase):
    """check を、git と通信を差し替えて動かす。base にはカタログが無いことにする。"""

    def run_check(self):
        def git(*args):
            if args[0] == "show":
                raise subprocess.CalledProcessError(128, "git")
            return ""

        with mock.patch.object(pd, "git", side_effect=git), mock.patch.object(pd, "check_data", return_value=1) as data, \
                mock.patch("builtins.print"):
            pd.check(self.root, "origin/main", False)
        return data

    def test_passes_and_reads_data_only_of_osm(self):
        pd.swap(self.root, "gsi-peaks", "dev", GSI_DEV, False)
        data = self.run_check()
        self.assertEqual([STABLE_OLD], [call.args[1] for call in data.call_args_list])

    def test_fails_when_pointer_is_not_retired(self):
        pd.write_json(pd.pointer_path(self.root), {"schemaVersion": 1, "stable": pd.entry_for(STABLE_OLD, manifest_bytes(STABLE_OLD))})
        with self.assertRaises(pd.PeakDataError):
            self.run_check()

    def test_passes_without_pointer(self):
        pd.pointer_path(self.root).unlink()
        self.run_check()

    def test_compares_count_with_catalog_of_base(self):
        old = manifest_bytes(STABLE_OLD, count=20000)
        shown = {"origin/main:site/data/catalog.json":
                 json.dumps(catalog(osm_peaks={"stable": pd.entry_for(STABLE_OLD, old)})),
                 f"origin/main:site/data/osm-peaks/manifests/{STABLE_OLD}.json": old.decode()}

        def git(*args):
            if args[0] == "show":
                if args[1] not in shown:
                    raise subprocess.CalledProcessError(128, "git")
                return shown[args[1]]
            return ""

        with mock.patch.object(pd, "git", side_effect=git), mock.patch.object(pd, "check_data", return_value=1), \
                mock.patch("builtins.print"), self.assertRaises(pd.PeakDataError) as raised:
            pd.check(self.root, "origin/main", False)
        self.assertIn("1 件", str(raised.exception))

    def test_does_not_read_count_from_pointer_of_base(self):
        # base にカタログが無ければ、current.json があっても件数は比べない（カタログより前の形はもう読まない）。
        shown = {"origin/main:site/data/osm-peaks/current.json":
                 json.dumps({"schemaVersion": 1, "stable": entry(STABLE_OLD)})}

        def git(*args):
            if args[1] not in shown:
                raise subprocess.CalledProcessError(128, "git")
            return shown[args[1]]

        with mock.patch.object(pd, "git", side_effect=git):
            self.assertIsNone(pd.base_stable_count("origin/main"))

    def test_fails_when_sha256_differs(self):
        value = self.catalog()
        value["datasets"]["osm-peaks"]["stable"]["manifestSha256"] = "b" * 64
        pd.write_catalog(self.root, value)
        with self.assertRaises(pd.PeakDataError):
            self.run_check()


class ReleasesTest(unittest.TestCase):
    def test_reads_every_page(self):
        pages = {1: [{"tag_name": f"gsi-peaks-dev-{i}"} for i in range(100)], 2: [{"tag_name": STABLE_OLD}]}
        with mock.patch.object(pd, "api", side_effect=lambda path: pages[int(path.rsplit("=", 1)[1])]) as api:
            listing = pd.releases()
        self.assertEqual(101, len(listing))
        self.assertEqual(STABLE_OLD, listing[-1]["tag_name"])
        self.assertEqual(2, api.call_count)

    def test_gives_up_after_max_pages(self):
        with mock.patch.object(pd, "api", return_value=[{}] * 100), self.assertRaises(pd.PeakDataError):
            pd.releases(max_pages=2)


class LatestTagTest(unittest.TestCase):
    def test_picks_newest_stable_release(self):
        listing = [
            {"tag_name": STABLE_OLD, "published_at": "2026-10-07T07:20:00Z"},
            {"tag_name": STABLE_NEW, "published_at": "2026-11-01T03:40:00Z"},
            {"tag_name": DEV, "prerelease": True, "published_at": "2026-12-01T00:00:00Z"},
            {"tag_name": TRIAL, "prerelease": True, "published_at": "2026-12-01T00:00:00Z"},
            {"tag_name": "osm-peaks-20261201T000000Z-1-1", "draft": True, "published_at": None},
            {"tag_name": "peaks-20261007T084736Z-37595744056-1", "published_at": "2026-12-02T00:00:00Z"},
            {"tag_name": "gsi-peaks-20261202T000000Z-1-1", "published_at": "2026-12-03T00:00:00Z"},
            {"tag_name": "gsi-peaks-dev-20261202T000000Z-1-1", "prerelease": True, "published_at": "2026-12-03T00:00:00Z"},
        ]
        with mock.patch.object(pd, "releases", return_value=listing):
            # 試用版（Pre-release）と下書きは選ばない。
            self.assertEqual(STABLE_NEW, pd.latest_tag("osm-peaks"))
            self.assertEqual("gsi-peaks-20261202T000000Z-1-1", pd.latest_tag("gsi-peaks"))


class CheckHelpersTest(unittest.TestCase):
    def test_manifest_changes_separates_additions(self):
        prefix = "site/data/osm-peaks/manifests/"
        gsi = f"site/data/gsi-peaks/manifests/{GSI_DEV}.json"
        added, others = pd.manifest_changes(
            f"A\t{prefix}{STABLE_NEW}.json\nM\t{prefix}{STABLE_OLD}.json\nD\t{prefix}x.json\n"
            f"M\tsite/data/osm-peaks/current.json\nA\t{gsi}\nM\tsite/data/catalog.json\n")
        self.assertEqual([f"{prefix}{STABLE_NEW}.json", gsi], added)
        self.assertEqual(2, len(others))

    def test_count_drop(self):
        self.assertEqual(0.0, pd.count_drop(14000, 14100))
        self.assertAlmostEqual(0.1, pd.count_drop(14000, 12600))
        self.assertEqual(0.0, pd.count_drop(0, 10))


if __name__ == "__main__":
    unittest.main()


SURFACE = "esa-worldcover-z9"
SURFACE_TAG = "esa-worldcover-20261112T164326Z-43261736372-1"


def surface_manifest_bytes(tag=SURFACE_TAG, dataset=SURFACE, **changes):
    spec = pd.SURFACE_DATASETS[dataset]
    manifest = {
        "schemaFormat": "yamamuki-manifest", "schemaVersion": 6,
        "dataSchemaFormat": "yamamuki-sqlite", "dataSchemaVersion": 1,
        "name": "日本全国の地表", "version": tag.removeprefix(f"{spec['release']}-"),
        "fileName": spec["file"],
        "downloadUrl": f"https://github.com/shohei0205/yamamuki-data/releases/download/{tag}/{spec['file']}",
        "sha256": "0" * 64, "sizeBytes": 17572352,
        "datasets": [{"id": "esa-worldcover-japan", "kind": "surface", "formatVersion": 1}],
        **changes,
    }
    return (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode()


def surface_entry(data, tag=SURFACE_TAG, dataset=SURFACE):
    return {"manifestUrl": f"{pd.manifest_url_prefix(dataset)}{tag}.json", "manifestSha256": pd.sha256(data)}


class SurfaceCatalogTest(unittest.TestCase):
    def test_accepts_surface_dataset_next_to_peaks(self):
        data = surface_manifest_bytes()
        tags = pd.validate_catalog(catalog(osm_peaks={"stable": entry(STABLE_OLD)}, esa_worldcover_z9={"dev": surface_entry(data)}))
        self.assertEqual({"osm-peaks": {"stable": STABLE_OLD}, SURFACE: {"dev": SURFACE_TAG}}, tags)

    def test_rejects_tag_of_another_release_and_url_elsewhere(self):
        peaks = {"stable": entry(STABLE_OLD)}
        for url in (f"{pd.manifest_url_prefix(SURFACE)}{STABLE_OLD}.json",
                    f"{pd.manifest_url_prefix('osm-peaks')}{SURFACE_TAG}.json",
                    f"https://example.invalid/{SURFACE_TAG}.json"):
            with self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(catalog(osm_peaks=peaks, esa_worldcover_z9={"dev": {"manifestUrl": url, "manifestSha256": "a" * 64}}))
        with self.assertRaises(pd.PeakDataError):
            pd.validate_catalog(catalog(osm_peaks=peaks, esa_worldcover_z10={"dev": surface_entry(b"")}))

    def test_surface_manifest_name_is_per_file(self):
        self.assertEqual("esa-worldcover-z9.manifest.json", pd.surface_manifest_name(SURFACE))


class SurfaceManifestTest(unittest.TestCase):
    def test_accepts_the_manifest_of_the_dataset(self):
        manifest = pd.validate_surface_manifest(surface_manifest_bytes(), SURFACE_TAG, SURFACE)
        self.assertEqual(17572352, manifest["sizeBytes"])

    def test_rejects_other_formats_files_and_versions(self):
        other_file = "https://github.com/shohei0205/yamamuki-data/releases/download/" + SURFACE_TAG + "/esa-worldcover-z10.sqlite3"
        for changes in (
                {"schemaVersion": 5},
                {"dataSchemaFormat": "yamamuki-points"},
                {"dataSchemaVersion": 2},
                {"fileName": "esa-worldcover-z10.sqlite3", "downloadUrl": other_file},
                {"downloadUrl": "https://example.invalid/esa-worldcover-z9.sqlite3"},
                {"version": "20261201T000000Z-1-1"},
                {"sha256": "abc"},
                {"sizeBytes": pd.MAX_SURFACE_BYTES + 1},
                {"datasets": []},
                {"datasets": [{"id": "osm-peaks", "kind": "points", "formatVersion": 1}]},
                {"datasets": [{"id": "esa-worldcover-japan", "kind": "surface", "formatVersion": 2}]},
        ):
            with self.subTest(changes=changes), self.assertRaises(pd.PeakDataError):
                pd.validate_surface_manifest(surface_manifest_bytes(**changes), SURFACE_TAG, SURFACE)
        with self.assertRaises(pd.PeakDataError):
            pd.validate_surface_manifest(b"not json", SURFACE_TAG, SURFACE)


TERRAIN = "gsi-terrain-z10"
TERRAIN_TAG = "gsi-terrain-20261204T232102Z-47445993359-1"
TERRAIN_DATASETS = [{"id": "gsi-terrain-japan", "kind": "terrain", "formatVersion": 1}]


class TerrainManifestTest(unittest.TestCase):
    """地形データ（gsi-terrain）も、地表データと同じ決まりで、データセットの種類だけ terrain として確かめる。"""

    def test_accepts_terrain_dataset_in_catalog_and_manifest(self):
        data = surface_manifest_bytes(TERRAIN_TAG, TERRAIN, datasets=TERRAIN_DATASETS)
        tags = pd.validate_catalog(catalog(osm_peaks={"stable": entry(STABLE_OLD)},
                                           gsi_terrain_z10={"dev": surface_entry(data, TERRAIN_TAG, TERRAIN)}))
        self.assertEqual({"dev": TERRAIN_TAG}, tags[TERRAIN])
        manifest = pd.validate_surface_manifest(data, TERRAIN_TAG, TERRAIN)
        self.assertEqual("gsi-terrain-z10.sqlite3", manifest["fileName"])
        self.assertEqual("gsi-terrain-z10.manifest.json", pd.surface_manifest_name(TERRAIN))

    def test_rejects_surface_dataset_and_tag_of_surface_release(self):
        with self.assertRaises(pd.PeakDataError):
            pd.validate_surface_manifest(surface_manifest_bytes(TERRAIN_TAG, TERRAIN), TERRAIN_TAG, TERRAIN)
        with self.assertRaises(pd.PeakDataError):
            pd.validate_surface_manifest(surface_manifest_bytes(datasets=TERRAIN_DATASETS), SURFACE_TAG, SURFACE)
        with self.assertRaises(pd.PeakDataError):
            pd.validate_catalog(catalog(osm_peaks={"stable": entry(STABLE_OLD)},
                                        gsi_terrain_z10={"dev": surface_entry(b"", SURFACE_TAG, TERRAIN)}))

    def test_site_catalog_terrain_copies_are_readable(self):
        root = Path(__file__).resolve().parents[3]
        tags = pd.validate_catalog(pd.read_catalog(root))
        for dataset in (d for d in tags if pd.SURFACE_DATASETS.get(d, {}).get("kind") == "terrain"):
            for tag in tags[dataset].values():
                pd.validate_surface_manifest(pd.manifest_path(root, tag, dataset).read_bytes(), tag, dataset)


class SurfaceCheckTest(SiteTestCase):
    """カタログに地表データの dev を足した状態で、PR の確認を動かす。"""

    def setUp(self):
        super().setUp()
        self.data = surface_manifest_bytes()
        (self.root / pd.manifests_dir(SURFACE)).mkdir(parents=True)
        pd.manifest_path(self.root, SURFACE_TAG, SURFACE).write_bytes(self.data)
        self.write_catalog("dev")
        self.surface_release = (self.data, {"prerelease": True})
        self.sizes = []
        for name, value in (
                ("surface_release_manifest", lambda tag, dataset: self.surface_release),
                ("check_surface_data", lambda manifest, tag: self.sizes.append(manifest["sizeBytes"]) or manifest["sizeBytes"]),
                ("check_data", lambda manifest, tag: 14035),
                ("base_stable_count", lambda base: 14035),
        ):
            patcher = mock.patch.object(pd, name, side_effect=value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.added = f"A\tsite/data/{SURFACE}/manifests/{SURFACE_TAG}.json\n"
        patcher = mock.patch.object(pd, "git", side_effect=lambda *args: self.added)
        patcher.start()
        self.addCleanup(patcher.stop)

    def write_catalog(self, channel, data=None):
        stable = self.catalog()["datasets"]["osm-peaks"]["stable"]
        pd.write_catalog(self.root, catalog(osm_peaks={"stable": stable}, esa_worldcover_z9={channel: surface_entry(data or self.data)}))

    def test_passes_and_checks_the_data_file(self):
        pd.check(self.root, "origin/main", False)
        self.assertEqual([17572352], self.sizes)

    def test_write_catalog_keeps_the_surface_dataset(self):
        pd.write_catalog(self.root, self.catalog())
        self.assertEqual({"dev": SURFACE_TAG}, self.tags()[SURFACE])

    def test_fails_when_copy_differs_from_release(self):
        self.surface_release = (self.data + b" ", {"prerelease": True})
        with self.assertRaises(pd.PeakDataError):
            pd.check(self.root, "origin/main", False)

    def test_fails_when_sha256_in_catalog_differs(self):
        self.write_catalog("dev", data=b"another")
        with self.assertRaises(pd.PeakDataError):
            pd.check(self.root, "origin/main", False)

    def test_stable_refuses_prerelease_but_accepts_release(self):
        self.write_catalog("stable")
        with self.assertRaises(pd.PeakDataError):
            pd.check(self.root, "origin/main", False)
        self.surface_release = (self.data, {})
        pd.check(self.root, "origin/main", False)

    def test_fails_when_added_file_name_is_not_a_release_tag(self):
        self.added = f"A\tsite/data/{SURFACE}/manifests/{STABLE_OLD}.json\n"
        with self.assertRaises(pd.PeakDataError):
            pd.check(self.root, "origin/main", False)


class SurfaceTypesTest(unittest.TestCase):
    """カタログの surfaceTypes（地表データのタイプ「低精細」「標準」が指す地表・地形の種類）を確かめる。"""

    def catalog(self, low, standard=None, **datasets):
        """low と standard のタイプを置いたカタログ。standard を省くと stable で z9 を指す。"""
        datasets.setdefault("osm_peaks", {"stable": entry(STABLE_OLD)})
        datasets.setdefault("esa_worldcover_z9", {"stable": surface_entry(surface_manifest_bytes())})
        value = catalog(**datasets)
        value[pd.SURFACE_TYPES_KEY] = {"low": low, "standard": standard or {"stable": {"surface": SURFACE}}}
        return value

    def test_accepts_types_that_point_to_datasets(self):
        terrain = surface_manifest_bytes(TERRAIN_TAG, TERRAIN, datasets=TERRAIN_DATASETS)
        tags = pd.validate_catalog(self.catalog(
            {"stable": {"surface": SURFACE}, "dev": {"surface": SURFACE, "terrain": TERRAIN}},
            gsi_terrain_z10={"dev": surface_entry(terrain, TERRAIN_TAG, TERRAIN)}))
        # タイプは datasets を読んだ結果を変えない。
        self.assertEqual({"stable": SURFACE_TAG}, tags[SURFACE])

    def test_rejects_unknown_type_channel_and_role(self):
        for low in (
                {},
                {"beta": {"surface": SURFACE}},
                {"stable": {}},
                {"stable": {"background": SURFACE}},
                {"stable": {"surface": [SURFACE]}},
        ):
            with self.subTest(low=low), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(self.catalog(low))
        value = self.catalog({"stable": {"surface": SURFACE}})
        value[pd.SURFACE_TYPES_KEY]["high"] = {"stable": {"surface": SURFACE}}
        with self.assertRaises(pd.PeakDataError):
            pd.validate_catalog(value)

    def test_needs_every_type_with_stable_and_surface(self):
        terrain = surface_manifest_bytes(TERRAIN_TAG, TERRAIN, datasets=TERRAIN_DATASETS)
        terrain_stable = {"stable": surface_entry(terrain, TERRAIN_TAG, TERRAIN)}
        for low in (
                # 配布用のアプリは stable だけを読むので、dev だけのタイプは選択画面から消えてしまう。
                {"dev": {"surface": SURFACE}},
                # 方位盤の背景（surface）の無いタイプは置けない。
                {"stable": {"terrain": TERRAIN}},
                {"stable": {"surface": SURFACE}, "dev": {"terrain": TERRAIN}},
        ):
            with self.subTest(low=low), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(self.catalog(low, gsi_terrain_z10=terrain_stable))
        for surface_types in ({}, {"low": {"stable": {"surface": SURFACE}}}):
            value = self.catalog({"stable": {"surface": SURFACE}})
            value[pd.SURFACE_TYPES_KEY] = surface_types
            with self.subTest(surface_types=surface_types), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(value)

    def test_rejects_dataset_that_is_missing_or_of_another_kind(self):
        terrain = surface_manifest_bytes(TERRAIN_TAG, TERRAIN, datasets=TERRAIN_DATASETS)
        terrain_dev = {"dev": surface_entry(terrain, TERRAIN_TAG, TERRAIN)}
        for low in (
                {"stable": {"surface": "osm-peaks"}},
                {"stable": {"surface": "esa-worldcover-z10"}},
                {"stable": {"surface": SURFACE}, "dev": {"surface": TERRAIN}},
                {"stable": {"surface": SURFACE}, "dev": {"surface": SURFACE, "terrain": SURFACE}},
        ):
            with self.subTest(low=low), self.assertRaises(pd.PeakDataError):
                pd.validate_catalog(self.catalog(low, gsi_terrain_z10=terrain_dev))

    def test_stable_type_needs_stable_dataset_but_dev_type_can_use_dev(self):
        z10_dev = {"dev": surface_entry(surface_manifest_bytes(dataset="esa-worldcover-z10"), dataset="esa-worldcover-z10")}
        with self.assertRaises(pd.PeakDataError):
            pd.validate_catalog(self.catalog({"stable": {"surface": "esa-worldcover-z10"}}, esa_worldcover_z10=z10_dev))
        pd.validate_catalog(self.catalog({"stable": {"surface": SURFACE}, "dev": {"surface": "esa-worldcover-z10"}},
                                         esa_worldcover_z10=z10_dev))
        # 開発用のアプリは datasets の dev が無ければ stable を読むので、タイプの dev は stable だけの種類も指せる。
        pd.validate_catalog(self.catalog({"stable": {"surface": SURFACE}, "dev": {"surface": SURFACE}}))

    def test_site_catalog_types_point_to_stable_surface_and_terrain(self):
        root = Path(__file__).resolve().parents[3]
        value = pd.read_catalog(root)
        pd.validate_catalog(value)
        # 地表は、配布用の 1.0.0 が直接読む種類と同じものを指している。地形は 1.1.0 からの 3D の眺望に使う。
        self.assertEqual({"surface": "esa-worldcover-z9", "terrain": "gsi-terrain-z9"}, value[pd.SURFACE_TYPES_KEY]["low"]["stable"])
        self.assertEqual({"surface": "esa-worldcover-z10", "terrain": "gsi-terrain-z11"}, value[pd.SURFACE_TYPES_KEY]["standard"]["stable"])


class SwapKeepsSurfaceTypesTest(SiteTestCase):
    """山データの差し替えでカタログを書き直しても、surfaceTypes は残す。"""

    def test_swap_keeps_surface_types(self):
        value = self.catalog()
        value["datasets"][SURFACE] = {"stable": surface_entry(surface_manifest_bytes())}
        types = {type_id: {"stable": {"surface": SURFACE}} for type_id in pd.SURFACE_TYPES}
        value[pd.SURFACE_TYPES_KEY] = types
        pd.write_catalog(self.root, value)
        pd.swap(self.root, "osm-peaks", "stable", STABLE_NEW, False)
        self.assertEqual(types, self.catalog()[pd.SURFACE_TYPES_KEY])
        self.tags()
