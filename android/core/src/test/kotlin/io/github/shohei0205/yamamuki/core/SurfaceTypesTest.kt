// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 地表データのタイプ(カタログの surfaceTypes)の読み込みと、タイプの更新の判定。iOS の SurfaceTypesTests と同じ確認。 */
class SurfaceTypesTest {
    private val z9 = SurfaceDataset.ESA_WORLDCOVER_Z9
    private val z10 = SurfaceDataset.ESA_WORLDCOVER_Z10

    private fun catalog(types: String?) =
        """{"schemaVersion":1,"datasets":{"osm-peaks":{"stable":{"manifestUrl":"x","manifestSha256":"y"}}}""" +
            (types?.let { ""","surfaceTypes":$it""" } ?: "") + "}"

    @Test
    fun typesAreParsedFromStableOrDev() {
        val body = catalog(
            """{"low":{"stable":{"surface":"esa-worldcover-z9"},"dev":{"surface":"esa-worldcover-z11","terrain":"gsi-terrain-z9"}},
               "standard":{"stable":{"surface":"esa-worldcover-z10"}}}""",
        )
        assertEquals(mapOf(SurfaceType.LOW to z9, SurfaceType.STANDARD to z10), SurfaceTypes.parse(body, useDev = false))
        // 開発用のアプリは dev を読み、無ければ stable を読む。
        assertEquals(
            mapOf(SurfaceType.LOW to SurfaceDataset.ESA_WORLDCOVER_Z11, SurfaceType.STANDARD to z10),
            SurfaceTypes.parse(body, useDev = true),
        )
    }

    @Test
    fun terrainRoleIsParsedFromTheSameChannel() {
        val body = catalog(
            """{"low":{"stable":{"surface":"esa-worldcover-z9"},"dev":{"surface":"esa-worldcover-z9","terrain":"gsi-terrain-z9"}},
               "standard":{"stable":{"surface":"esa-worldcover-z10"},"dev":{"surface":"esa-worldcover-z10","terrain":"gsi-terrain-v2-z10"}}}""",
        )
        // 配布用のアプリが読む stable には地形が無い。
        assertEquals(emptyMap(), SurfaceTypes.parse(body, useDev = false, role = SurfaceTypes.ROLE_TERRAIN))
        val terrain = SurfaceTypes.parse(body, useDev = true, role = SurfaceTypes.ROLE_TERRAIN)
        assertSame(SurfaceDataset.GSI_TERRAIN_Z9, terrain[SurfaceType.LOW])
        // 名前を知らない種類は、役割から地形として扱う。
        val unknown = terrain.getValue(SurfaceType.STANDARD)
        assertEquals("gsi-terrain-v2-z10", unknown.id)
        assertEquals(SurfaceKind.TERRAIN, unknown.kind)
        assertFalse(unknown.known)
        // 地表の役割は今までどおり。
        assertEquals(mapOf(SurfaceType.LOW to z9, SurfaceType.STANDARD to z10), SurfaceTypes.parse(body, useDev = true))
    }

    @Test
    fun rolePointingToTheWrongKindIsSkipped() {
        val body = catalog(
            """{"low":{"stable":{"surface":"gsi-terrain-z9","terrain":"esa-worldcover-z9"}}}""",
        )
        assertEquals(emptyMap(), SurfaceTypes.parse(body, useDev = false))
        assertEquals(emptyMap(), SurfaceTypes.parse(body, useDev = false, role = SurfaceTypes.ROLE_TERRAIN))
        assertEquals(emptyMap(), SurfaceTypes.parse(body, useDev = false, role = "photo"))
    }

    @Test
    fun typesMayPointToDatasetsThisAppDoesNotKnow() {
        val types = SurfaceTypes.parse(catalog("""{"low":{"stable":{"surface":"esa-worldcover-v2-z9"}}}"""), useDev = false)
        val dataset = types.getValue(SurfaceType.LOW)
        assertEquals("esa-worldcover-v2-z9", dataset.id)
        assertFalse(dataset.known)
    }

    @Test
    fun unknownOrBrokenEntriesAreSkipped() {
        // 1.0.0 のカタログには surfaceTypes が無い。
        assertEquals(emptyMap(), SurfaceTypes.parse(catalog(null), useDev = false))
        val body = catalog(
            """{"high":{"stable":{"surface":"esa-worldcover-z12"}},
               "low":{"stable":{"terrain":"gsi-terrain-z9"}},
               "standard":{"stable":{"surface":"../esa"}}}""",
        )
        assertEquals(emptyMap(), SurfaceTypes.parse(body, useDev = false))
        assertEquals(emptyMap(), SurfaceTypes.parse(catalog("[]"), useDev = false))
        // カタログそのものが読めない、形式の版が違うときは知らせる。
        assertFailsWith<SurfaceDataException> { SurfaceTypes.parse("こわれた", useDev = false) }
        assertFailsWith<SurfaceDataException> { SurfaceTypes.parse("""{"schemaVersion":2,"datasets":{}}""", useDev = false) }
    }

    @Test
    fun legacyTypesAreTheDatasetsOfVersion100() {
        assertEquals(mapOf(SurfaceType.LOW to z9, SurfaceType.STANDARD to z10), SurfaceTypes.LEGACY)
        assertSame(SurfaceType.STANDARD, SurfaceType.of("standard"))
        assertNull(SurfaceType.of("high"))
    }

    // region 更新の判定

    private fun installed(version: String) =
        InstalledSurfaceData(version, 100, "esa-worldcover-japan", "etag-$version", 0, "sha-$version")

    private fun manifest(dataset: SurfaceDataset, version: String) = SurfaceManifest(
        version, "https://example.com/${dataset.fileName}", "0".repeat(64), 100, "esa-worldcover-japan",
    )

    private fun offer(dataset: SurfaceDataset, version: String) =
        SurfaceDataUpdater.Check.Available(SurfaceDataOffer(manifest(dataset, version), "{}", "etag"))

    private suspend fun check(
        target: SurfaceDataset?,
        current: SurfaceDataset?,
        installed: Map<SurfaceDataset, InstalledSurfaceData>,
        result: (SurfaceDataset) -> SurfaceDataUpdater.Check,
    ): SurfaceTypeCheck {
        val checked = mutableListOf<SurfaceDataset>()
        return SurfaceTypes.check(target, current, { installed[it] }) { d, i ->
            assertEquals(installed[d], i)
            checked += d
            result(d)
        }.also { if (target == null) assertTrue(checked.isEmpty()) }
    }

    @Test
    fun sameDatasetWithNewVersionIsAnUpdate() = runTest {
        val old = installed("1")
        val c = check(z9, z9, mapOf(z9 to old)) { offer(it, "2") }
        assertTrue(c.updateFound)
        assertFalse(c.switchable)
        assertEquals(old, c.installed)
        assertEquals("2", c.offer?.manifest?.version)
    }

    @Test
    fun sameDatasetUpToDateIsNotAnUpdate() = runTest {
        val old = installed("1")
        val c = check(z9, z9, mapOf(z9 to old)) { SurfaceDataUpdater.Check.UpToDate(old.copy(manifestEtag = "new")) }
        assertFalse(c.updateFound)
        assertFalse(c.switchable)
        assertEquals("new", c.targetInstalled?.manifestEtag)
    }

    @Test
    fun anotherDatasetIsAnUpdateThatNeedsADownload() = runTest {
        val c = check(z10, z9, mapOf(z9 to installed("1"))) { offer(it, "1") }
        assertTrue(c.updateFound)
        assertEquals(z10, c.target)
        assertEquals(z10.fileName, c.offer?.manifest?.downloadUrl?.substringAfterLast('/'))
    }

    @Test
    fun anotherDatasetAlreadyInstalledIsSwitchedWithoutDownload() = runTest {
        val newer = installed("2")
        val c = check(z10, z9, mapOf(z9 to installed("1"), z10 to newer)) { SurfaceDataUpdater.Check.UpToDate(newer) }
        assertFalse(c.updateFound)
        assertTrue(c.switchable)
        // 1.0.0 から上げたあとなど、タイプの記録が無くても、指す先を取得済みならそのまま使う。
        assertTrue(check(z10, null, mapOf(z10 to newer)) { SurfaceDataUpdater.Check.UpToDate(newer) }.switchable)
    }

    @Test
    fun typeNotYetInstalledOffersTheDownload() = runTest {
        val c = check(z9, null, emptyMap()) { offer(it, "1") }
        assertFalse(c.updateFound)
        assertNull(c.installed)
        assertEquals("1", c.offer?.manifest?.version)
    }

    @Test
    fun typeMissingFromCatalogKeepsTheInstalledData() = runTest {
        val old = installed("1")
        for (c in listOf(
            check(null, z9, mapOf(z9 to old)) { error("確かめない") },
            check(z10, z9, mapOf(z9 to old)) { SurfaceDataUpdater.Check.Unavailable },
        )) {
            assertNull(c.target)
            assertEquals(old, c.installed)
            assertFalse(c.updateFound)
            assertFalse(c.switchable)
        }
    }

    @Test
    fun unusedDatasetsAreTheOnesNoTypeUses() {
        assertEquals(listOf(z9), SurfaceTypes.unused(listOf(z9, z10, z9), inUse = listOf(z10)))
        assertEquals(emptyList(), SurfaceTypes.unused(listOf(z9), inUse = listOf(z9, z10)))
    }

    // endregion

    // region 地表と地形の 1 組

    private val v1 = "20261001T000000Z-1-1"
    private val v2 = "20261204T232102Z-2-1"

    private fun download(dataset: SurfaceDataset, version: String, size: Long, terrain: Boolean = false) =
        SurfaceDownload(dataset, SurfaceDataOffer(manifest(dataset, version).copy(sizeBytes = size, experimental = terrain), "{}", "etag"), terrain)

    @Test
    fun setSummaryHasTheTotalSizeAndTheNewerReleaseDate() {
        val surface = download(z10, v1, 42)
        val terrain = download(SurfaceDataset.GSI_TERRAIN_Z10, v2, 20, terrain = true)
        val expected = SurfaceSetSummary(62, "2026/12/04", experimental = true)
        assertEquals(expected, SurfaceSetSummary.ofDownloads(listOf(surface, terrain)))
        assertEquals(expected, SurfaceSetSummary.ofDownloads(listOf(terrain, surface)))
        assertEquals(
            SurfaceSetSummary(200, "2026/12/04", experimental = false),
            SurfaceSetSummary.ofInstalled(listOf(installed(v2), installed(v1))),
        )
        // 日付を読めない版が混ざっても、読めた方の日付を出す。
        assertEquals("2026/10/01", SurfaceSetSummary.ofInstalled(listOf(installed("x"), installed(v1)))?.releaseDate)
        assertNull(SurfaceSetSummary.ofInstalled(listOf(installed("x")))?.releaseDate)
        assertNull(SurfaceSetSummary.ofInstalled(emptyList()))
        assertNull(SurfaceSetSummary.ofDownloads(emptyList()))
    }

    @Test
    fun downloadsAreTheMissingPartsOfTheSet() {
        val surface = download(z10, v1, 42)
        val terrain = download(SurfaceDataset.GSI_TERRAIN_Z10, v2, 20, terrain = true)
        assertEquals(listOf(surface, terrain), SurfaceTypes.downloads(surfaceInstalled = false, surface, terrain))
        assertEquals(listOf(surface, terrain), SurfaceTypes.downloads(surfaceInstalled = true, surface, terrain))
        // どちらか片方だけが新しければ、その片方だけを取る。
        assertEquals(listOf(terrain), SurfaceTypes.downloads(surfaceInstalled = true, null, terrain))
        assertEquals(listOf(surface), SurfaceTypes.downloads(surfaceInstalled = true, surface, null))
        assertEquals(emptyList(), SurfaceTypes.downloads(surfaceInstalled = true, null, null))
        // 地表が無いのに、地形だけを取らない。
        assertEquals(emptyList(), SurfaceTypes.downloads(surfaceInstalled = false, null, terrain))
    }

    @Test
    fun overallProgressIsWeightedBySize() {
        val sizes = listOf(300L, 100L)
        assertEquals(0f, SurfaceTypes.overallProgress(sizes, 0, 0f))
        assertEquals(0.375f, SurfaceTypes.overallProgress(sizes, 0, 0.5f))
        assertEquals(0.75f, SurfaceTypes.overallProgress(sizes, 0, 1f))
        assertEquals(0.75f, SurfaceTypes.overallProgress(sizes, 1, 0f))
        assertEquals(1f, SurfaceTypes.overallProgress(sizes, 1, 1f))
        assertEquals(0f, SurfaceTypes.overallProgress(listOf(0L), 0, 1f))
    }

    // endregion

    @Test
    fun sourceReadsTheCatalogOnce() = runTest {
        var requests = 0
        val body = catalog("""{"low":{"stable":{"surface":"esa-worldcover-z9"}},"standard":{"stable":{"surface":"esa-worldcover-z10"}}}""")
        val client = HttpClient(MockEngine { request ->
            requests++
            assertEquals(PeakData.CATALOG_URL, request.url.toString())
            respond(body, HttpStatusCode.OK)
        })
        val cache = PeakCatalogCache()
        val source = CatalogSurfaceTypesSource(client, useDev = false, catalogCache = cache)
        assertEquals(z9, source.fetch()[SurfaceType.LOW])
        assertEquals(z10, source.fetch()[SurfaceType.STANDARD])
        assertEquals(emptyMap(), source.fetch(SurfaceTypes.ROLE_TERRAIN))
        assertEquals(1, requests)
        val failing = CatalogSurfaceTypesSource(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), useDev = false)
        assertFailsWith<SurfaceDataException> { failing.fetch() }
    }
}
