package com.lostf1sh.pixelplayeross.data.musicinfo

import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.offline.InfoKind
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B88: MusicBrainz annotations are notes for MusicBrainz editors, never a description; old saved ones are dropped on read. */
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class B88AnnotationNotDescriptionTest {
    private val dir = Files.createTempDirectory("b88-annotation").toFile()
    @After fun cleanup() { dir.deleteRecursively() }

    private val note = "'''There are a lot of bootleg stuff. Please check [http://musicbrainz.org/artist/a-1?all=1|all albums] before adding a double.'''"
    private val requests = mutableListOf<String>()
    private var wikidataLink = true
    private var wikidataSearchFinds = false
    private var descriptions = true

    private fun json(text: String) = text.toResponseBody("application/json".toMediaType())

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        requests += url.toString()
        val relations = if (wikidataLink) """{"type":"wikidata","url":{"resource":"https://www.wikidata.org/wiki/Q1"}}""" else ""
        val body = when {
            url.host == "musicbrainz.org" && url.encodedPath == "/ws/2/artist" -> json("""{"artists":[{"id":"a-1","name":"Fixture","score":100}]}""")
            url.host == "musicbrainz.org" && url.encodedPath == "/ws/2/release-group" ->
                json("""{"release-groups":[{"id":"g-1","title":"Album","score":100,"artist-credit":[{"artist":{"name":"Fixture"}}]}]}""")
            url.host == "musicbrainz.org" && url.encodedPath.startsWith("/ws/2/artist/") ->
                json("""{"annotation":${JSONObject.quote(note)},"relations":[$relations]}""")
            url.host == "musicbrainz.org" && url.encodedPath.startsWith("/ws/2/release-group/") ->
                json("""{"annotation":{"text":${JSONObject.quote(note)}},"relations":[$relations]}""")
            url.host == "www.wikidata.org" && url.queryParameter("action") == "wbsearchentities" ->
                json(if (wikidataSearchFinds) """{"search":[{"id":"Q1","label":"Fixture","description":"English singer"}]}""" else """{"search":[]}""")
            url.host == "www.wikidata.org" -> json("""{"entities":{"Q1":{"sitelinks":{"enwiki":{"title":"Fixture"}}}}}""")
            url.host == "en.wikipedia.org" ->
                json("""{"type":"standard","title":"Fixture","extract":"A real description.","content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Fixture"}}}""")
            else -> throw IOException("Unexpected request: $url")
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }.build()

    private val http = MusicInfoHttp(client, minIntervalMs = 0, nowMs = { 0L }, sleep = {})
    private val cache = MusicInfoCache(dir, { 0L })
    private fun service() = MusicInfoService(cache, MusicBrainzClient(http), CoverArtArchiveClient(http), WikidataClient(http),
        CommonsClient(http), WikipediaClient(http), { true }, { true }, { descriptions }, { listOf("en") })

    private fun savedNote(kind: AboutKind = AboutKind.ARTIST, name: String = "Fixture", artist: String? = null, language: String = "und") =
        cache.putText(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(kind, name, artist, language), JSONObject()
            .put("text", note).put("title", "Fixture").put("pageUrl", "https://musicbrainz.org/artist/a-1").put("language", language).toString())

    private fun savedWikipedia(language: String = "en", kind: AboutKind = AboutKind.ARTIST, name: String = "Fixture", artist: String? = null) =
        cache.putText(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(kind, name, artist, language), JSONObject()
            .put("text", "Saved from Wikipedia.").put("title", "Fixture").put("pageUrl", "https://en.wikipedia.org/wiki/Fixture").put("language", language).toString())

    @Test fun `an artist annotation with a wikidata relation gives the Wikipedia text`() = runBlocking<Unit> {
        val description = service().fetchAbout(AboutKind.ARTIST, "Fixture")!!
        assertThat(description.text).isEqualTo("A real description.")
        assertThat(description.pageUrl).startsWith("https://en.wikipedia.org/")
        assertThat(description.text).doesNotContain("bootleg")
    }

    @Test fun `an album annotation with a wikidata relation gives the Wikipedia text`() = runBlocking<Unit> {
        val description = service().fetchAbout(AboutKind.ALBUM, "Album", "Fixture")!!
        assertThat(description.text).isEqualTo("A real description.")
        assertThat(description.pageUrl).startsWith("https://en.wikipedia.org/")
    }

    @Test fun `an annotation with no wikidata relation and no Wikidata match gives no description, and nothing is saved`() = runBlocking<Unit> {
        wikidataLink = false
        val service = service()
        assertThat(service.fetchAbout(AboutKind.ARTIST, "Fixture")).isNull()
        assertThat(service.fetchAbout(AboutKind.ALBUM, "Album", "Fixture")).isNull()
        assertThat(cache.savedEntries().filter { it.kind == MusicInfoCache.Kind.ABOUT }).isEmpty()
        assertThat(service.cachedAbout(AboutKind.ARTIST, "Fixture", null)).isNull()
    }

    @Test fun `the discovery path does not turn an annotation into a description either`() = runBlocking<Unit> {
        wikidataLink = false
        fun remote() = MusicInfoDiscoveryRemote(MusicBrainzClient(http), CoverArtArchiveClient(http), WikidataClient(http), CommonsClient(http),
            WikipediaClient(http)) { listOf("en") }
        val remote = remote()
        assertThat(remote.find(InfoKind.BIO, "Fixture", null)).isNull()
        assertThat(remote.find(InfoKind.DESCRIPTION, "Album", "Fixture")).isNull()
        wikidataLink = true
        val found = remote().find(InfoKind.BIO, "Fixture", null)!!   // a new client: the first one remembers the entity it was shown
        assertThat(JSONObject(found.payload).getString("text")).isEqualTo("A real description.")
    }

    @Test fun `MusicBrainz is asked for relations only, never for annotations`() = runBlocking<Unit> {
        service().fetchAbout(AboutKind.ARTIST, "Fixture")
        service().fetchAbout(AboutKind.ALBUM, "Album", "Fixture")
        val entity = requests.map { it.toHttpUrl() }.filter { it.host == "musicbrainz.org" && it.pathSegments.size == 4 }
        assertThat(entity).isNotEmpty()
        assertThat(entity.map { it.queryParameter("inc") }.distinct()).containsExactly("url-rels")
    }

    @Test fun `a saved MusicBrainz description is dropped on read and fetched again from Wikipedia`() = runBlocking<Unit> {
        savedNote()
        val service = service()
        assertThat(service.cachedAbout(AboutKind.ARTIST, "Fixture", null)).isNull()
        assertThat(cache.get(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(AboutKind.ARTIST, "Fixture", null, "und"))).isNull()
        assertThat(requests).isEmpty() // reading never asks the network
        val description = service.fetchAbout(AboutKind.ARTIST, "Fixture")!!
        assertThat(description.text).isEqualTo("A real description.")
        assertThat(service.cachedAbout(AboutKind.ARTIST, "Fixture", null)?.text).isEqualTo("A real description.")
    }

    @Test fun `a saved MusicBrainz description under the old key without a language is dropped too`() = runBlocking<Unit> {
        cache.putText(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(AboutKind.ARTIST, "Fixture", null), JSONObject()
            .put("text", note).put("title", "Fixture").put("pageUrl", "https://musicbrainz.org/artist/a-1").put("language", "und").toString())
        assertThat(service().cachedAbout(AboutKind.ARTIST, "Fixture", null)).isNull()
        assertThat(cache.get(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(AboutKind.ARTIST, "Fixture", null))).isNull()
    }

    @Test fun `with the descriptions switch off a saved MusicBrainz description is dropped and nothing is requested`() = runBlocking<Unit> {
        descriptions = false
        savedNote()
        val service = service()
        assertThat(service.fetchAbout(AboutKind.ARTIST, "Fixture")).isNull()
        assertThat(requests).isEmpty()
        assertThat(cache.savedEntries().filter { it.kind == MusicInfoCache.Kind.ABOUT }).isEmpty()
    }

    @Test fun `a saved Wikipedia description is kept and answers without a request`() = runBlocking<Unit> {
        savedWikipedia()
        val service = service()
        assertThat(service.cachedAbout(AboutKind.ARTIST, "Fixture", null)?.text).isEqualTo("Saved from Wikipedia.")
        assertThat(service.fetchAbout(AboutKind.ARTIST, "Fixture")?.text).isEqualTo("Saved from Wikipedia.")
        assertThat(requests).isEmpty()
    }

    @Test fun `the snapshot of what is saved does not count a MusicBrainz description`() {
        savedNote()
        savedWikipedia(name = "Other")
        val entries = cache.savedEntries()
        val snapshot = SavedMusicInfo(entries, listOf("en"))
        assertThat(snapshot.about(AboutKind.ARTIST, "Fixture", null)).isFalse()
        assertThat(snapshot.about(AboutKind.ARTIST, "Other", null)).isTrue()
        // a snapshot built from raw entries (not through the cache) also refuses it
        val raw = listOf(MusicInfoCache.SavedEntry(MusicInfoCache.savedEntryId(MusicInfoCache.Kind.ABOUT,
            MusicInfoService.aboutKey(AboutKind.ARTIST, "Raw", null, "und")), MusicInfoCache.Kind.ABOUT,
            JSONObject().put("text", note).put("pageUrl", "https://musicbrainz.org/artist/x").put("language", "und").toString()))
        assertThat(SavedMusicInfo(raw, listOf("en")).about(AboutKind.ARTIST, "Raw", null)).isFalse()
    }

    @Test fun `the startup clean-up removes only MusicBrainz descriptions and survives a restart`() {
        savedNote()
        savedNote(AboutKind.ALBUM, "Album", "Fixture")
        savedWikipedia()
        assertThat(cache.dropMusicBrainzDescriptions()).isEqualTo(2)
        assertThat(cache.dropMusicBrainzDescriptions()).isEqualTo(0)
        val restarted = MusicInfoCache(dir, { 0L })
        assertThat(restarted.savedEntries().filter { it.kind == MusicInfoCache.Kind.ABOUT }).hasSize(1)
        assertThat(restarted.get(MusicInfoCache.Kind.ABOUT, MusicInfoService.aboutKey(AboutKind.ARTIST, "Fixture", null, "en"))?.meta)
            .contains("Saved from Wikipedia.")
        assertThat(requests).isEmpty()
    }

    @Test fun `only musicbrainz dot org counts as a MusicBrainz source`() {
        fun meta(url: String) = JSONObject().put("text", "t").put("pageUrl", url).toString()
        assertThat(MusicInfoCache.isMusicBrainzDescription(meta("https://musicbrainz.org/artist/x"))).isTrue()
        assertThat(MusicInfoCache.isMusicBrainzDescription(meta("https://beta.musicbrainz.org/artist/x"))).isTrue()
        assertThat(MusicInfoCache.isMusicBrainzDescription(meta("https://en.wikipedia.org/wiki/Musicbrainz.org"))).isFalse()
        assertThat(MusicInfoCache.isMusicBrainzDescription(meta("https://notmusicbrainz.org/x"))).isFalse()
        assertThat(MusicInfoCache.isMusicBrainzDescription(null)).isFalse()
        assertThat(MusicInfoCache.isMusicBrainzDescription("not json")).isFalse()
    }
}
