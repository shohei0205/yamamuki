// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PeakDataTest {
    // yamamuki-data の peaks/README.md の例と同じ形。2 件目は標高もふりがなも無い。
    private val json = """
        [{"osmId":3403990450,"name":"万三郎岳","latitude":34.8627963,"longitude":139.0018525,"elevationM":1405.6,
          "nameReading":"ばんざぶろうだけ","aliases":["天城山"],"wikipediaUrl":"https://ja.wikipedia.org/wiki/%E5%A4%A9%E5%9F%8E%E5%B1%B1","wikidataUrl":null},
         {"osmId":12,"name":"名無し標高","latitude":43.5,"longitude":142.9,"elevationM":null,
          "nameReading":null,"aliases":[],"wikipediaUrl":null,"wikidataUrl":"https://www.wikidata.org/wiki/Q1"}]
    """.trimIndent()
    private val gzip = gzip(json)

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // yamamuki-data の README.md の manifest 版 5 と同じ形。件数は pointCount、データ本体の版は dataSchemaVersion。
    private fun manifest(
        version: String = "v1",
        data: ByteArray = gzip,
        schemaVersion: Int = 5,
        dataSchemaVersion: String = "5",
        sourceTimestamp: String? = "2026-09-30T20:21:22Z",
    ) = """
        {"schemaVersion":$schemaVersion,"dataSchemaVersion":$dataSchemaVersion,"name":"山頂","version":"$version",
         "fileName":"osm-peaks.json.gz","downloadUrl":"https://example.com/osm-peaks.json.gz",
         "sha256":"${sha256(data).uppercase()}","sizeBytes":${data.size},"uncompressedSizeBytes":${json.length},"pointCount":2,
         ${sourceTimestamp?.let { "\"sourceTimestamp\":\"$it\"," }.orEmpty()}
         "license":"ODbL-1.0","attribution":"© OpenStreetMap contributors"}
    """.trimIndent()

    // 版 4 の manifest(0.5.0 まで配っていた形)。件数は mountainCount で、データ本体の版は書かれていない。
    private fun manifestV4() = """
        {"schemaVersion":4,"version":"v1","downloadUrl":"https://example.com/japan-mountains.json.gz",
         "fileName":"japan-mountains.json.gz","sha256":"${sha256(gzip)}","sizeBytes":${gzip.size},
         "uncompressedSizeBytes":${json.length},"mountainCount":2,"sourceTimestamp":"2026-09-30T20:21:22Z",
         "license":"ODbL-1.0","attribution":"© OpenStreetMap contributors"}
    """.trimIndent()

    @Test
    fun parsesManifestV5() {
        val m = PeakData.parseManifest(manifest())
        assertEquals(5, m.schemaVersion)
        assertEquals("v1", m.version)
        assertEquals("https://example.com/osm-peaks.json.gz", m.downloadUrl)
        assertEquals(sha256(gzip), m.sha256, "16進数は小文字にそろえる")
        assertEquals(gzip.size.toLong(), m.sizeBytes)
        assertEquals(2, m.mountainCount)
        assertEquals("2026-09-30T20:21:22Z", m.sourceTimestamp)
        // 版 5 では元データの日時を省略できる。
        assertEquals("", PeakData.parseManifest(manifest(sourceTimestamp = null)).sourceTimestamp)
    }

    // yamamuki-data の formats/manifest.md の manifest 版 6 と同じ形。件数と出典は metadata にある。
    private fun manifestV6(
        data: ByteArray = gzip,
        schemaFormat: String = "yamamuki-manifest",
        dataSchemaFormat: String = "yamamuki-points",
        dataSchemaVersion: String = "6",
        fileName: String = "osm-peaks.json.gz",
        experimental: Boolean? = null,
        metadata: String = """{"sources":[{"name":"日本百名山","latestTimestamp":"2026-01-01T00:00:00Z"},""" +
            """{"name":"osm-peaks","license":"ODbL-1.0","latestTimestamp":"2026-10-17T04:42:52Z"}],"pointCount":2}""",
    ) = """
        {"schemaFormat":"$schemaFormat","schemaVersion":6,"dataSchemaVersion":$dataSchemaVersion,"name":"山頂",
         "version":"20261018T115955Z-39125410649-1","fileName":"$fileName",${experimental?.let { "\"experimental\":$it," }.orEmpty()}
         "downloadUrl":"https://example.com/osm-peaks.json.gz","sha256":"${sha256(data)}","sizeBytes":${data.size},
         "uncompressedSizeBytes":100,"dataTimestamp":"2026-10-18T12:00:15Z","dataSchemaFormat":"$dataSchemaFormat",
         "metadata":$metadata}
    """.trimIndent()

    @Test
    fun parsesManifestV6() {
        val m = PeakData.parseManifest(manifestV6())
        assertEquals(6, m.schemaVersion)
        assertEquals("20261018T115955Z-39125410649-1", m.version)
        assertEquals("https://example.com/osm-peaks.json.gz", m.downloadUrl)
        assertEquals(2, m.mountainCount, "件数は metadata.pointCount から読む")
        assertEquals("2026-10-17T04:42:52Z", m.sourceTimestamp, "出典の latestTimestamp を読む")
        // 出典の名前によらず、latestTimestamp のうち最も新しいものを読む(2026-10-20 の版から元データの出典の名前が変わったため)。
        assertEquals(
            "2026-10-17T04:42:52Z",
            PeakData.parseManifest(
                manifestV6(
                    metadata = """{"sources":[{"name":"日本百名山"},{"name":"OpenStreetMap（ロシア極東連邦管区・Geofabrik 配布）","latestTimestamp":"2026-10-16T21:00:00Z"},""" +
                        """{"name":"OpenStreetMap（日本・Geofabrik 配布）","latestTimestamp":"2026-10-17T04:42:52Z"}],"pointCount":2}""",
                ),
            ).sourceTimestamp,
        )
        // どの出典にも latestTimestamp が無いときは空文字。
        assertEquals("", PeakData.parseManifest(manifestV6(metadata = """{"sources":[{"name":"osm-peaks"}],"pointCount":2}""")).sourceTimestamp)
        assertEquals("", PeakData.parseManifest(manifestV6(metadata = """{"pointCount":2}""")).sourceTimestamp)
    }

    @Test
    fun rejectsManifestV6OfOtherFormats() {
        // 形式の名前が違うものと、件数の無いものは読まない。
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(schemaFormat = "other")) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(dataSchemaFormat = "other")) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(metadata = """{"sources":[]}""")) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(metadata = """{"pointCount":"2"}""")) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6().replace("\"metadata\":", "\"meta\":")) }
        // 版 6 の manifest でも、データ本体の版が読めなければ断る。
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(dataSchemaVersion = "7")) }
    }

    @Test
    fun rejectsUnknownSchemaVersion() {
        val e = assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest(schemaVersion = 7)) }
        assertTrue(e.message!!.contains("アプリを更新"))
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest(schemaVersion = 3)) }
        // 版 4 はもう読まない(配る道が無くなったため)。
        assertTrue(assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV4()) }.message!!.contains("アプリを更新"))
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest(schemaVersion = 4)) }
    }

    @Test
    fun rejectsUnknownDataSchemaVersion() {
        val e = assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest(dataSchemaVersion = "7")) }
        assertTrue(e.message!!.contains("アプリを更新"))
        // データ本体の版が分からないときは、manifest の版から推測せずに断る。
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest(dataSchemaVersion = "null")) }
    }

    @Test
    fun rejectsBrokenManifest() {
        assertFailsWith<PeakDataException> { PeakData.parseManifest("""{"schemaVersion":5""") }
        assertFailsWith<PeakDataException> {
            PeakData.parseManifest("""{"schemaVersion":5,"dataSchemaVersion":5,"fileName":"osm-peaks.json.gz","version":"v1"}""")
        }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest().replace("https://example.com", "http://example.com")) }
    }

    @Test
    fun verifiesSizeAndSha256() {
        val m = PeakData.parseManifest(manifest())
        PeakData.verify(gzip, m)
        assertFailsWith<PeakDataException> { PeakData.verify(gzip.copyOf(gzip.size - 1), m) }
        val tampered = gzip.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertFailsWith<PeakDataException> { PeakData.verify(tampered, m) }
    }

    @Test
    fun parsesMountains() {
        val mountains = PeakData.parseMountains(gzip)
        assertEquals(
            listOf(
                Mountain(
                    "osm:3403990450", "万三郎岳", 34.8627963, 139.0018525, 1405.6,
                    nameReading = "ばんざぶろうだけ",
                    aliases = listOf("天城山"),
                    wikipediaUrl = "https://ja.wikipedia.org/wiki/%E5%A4%A9%E5%9F%8E%E5%B1%B1",
                ),
                Mountain("osm:12", "名無し標高", 43.5, 142.9, null, wikidataUrl = "https://www.wikidata.org/wiki/Q1"),
            ),
            mountains,
        )
    }

    @Test
    fun parsesPointsV5() {
        // 地点データ版 5。osmId の無い地点と、山頂以外の種別の地点は飛ばす。種別の無い地点は山頂として読む。
        val v5 = gzip(
            """
            [{"id":"1","type":"peak","osmId":1,"name":"山頂","latitude":35.0,"longitude":138.0,"elevationM":100.0,"tags":["日本百名山"]},
             {"id":"2","osmId":2,"name":"種別不明","latitude":35.1,"longitude":138.1,"type":null},
             {"id":"3","type":"parking","osmId":3,"name":"駐車場","latitude":35.2,"longitude":138.2},
             {"id":"4","type":"peak","name":"OSM と関連付けの無い山","latitude":35.3,"longitude":138.3}]
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                Mountain("osm:1", "山頂", 35.0, 138.0, 100.0, tags = listOf("日本百名山")),
                Mountain("osm:2", "種別不明", 35.1, 138.1, null),
            ),
            PeakData.parseMountains(v5),
        )
    }

    @Test
    fun parsesPointV5Fields() {
        // 地点データ版 5 で増えた項目と、読み仮名・別名・URL。形の合わない値は無いものとして扱う。
        val v5 = gzip(
            """
            [{"id":"1","type":"peak","osmId":1,"name":"富士山","latitude":35.36,"longitude":138.72,"elevationM":3776.0,
              "nameReading":" ふじさん ","aliases":["不二山","富士山",""," 芙蓉峰 ","不二山",3],
              "wikipediaUrl":"https://ja.wikipedia.org/wiki/x","wikidataUrl":"https://www.wikidata.org/wiki/Q39231",
              "tags":["日本百名山","日本百名山"],"graphic":{"svg":"<svg/>","scale":1.5},"unknown":{"a":1}},
             {"id":"2","type":"peak","osmId":2,"name":"山","latitude":35.0,"longitude":138.0,
              "nameReading":null,"aliases":null,"wikipediaUrl":"http://example.com/","wikidataUrl":"","tags":"日本百名山",
              "graphic":{"svg":"<svg/>","scale":-1}},
             {"id":"3","type":"peak","osmId":3,"name":"山","latitude":35.0,"longitude":138.0,"graphic":{"scale":2}}]
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                Mountain(
                    "osm:1", "富士山", 35.36, 138.72, 3776.0,
                    nameReading = "ふじさん",
                    aliases = listOf("不二山", "芙蓉峰"),
                    wikipediaUrl = "https://ja.wikipedia.org/wiki/x",
                    wikidataUrl = "https://www.wikidata.org/wiki/Q39231",
                    tags = listOf("日本百名山"),
                    graphic = PointGraphic("<svg/>", 1.5),
                ),
                Mountain("osm:2", "山", 35.0, 138.0, null, graphic = PointGraphic("<svg/>", 1.0)),
                Mountain("osm:3", "山", 35.0, 138.0, null),
            ),
            PeakData.parseMountains(v5),
        )
    }

    // yamamuki-data の points/formats/data.md の地点データ版 6 と同じ形。地点は points に入り、ID は osm:<ノード番号>。
    private val pointsV6 = """
        {"schemaFormat":"yamamuki-points","schemaVersion":6,
         "metadata":{"sources":[{"name":"osm-peaks"}],"pointCount":5,"tags":[{"name":"日本百名山","nameReading":"にほんひゃくめいざん"}]},
         "points":[
          {"id":"osm:3740788022","type":"peak","name":"鳥海山","nameReading":"ちょうかいさん","latitude":39.0990,"longitude":140.0490,
           "elevationM":2236,"provenance":{"dataSource":"osm","elevationSource":"supplement"},
           "aliases":[{"name":"出羽富士","nameReading":"でわふじ"},{"name":"鳥海山"},{"nameReading":"なし"},"秋田富士"],
           "wikipediaUrl":"https://ja.wikipedia.org/wiki/x","wikidataUrl":null,"tags":["日本百名山"]},
          {"id":"osm:2","type":"peak","name":"読みが二つ","nameReading":[" ","かな","カナ"],"latitude":35.0,"longitude":138.0,"elevationM":null,"aliases":[]},
          {"id":"gsi-vector:abc","type":"peak","name":"国土地理院の山","latitude":35.1,"longitude":138.1,"elevationM":100},
          {"id":"osm:x1","type":"peak","name":"番号でない","latitude":35.2,"longitude":138.2},
          {"id":"osm:3","type":"parking","name":"駐車場","latitude":35.3,"longitude":138.3}]}
    """.trimIndent()

    @Test
    fun parsesPointsV6() {
        // OSM 以外の ID と、形の違う ID の地点は飛ばす。別名は name を読み、読み仮名が配列なら最初の空でないものを読む。
        assertEquals(
            listOf(
                Mountain(
                    "osm:3740788022", "鳥海山", 39.0990, 140.0490, 2236.0,
                    nameReading = "ちょうかいさん",
                    aliases = listOf("出羽富士", "秋田富士"),
                    wikipediaUrl = "https://ja.wikipedia.org/wiki/x",
                    tags = listOf("日本百名山"),
                ),
                Mountain("osm:2", "読みが二つ", 35.0, 138.0, null, nameReading = "かな"),
            ),
            PeakData.parseMountains(gzip(pointsV6)),
        )
    }

    @Test
    fun rejectsDocumentWithoutPoints() {
        assertFailsWith<PeakDataException> { PeakData.parseMountains(gzip("""{"schemaVersion":6}""")) }
        assertFailsWith<PeakDataException> { PeakData.parseMountains(gzip("\"文字列\"")) }
    }

    @Test
    fun replacesV5DataWithV6Data() = runTest {
        // 版 5 の山データを取り込んだ端末に、版 6 の山データが届いたときに入れ替わる。山は同じノード番号で引き継ぐ。
        val cache = InMemoryMountainCache()
        val source = FakeSource(manifest(), gzip)
        val updater = PeakDataUpdater(source, cache)
        val installed = updater.update(null).installed
        assertEquals(setOf("osm:3403990450", "osm:12"), cache.mountains.keys)

        val v6 = gzip(pointsV6)
        source.manifestBody = manifestV6(data = v6)
        source.data = v6
        source.etag = "\"e2\""
        val result = updater.update(installed)

        assertIs<UpdateResult.Updated>(result)
        assertEquals("20261018T115955Z-39125410649-1", result.installed.version)
        assertEquals(setOf("osm:3740788022", "osm:2"), cache.mountains.keys)
        assertEquals(2, result.installed.mountainCount, "件数は実際に読めた山の数")
    }

    @Test
    fun rejectsDataThatIsNotGzip() {
        assertFailsWith<PeakDataException> { PeakData.parseMountains(json.toByteArray()) }
    }

    @Test
    fun importsAndRebuildsCoverageFromPoints() = runTest {
        val data = gzip("""{"metadata":{"coverage":{"geometry":${sampleCoverage.encode()}}},"points":$json}""")
        val cache = InMemoryMountainCache()
        val updater = PeakDataUpdater(FakeSource(manifest(data = data), data), cache, InMemoryArchive())
        val installed = updater.update(null).installed
        assertEquals(sampleCoverage.tiles, installed.coverage?.tiles)
        assertTrue(Tile.of(40.0, 141.0) in cache.tiles)
        assertFalse(Tile.of(35.1, 129.05) in cache.tiles)
        val rebuilt = updater.rebuild(installed.copy(readerVersion = 2, coverage = null))
        assertEquals(sampleCoverage.tiles, rebuilt?.coverage?.tiles)
        val legacy = PeakDataUpdater(FakeSource(manifest(), gzip), cache).update(null).installed
        assertNull(legacy.coverage)
        assertEquals(PointCoverage.fallback.tiles, legacy.effectiveCoverage.tiles)
        assertTrue(Tile.of(40.0, 141.0) in cache.tiles)
        assertFalse(Tile.of(20.1, 153.9) in cache.tiles)
    }

    @Test
    fun tilesCoverSeaBetweenMountains() {
        val tiles = PeakData.tilesOf(PeakData.parseMountains(gzip), sampleCoverage)
        // 提供範囲に入る海のタイルも含む。
        assertTrue(Tile.of(40.0, 141.0) in tiles)
        assertTrue(Tile.of(20.1, 153.9) in tiles)
        // 日本の外の陸地は含めない(「データがありません」と知らせるため)。
        assertTrue(Tile.of(35.1, 129.05) !in tiles, "釜山")
        assertTrue(Tile.of(33.4, 126.5) !in tiles, "済州島")
        assertTrue(Tile.of(37.5, 127.0) !in tiles, "ソウル")
        assertTrue(Tile.of(43.1, 131.9) !in tiles, "ウラジオストク")
        assertTrue(Tile.of(45.8, 142.5) !in tiles, "サハリンの南端")
        // 境目の近くにある日本の島や岬のタイルは含める。
        assertTrue(Tile.of(34.4, 129.3) in tiles, "対馬")
        assertTrue(Tile.of(45.52, 141.94) in tiles, "宗谷岬")
        assertTrue(Tile.of(42.15, 139.45) in tiles, "奥尻島")
        assertTrue(Tile.of(45.3, 148.5) in tiles, "択捉島")
        assertTrue(Tile.of(32.7, 128.8) in tiles, "五島列島")
        // 範囲の外にある山も、その山のタイルまで広げて取り込む。
        assertTrue(Tile.of(50.2, 160.3) in PeakData.tilesOf(listOf(Mountain("osm:1", "外", 50.2, 160.3, null)), sampleCoverage))
        // 日本の外の陸地でも、山のあるタイルは含める。
        assertTrue(Tile.of(35.1, 129.05) in PeakData.tilesOf(listOf(Mountain("osm:1", "外", 35.1, 129.05, null)), sampleCoverage))
    }

    private class FakeSource(var manifestBody: String, var data: ByteArray, var etag: String? = "\"e1\"") : PeakDataSource {
        val sentEtags = mutableListOf<String?>()
        var dataCalls = 0

        override suspend fun fetchManifest(etag: String?): ManifestResponse {
            sentEtags += etag
            return if (etag != null && etag == this.etag) ManifestResponse.NotModified else ManifestResponse.Fetched(manifestBody, this.etag)
        }

        override suspend fun fetchData(url: String): ByteArray {
            dataCalls++
            return data
        }
    }

    @Test
    fun importsIntoCacheAndSkipsWhenUnchanged() = runTest {
        val source = FakeSource(manifest(), gzip)
        val cache = InMemoryMountainCache()
        val updater = PeakDataUpdater(source, cache, clock = { 1_000L })

        val first = updater.update(installed = null)
        assertIs<UpdateResult.Updated>(first)
        assertEquals("v1", first.installed.version)
        assertEquals(2, first.installed.mountainCount)
        assertEquals(setOf("osm:3403990450", "osm:12"), cache.mountains.keys)
        assertEquals(1_000L, cache.tiles[Tile.of(43.5, 142.9)])
        assertNull(source.sentEtags.single(), "初回は ETag を送らない")

        // ETag が同じなら manifest もデータも取り直さない。
        val second = updater.update(first.installed)
        assertIs<UpdateResult.UpToDate>(second)
        assertEquals("\"e1\"", source.sentEtags.last())
        assertEquals(1, source.dataCalls)

        // ETag が変わっても版が同じなら、データは取り直さない。
        source.etag = "\"e2\""
        val third = updater.update(second.installed)
        assertIs<UpdateResult.UpToDate>(third)
        assertEquals("\"e2\"", third.installed.manifestEtag)
        assertEquals(1, source.dataCalls)
    }

    @Test
    fun releaseDateComesFromVersion() {
        fun manifestOf(version: String) = PeakManifest(5, version, "https://example.com/a.gz", "0", 1, 1, "")
        assertEquals("2026/10/07", manifestOf("20261007T071401Z-37585754546-1").releaseDate)
        assertNull(manifestOf("v1").releaseDate)
        assertEquals("2026/10/07", InstalledPeakData("20261007T071401Z-37585754546-1", "", 1, null, 0).releaseDate)
    }

    @Test
    fun autoCheckIsDueOncePerMonth() {
        val day = PeakData.AUTO_CHECK_INTERVAL_MILLIS
        val now = 10 * day
        // まだ確かめたことが無ければ確かめる。
        assertTrue(PeakData.autoCheckDue(null, now))
        // 前回から 30 日たつまでは確かめない。
        assertFalse(PeakData.autoCheckDue(now, now))
        assertFalse(PeakData.autoCheckDue(now - day + 1, now))
        assertTrue(PeakData.autoCheckDue(now - day, now))
        // 端末の時計が戻って前回が未来になったら確かめる。
        assertTrue(PeakData.autoCheckDue(now + 1, now))
    }

    @Test
    fun checkReportsSizeWithoutFetchingData() = runTest {
        val source = FakeSource(manifest(), gzip)
        val cache = InMemoryMountainCache()
        val updater = PeakDataUpdater(source, cache)

        // 確認では manifest だけを取り、データ本体は取らない。キャッシュにも触れない。
        val check = updater.check(installed = null)
        assertIs<PeakDataUpdater.Check.Available>(check)
        assertEquals(gzip.size.toLong(), check.offer.sizeBytes)
        assertEquals("v1", check.offer.manifest.version)
        assertEquals(0, source.dataCalls)
        assertTrue(cache.mountains.isEmpty())

        // 利用者が取得を選んだら、確認した版を取り込む。
        val installed = updater.install(check.offer)
        assertEquals("v1", installed.version)
        assertEquals("\"e1\"", installed.manifestEtag)
        assertEquals(1, source.dataCalls)
        assertEquals(setOf("osm:3403990450", "osm:12"), cache.mountains.keys)

        // 取り込んだあとの確認は、最新として返す。
        assertIs<PeakDataUpdater.Check.UpToDate>(updater.check(installed))
        assertEquals(1, source.dataCalls)
    }

    @Test
    fun newVersionReplacesOldMountains() = runTest {
        val cache = InMemoryMountainCache()
        val source = FakeSource(manifest(), gzip)
        val updater = PeakDataUpdater(source, cache)
        val installed = updater.update(null).installed

        val newData = gzip("""[{"osmId":3403990450,"name":"万三郎岳","latitude":34.8627963,"longitude":139.0018525,"elevationM":1406}]""")
        source.manifestBody = manifest(version = "v2", data = newData)
        source.data = newData
        source.etag = "\"e2\""
        val result = updater.update(installed)

        assertIs<UpdateResult.Updated>(result)
        assertEquals(1406.0, cache.mountains.getValue("osm:3403990450").elevationM)
        assertEquals(setOf("osm:3403990450"), cache.mountains.keys, "新しい版で消えた山はキャッシュからも消す")
    }

    @Test
    fun brokenDataLeavesCacheUntouched() = runTest {
        val cache = InMemoryMountainCache()
        val source = FakeSource(manifest(), gzip.copyOf(gzip.size - 1))
        assertFailsWith<PeakDataException> { PeakDataUpdater(source, cache).update(null) }
        assertTrue(cache.mountains.isEmpty())
        assertTrue(cache.tiles.isEmpty())
    }

    private class InMemoryArchive(var archived: ArchivedPeakData? = null) : PeakDataArchive {
        override suspend fun read() = archived
        override suspend fun write(manifest: ByteArray, data: ByteArray) { archived = ArchivedPeakData(manifest, data) }
        override suspend fun delete() { archived = null }
    }

    private val manifestBytes = manifest().toByteArray()

    /** 取り込んだときの manifest と gz の組。 */
    private fun kept() = InMemoryArchive(ArchivedPeakData(manifestBytes, gzip))

    @Test
    fun keepsImportedManifestAndGzAndRecordsReaderVersion() = runTest {
        val archive = InMemoryArchive()
        val installed = PeakDataUpdater(FakeSource(manifest(), gzip), InMemoryMountainCache(), archive).update(null).installed
        assertTrue(archive.archived!!.data.contentEquals(gzip), "読まない項目も含めて、受け取った gz をそのまま残す")
        assertTrue(archive.archived!!.manifest.contentEquals(manifestBytes), "manifest も組で残す")
        assertEquals(PeakData.READER_VERSION, installed.readerVersion)
        assertEquals(sha256(gzip), installed.dataSha256)
        assertEquals(sha256(manifestBytes), installed.manifestSha256)
    }

    @Test
    fun brokenDataKeepsPreviousGz() = runTest {
        val previous = ArchivedPeakData(byteArrayOf(9), byteArrayOf(1, 2, 3))
        val archive = InMemoryArchive(previous)
        val source = FakeSource(manifest(), gzip.copyOf(gzip.size - 1))
        assertFailsWith<PeakDataException> { PeakDataUpdater(source, InMemoryMountainCache(), archive).update(null) }
        assertEquals(previous, archive.archived)
    }

    /** 古い読み込み処理で manifest と gz を取り込んだときの記録。 */
    private fun oldInstalled(sha256: String? = sha256(gzip), manifestSha256: String? = sha256(manifestBytes)) = InstalledPeakData(
        version = "v1", sourceTimestamp = "", mountainCount = 1, manifestEtag = "\"e1\"", installedAtMillis = 0,
        readerVersion = PeakData.READER_VERSION - 1, dataSha256 = sha256, manifestSha256 = manifestSha256,
    )

    @Test
    fun rebuildsFromKeptGzWithoutNetwork() = runTest {
        val source = FakeSource(manifest(), gzip)
        val cache = InMemoryMountainCache()
        val updater = PeakDataUpdater(source, cache, kept(), clock = { 2_000L })

        val rebuilt = updater.rebuild(oldInstalled())
        assertEquals(oldInstalled().copy(mountainCount = 2, readerVersion = PeakData.READER_VERSION), rebuilt)
        assertEquals(setOf("osm:3403990450", "osm:12"), cache.mountains.keys)
        assertEquals(2_000L, cache.tiles[Tile.of(43.5, 142.9)])
        assertTrue(source.sentEtags.isEmpty() && source.dataCalls == 0, "通信しない")

        // 作り直したあとは、同じ版なら取り直さない。
        assertNull(updater.rebuild(rebuilt))
        assertIs<UpdateResult.UpToDate>(updater.update(rebuilt))
        assertEquals(0, source.dataCalls)
    }

    @Test
    fun refetchesSameVersionWhenKeptGzIsMissing() = runTest {
        // gz か manifest が無い、SHA-256 が合わない、組が食い違う(gz が manifest の SHA-256 と合わない)、
        // 残した manifest がもう読まない版 4(SHA-256 は合う)。
        val other = byteArrayOf(1, 2, 3)
        val v4 = manifestV4().toByteArray()
        for ((archive, installed) in listOf(
            InMemoryArchive() to oldInstalled(),
            kept() to oldInstalled(sha256 = "0".repeat(64)),
            kept() to oldInstalled(sha256 = null),
            kept() to oldInstalled(manifestSha256 = "0".repeat(64)),
            kept() to oldInstalled(manifestSha256 = null),
            InMemoryArchive(ArchivedPeakData(manifestBytes, other)) to oldInstalled(sha256 = sha256(other)),
            InMemoryArchive(ArchivedPeakData(v4, gzip)) to oldInstalled(manifestSha256 = sha256(v4)),
        )) {
            val source = FakeSource(manifest(), gzip)
            val cache = InMemoryMountainCache()
            val updater = PeakDataUpdater(source, cache, archive)
            assertNull(updater.rebuild(installed))
            assertTrue(cache.mountains.isEmpty())
            // 作り直せなかったら、データの版が同じでも ETag を送らずに取り直す。
            val result = updater.update(installed)
            assertIs<UpdateResult.Updated>(result)
            assertNull(source.sentEtags.single())
            assertEquals(1, source.dataCalls)
            assertEquals(PeakData.READER_VERSION, result.installed.readerVersion)
        }
    }

    @Test
    fun fileArchiveReplacesAndDeletesGz() = runTest {
        val dir = kotlin.io.path.createTempDirectory("peak-data").toFile()
        try {
            val archive = FilePeakDataArchive(File(dir, "data"))
            assertNull(archive.read())
            archive.write(byteArrayOf(1), byteArrayOf(1, 2))
            archive.write(manifestBytes, gzip)
            val read = archive.read()!!
            assertTrue(read.manifest.contentEquals(manifestBytes) && read.data.contentEquals(gzip), "前の組は置き換える")
            assertEquals(setOf("manifest.json", "osm-peaks.json.gz"), File(dir, "data").list()!!.toSet(), "一時ファイルを残さない")
            // manifest だけなら gz が無くても読める。
            File(dir, "data/osm-peaks.json.gz").delete()
            assertTrue(archive.readManifest()!!.contentEquals(manifestBytes))
            // 組は片方だけでは読まない。
            assertNull(archive.read())
            File(dir, "data/manifest.json").delete()
            assertNull(archive.readManifest())
            archive.write(manifestBytes, gzip)
            File(dir, "data/manifest.json").delete()
            assertNull(archive.read())
            archive.delete()
            assertNull(archive.read())
            assertTrue(File(dir, "data").list()!!.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private val stableUrl = PeakDataset.OSM_PEAKS.manifestUrlPrefix + "osm-peaks-20261007T071401Z-37585754546-1.json"
    private val devUrl = PeakDataset.OSM_PEAKS.manifestUrlPrefix + "osm-peaks-dev-20261010T022253Z-38016527834-1.json"
    private val gsiUrl = "https://shohei0205.github.io/yamamuki/data/gsi-peaks/manifests/gsi-peaks-dev-20261018T115950Z-39125416076-1.json"

    private fun entry(url: String, sha256: String) = """{"manifestUrl":"$url","manifestSha256":"$sha256"}"""

    private fun channels(stable: String?, dev: String?) =
        listOfNotNull(stable?.let { "\"stable\":$it" }, dev?.let { "\"dev\":$it" }).joinToString(",", "{", "}")

    /** カタログ。osm-peaks のほかに、gsi-peaks の開発版も入れておく。 */
    private fun catalog(
        stable: String? = entry(stableUrl, "a".repeat(64)),
        dev: String? = null,
        schemaVersion: Int = 1,
        gsi: String? = channels(stable = null, dev = entry(gsiUrl, "c".repeat(64))),
    ) = listOfNotNull("\"osm-peaks\":${channels(stable, dev)}", gsi?.let { "\"gsi-peaks\":$it" })
        .joinToString(",", "{\"schemaVersion\":$schemaVersion,\"datasets\":{", "}}")

    @Test
    fun catalogPicksStableOrDevOfOsmPeaks() {
        val withDev = catalog(dev = entry(devUrl, "b".repeat(64)))
        assertEquals(PeakDataPointer(stableUrl, "a".repeat(64)), PeakData.parseCatalog(withDev, useDev = false))
        assertEquals(PeakDataPointer(devUrl, "b".repeat(64)), PeakData.parseCatalog(withDev, useDev = true))
        // dev が無ければ、開発用のビルドも stable を読む。gsi-peaks の dev があっても読まない。
        assertEquals(PeakDataPointer(stableUrl, "a".repeat(64)), PeakData.parseCatalog(catalog(), useDev = true))
        // 知らない種類のデータがあっても、osm-peaks だけを読む。
        val other = catalog(gsi = """{"stable":{"manifestUrl":"x"},"beta":1}""")
        assertEquals(PeakDataPointer(stableUrl, "a".repeat(64)), PeakData.parseCatalog(other, useDev = false))
    }

    @Test
    fun catalogRejectsUnexpectedContent() {
        val bad = listOf(
            catalog(schemaVersion = 2),
            catalog(stable = null),
            catalog(stable = null, dev = entry(devUrl, "b".repeat(64))),
            catalog(stable = entry("https://shohei0205.github.io/yamamuki-data/peaks/manifest.json", "a".repeat(64))),
            // gsi-peaks の置き場所の manifest を osm-peaks として読まない。
            catalog(stable = entry(gsiUrl, "a".repeat(64))),
            catalog(stable = entry(PeakDataset.OSM_PEAKS.manifestUrlPrefix + "sub/x.json", "a".repeat(64))),
            catalog(stable = entry(PeakDataset.OSM_PEAKS.manifestUrlPrefix + "x.txt", "a".repeat(64))),
            catalog(stable = entry(stableUrl, "A".repeat(64))),
            catalog(stable = entry(stableUrl, "a".repeat(63))),
            """{"schemaVersion":1,"datasets":{"gsi-peaks":${channels(entry(gsiUrl, "a".repeat(64)), null)}}}""",
            """{"schemaVersion":1,"stable":${entry(stableUrl, "a".repeat(64))}}""",
            "[]",
            "{",
        )
        for (body in bad) {
            assertFailsWith<PeakDataException>(body) { PeakData.parseCatalog(body, useDev = false) }
        }
        // 開発用のビルドは、dev が壊れていても stable に切り替えない。
        assertFailsWith<PeakDataException> { PeakData.parseCatalog(catalog(dev = entry(devUrl, "x")), useDev = true) }
        // 読めない版のカタログでは、アプリの更新を促す。
        val e = assertFailsWith<PeakDataException> { PeakData.parseCatalog(catalog(schemaVersion = 2), useDev = false) }
        assertTrue(e.message!!.contains("アプリを更新"))
    }

    @Test
    fun rejectsManifestOfOtherDataset() {
        // 版 5 以降は、データ本体のファイル名が osm-peaks.json.gz でなければ読まない(gsi-peaks などを取り違えないため)。
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6().replace("osm-peaks.json.gz\",", "gsi-peaks.json.gz\",")) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifest().replace("\"fileName\":\"osm-peaks.json.gz\",", "")) }
    }

    @Test
    fun catalogSourceFollowsCatalogAndSkipsSameManifest() = runTest {
        val manifest = manifest()
        val requests = mutableListOf<String>()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                PeakData.CATALOG_URL -> respond(catalog(stable = entry(stableUrl, sha256(manifest.toByteArray()))))
                stableUrl -> respond(manifest)
                else -> respond(gzip)
            }
        }
        val source = PeakData.source(PeakDataChannel.STABLE, PeakDataset.OSM_PEAKS, HttpClient(engine), userAgent = "test")

        val fetched = source.fetchManifest(null)
        assertIs<ManifestResponse.Fetched>(fetched)
        assertEquals(manifest, fetched.body)
        assertEquals(sha256(manifest.toByteArray()), fetched.etag)
        // 指す manifest が前回と同じなら、manifest は取り直さない。0.7.0 の current.json で取り込んだ端末も、
        // 同じ manifest の SHA-256 を覚えているので取り直さない。
        assertIs<ManifestResponse.NotModified>(source.fetchManifest(fetched.etag))
        assertEquals(listOf(PeakData.CATALOG_URL, stableUrl, PeakData.CATALOG_URL), requests)
    }

    @Test
    fun catalogSourceRejectsManifestWithWrongSha256() = runTest {
        val engine = MockEngine { request ->
            when (request.url.toString()) {
                PeakData.CATALOG_URL -> respond(catalog(stable = entry(stableUrl, "a".repeat(64))))
                else -> respond(manifest())
            }
        }
        val source = CatalogPeakDataSource(HttpClient(engine), useDev = false)
        assertFailsWith<PeakDataException> { source.fetchManifest(null) }
    }

    @Test
    fun catalogSourceReportsHttpError() = runTest {
        val source = CatalogPeakDataSource(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), useDev = true)
        assertFailsWith<PeakDataException> { source.fetchManifest(null) }
    }

    // 国土地理院の山頂データ(gsi-peaks)の地点データ版 6。ID は gsi-vector: などの文字列で、OSM のノード番号は無い。
    private val gsiPoints = """
        {"schemaFormat":"yamamuki-points","schemaVersion":6,"metadata":{"pointCount":4},
         "points":[
          {"id":"gsi-mountain-list:1","type":"peak","name":"富士山","nameReading":"ふじさん","latitude":35.3606,"longitude":138.7274,
           "elevationM":3776,"tags":["日本百名山","日本の主な山岳標高"]},
          {"id":"gsi-vector:abc","type":"peak","name":"名の無い標高点の山","latitude":35.1,"longitude":138.1,"elevationM":100},
          {"id":" ","type":"peak","name":"ID の無い山","latitude":35.2,"longitude":138.2},
          {"id":"gsi-vector:abc","type":"peak","name":"同じ ID","latitude":35.3,"longitude":138.3}]}
    """.trimIndent()

    @Test
    fun parsesGsiPeaks() {
        // ID をそのまま使う。ID の無い地点は飛ばし、同じ ID は最初の地点だけを読む。
        assertEquals(
            listOf(
                Mountain(
                    "gsi-mountain-list:1", "富士山", 35.3606, 138.7274, 3776.0,
                    nameReading = "ふじさん", tags = listOf("日本百名山", "日本の主な山岳標高"),
                ),
                Mountain("gsi-vector:abc", "名の無い標高点の山", 35.1, 138.1, 100.0),
            ),
            PeakData.parseMountains(gzip(gsiPoints), PeakDataset.GSI_PEAKS),
        )
        // osm-peaks として読むと、OSM のノード番号の無い地点は飛ばす(gsi-peaks を取り違えても山が混ざらない)。
        assertEquals(emptyList<Mountain>(), PeakData.parseMountains(gzip(gsiPoints)))
    }

    @Test
    fun parsesGsiManifest() {
        val body = manifestV6(fileName = "gsi-peaks.json.gz", experimental = true)
        val m = PeakData.parseManifest(body, PeakDataset.GSI_PEAKS)
        assertEquals(2, m.mountainCount)
        assertTrue(m.experimental, "試験版の印(experimental)を読む")
        assertFalse(PeakData.parseManifest(manifestV6()).experimental, "experimental が無ければ試験版ではない")
        // 種類とファイル名が食い違う manifest は読まない。
        assertFailsWith<PeakDataException> { PeakData.parseManifest(body) }
        assertFailsWith<PeakDataException> { PeakData.parseManifest(manifestV6(), PeakDataset.GSI_PEAKS) }
        // 版 5 は osm-peaks しか無かったので、ほかの種類では読まない。
        assertFailsWith<PeakDataException> {
            PeakData.parseManifest(manifest().replace("osm-peaks.json.gz\",", "gsi-peaks.json.gz\","), PeakDataset.GSI_PEAKS)
        }
    }

    @Test
    fun installsGsiPeaks() = runTest {
        val data = gzip(gsiPoints)
        val cache = InMemoryMountainCache()
        val source = FakeSource(manifestV6(data = data, fileName = "gsi-peaks.json.gz", experimental = true), data)
        val installed = PeakDataUpdater(source, cache, dataset = PeakDataset.GSI_PEAKS).update(null).installed
        assertEquals(2, installed.mountainCount)
        assertTrue(installed.experimental)
        assertEquals(setOf("gsi-mountain-list:1", "gsi-vector:abc"), cache.mountains.keys)
    }

    @Test
    fun catalogPicksGsiPeaks() {
        val gsiStable = PeakDataset.GSI_PEAKS.manifestUrlPrefix + "gsi-peaks-20261020T014704Z-39355286679-1.json"
        val body = catalog(gsi = channels(stable = entry(gsiStable, "d".repeat(64)), dev = entry(gsiUrl, "c".repeat(64))))
        assertEquals(PeakDataPointer(gsiStable, "d".repeat(64)), PeakData.parseCatalog(body, useDev = false, PeakDataset.GSI_PEAKS))
        assertEquals(PeakDataPointer(gsiUrl, "c".repeat(64)), PeakData.parseCatalog(body, useDev = true, PeakDataset.GSI_PEAKS))
        // 配布用のビルドは stable しか読まないので、dev しか無い種類は読めない。
        assertFailsWith<PeakDataException> { PeakData.parseCatalog(catalog(), useDev = false, PeakDataset.GSI_PEAKS) }
        assertEquals(PeakDataPointer(gsiUrl, "c".repeat(64)), PeakData.parseCatalog(catalog(), useDev = true, PeakDataset.GSI_PEAKS))
        // osm-peaks の置き場所の manifest を gsi-peaks として読まない。
        assertFailsWith<PeakDataException> {
            PeakData.parseCatalog(catalog(gsi = channels(stable = entry(stableUrl, "d".repeat(64)), dev = null)), false, PeakDataset.GSI_PEAKS)
        }
    }

    @Test
    fun devChannelReadsCatalogDevForEveryDataset() = runTest {
        // 開発版のビルドは、どの種類もカタログの dev を読む(yamamuki-data の Pages を直接読まない)。
        val osm = manifestV6()
        val gsi = manifestV6(fileName = "gsi-peaks.json.gz")
        val requests = mutableListOf<String>()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                PeakData.CATALOG_URL -> respond(
                    catalog(
                        stable = null,
                        dev = entry(devUrl, sha256(osm.toByteArray())),
                        gsi = channels(stable = null, dev = entry(gsiUrl, sha256(gsi.toByteArray()))),
                    ),
                )
                devUrl -> respond(osm)
                gsiUrl -> respond(gsi)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        for ((dataset, url) in listOf(PeakDataset.OSM_PEAKS to devUrl, PeakDataset.GSI_PEAKS to gsiUrl)) {
            requests.clear()
            val source = PeakData.source(PeakDataChannel.DEV, dataset, HttpClient(engine), userAgent = "test")
            assertIs<ManifestResponse.Fetched>(source.fetchManifest(null))
            assertEquals(listOf(PeakData.CATALOG_URL, url), requests)
        }
    }

    @Test
    fun catalogCacheSharesCatalogBetweenDatasets() = runTest {
        // 種類ごとの取得元で同じカタログを使い回し、選択画面を開くたびに種類の数だけ取り直さない。
        val osm = manifest()
        val gsi = manifestV6(fileName = "gsi-peaks.json.gz")
        val gsiStable = PeakDataset.GSI_PEAKS.manifestUrlPrefix + "gsi-peaks-20261020T014704Z-39355286679-1.json"
        val requests = mutableListOf<String>()
        var failCatalog = true
        val engine = MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                PeakData.CATALOG_URL ->
                    if (failCatalog) {
                        respond("", HttpStatusCode.InternalServerError)
                    } else {
                        respond(
                            catalog(
                                stable = entry(stableUrl, sha256(osm.toByteArray())),
                                gsi = channels(stable = entry(gsiStable, sha256(gsi.toByteArray())), dev = null),
                            ),
                        )
                    }
                stableUrl -> respond(osm)
                gsiStable -> respond(gsi)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        var now = 0L
        val cache = PeakCatalogCache(maxAgeMillis = 1_000, clock = { now })
        val client = HttpClient(engine)
        val osmSource = PeakData.source(PeakDataChannel.STABLE, PeakDataset.OSM_PEAKS, client, "test", cache)
        val gsiSource = PeakData.source(PeakDataChannel.STABLE, PeakDataset.GSI_PEAKS, client, "test", cache)
        // 失敗した取得は覚えず、次は取り直す。
        assertFailsWith<PeakDataException> { osmSource.fetchManifest(null) }
        failCatalog = false
        assertIs<ManifestResponse.Fetched>(osmSource.fetchManifest(null))
        assertIs<ManifestResponse.Fetched>(gsiSource.fetchManifest(null))
        assertEquals(listOf(PeakData.CATALOG_URL, PeakData.CATALOG_URL, stableUrl, gsiStable), requests)
        // 覚えておく時間を過ぎたら取り直す。
        now = 1_000
        requests.clear()
        assertIs<ManifestResponse.Fetched>(gsiSource.fetchManifest(null))
        assertEquals(listOf(PeakData.CATALOG_URL, gsiStable), requests)
    }

    @Test
    fun simpleJsonReadsEscapesAndNumbers() {
        assertEquals(
            mapOf("a" to listOf(1L, -2.5, 3e2, true, false, null), "s" to "改行\n\"引用\"é/"),
            SimpleJson.parse("""{"a":[1,-2.5,3e2,true,false,null],"s":"改行\n\"引用\"é\/"}"""),
        )
        assertFailsWith<IllegalArgumentException> { SimpleJson.parse("[1,2") }
        assertFailsWith<IllegalArgumentException> { SimpleJson.parse("[1] x") }
    }
}

/** 確認の結果と、取り込んだかどうか。テストで [update] の結果を見分けるのに使う。 */
private sealed interface UpdateResult {
    val installed: InstalledPeakData

    data class UpToDate(override val installed: InstalledPeakData) : UpdateResult

    data class Updated(override val installed: InstalledPeakData) : UpdateResult
}

/** 確認して、取り込める版があれば続けて取り込む(アプリでは、利用者に大きさを見せて確かめてから取り込む)。 */
private suspend fun PeakDataUpdater.update(installed: InstalledPeakData?): UpdateResult =
    when (val check = check(installed)) {
        is PeakDataUpdater.Check.UpToDate -> UpdateResult.UpToDate(check.installed)
        is PeakDataUpdater.Check.Available -> UpdateResult.Updated(install(check.offer))
    }
