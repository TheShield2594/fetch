package com.fetch.desktop.collections

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.create
import com.fetch.desktop.tmdb.TmdbClient
import com.fetch.desktop.website.WebsitePush
import com.fetch.tv.data.collections.TmdbCollectionSources
import com.fetch.tv.domain.model.AddonCatalogCollectionSource
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.CollectionFolder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.file.Files
import com.fetch.tv.data.collections.CollectionsCodec

class CollectionsSyncTest {

    /** A remote holding one profile's collections in memory, recording each push. */
    private class FakeRemote(var stored: JsonArray?) : CollectionsRemote {
        val pushes = mutableListOf<JsonArray>()
        var pulls = 0
        override suspend fun pull(): JsonArray? = stored.also { pulls++ }
        override suspend fun push(collections: JsonArray): WebsitePush? {
            pushes += collections
            stored = collections
            return WebsitePush.SENT
        }
    }

    private val mine = listOf(
        Collection("c1", "Mine", folders = listOf(CollectionFolder("f1", "Folder", sources = listOf(AddonCatalogCollectionSource("a", "movie", "top")))))
    )
    private val theirs = listOf(
        Collection("c2", "From the TV", pinToTop = true, folders = listOf(CollectionFolder("f2", "TV folder")))
    )

    @Test
    fun `merge follows the TV - the remote wins, but never wipes local ones`() {
        CollectionsSyncMerge.merge(mine, theirs).let {
            assertEquals(theirs, it.local)
            assertTrue(it.changed)
            assertFalse(it.push)
        }
        CollectionsSyncMerge.merge(mine, emptyList()).let {
            assertEquals(mine, it.local)
            assertFalse(it.changed)
            assertTrue(it.push)
        }
        CollectionsSyncMerge.merge(mine, null).let { assertTrue(it.push); assertFalse(it.changed) }
        CollectionsSyncMerge.merge(mine, mine).let { assertFalse(it.push); assertFalse(it.changed) }
        CollectionsSyncMerge.merge(emptyList(), null).let { assertFalse(it.push); assertFalse(it.changed) }
    }

    private fun state(dir: java.io.File, scope: kotlinx.coroutines.CoroutineScope, remote: CollectionsRemote? = null) = CollectionsState(
        scope,
        CollectionsStore.inProfile(dir),
        CollectionSourceResolver(
            addons = { emptyList() },
            addonClient = AddonClient.create(OkHttpClient()),
            tmdb = TmdbCollectionSources(TmdbClient(OkHttpClient(), apiKey = { null })),
            tmdbLanguage = { "en" },
            trakt = { _, _, _, _, _, _ -> null },
            localLists = { emptyList() }
        ),
        addons = { emptyList() },
        pushDelayMs = 0,
        website = { remote }
    )

    @Test
    fun `syncing a profile applies the remote's collections and saves them`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = FakeRemote(CollectionsCodec.encodeElement(theirs) as JsonArray)
            val collections = state(dir, this)
            collections.sync(remote)
            assertEquals(theirs, collections.collections)
            assertEquals(theirs, CollectionsStore.inProfile(dir).load())
            assertEquals(theirs, collections.pinned)
            assertEquals(1, remote.pulls)
            assertTrue(remote.pushes.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `syncing pushes ours when the remote has none, and an edit pushes too`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = FakeRemote(null)
            val collections = state(dir, this, remote)
            collections.sync(remote)
            assertEquals(mine, collections.collections)
            assertEquals(mine, CollectionsCodec.parse(remote.pushes.last()))

            collections.setPinned("c1", true)
            kotlinx.coroutines.yield()
            kotlinx.coroutines.delay(50)
            assertTrue(CollectionsCodec.parse(remote.pushes.last()).single().pinToTop)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A remote that keeps a pending mark the way the Fetch website's does, and can be down. */
    private class PendingRemote(var stored: JsonArray?) : CollectionsRemote {
        val pushes = mutableListOf<JsonArray>()
        var down = false
        var agreed = 0
        var onPull: (() -> Unit)? = null
        private var revision = 0L
        private var pending: Long? = null
        override suspend fun pull(): JsonArray? = if (down) error("down") else stored.also { onPull?.invoke() }
        override suspend fun agree() {
            agreed++
        }
        var base: JsonArray? = null
        override suspend fun agreed(): JsonArray? = base
        var hasProfile = true
        override suspend fun push(collections: JsonArray): WebsitePush? {
            if (down) error("down")
            if (!hasProfile) return null
            pushes += collections
            stored = collections
            return WebsitePush.SENT
        }
        override val tracksPending: Boolean get() = true
        override fun markPending(): Long = (++revision).also { pending = it }
        override fun pendingRevision(): Long? = pending
        override fun clearPending(revision: Long) {
            if (pending == revision) pending = null
        }
    }

    @Test
    fun `an edit the website didn't take isn't undone by the next pull, and goes up first`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(CollectionsCodec.encodeElement(mine) as JsonArray)
            val collections = state(dir, this, remote)
            remote.down = true
            collections.setPinned("c1", true)
            kotlinx.coroutines.yield()
            kotlinx.coroutines.delay(50)
            assertTrue(remote.pushes.isEmpty())
            assertNotNull(remote.pendingRevision())

            // Still down: the sync fails, and the older copy isn't applied over the edit.
            assertTrue(runCatching { collections.sync(remote) }.isFailure)
            assertTrue(collections.collections.single().pinToTop)

            remote.down = false
            collections.sync(remote)
            assertTrue(CollectionsCodec.parse(remote.pushes.single()).single().pinToTop)
            assertTrue(collections.collections.single().pinToTop)
            assertNull(remote.pendingRevision())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an edit a sync already sent isn't sent again by the delayed push`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(CollectionsCodec.encodeElement(mine) as JsonArray)
            val collections = state(dir, this, remote)
            collections.setPinned("c1", true)
            collections.sync(remote)
            kotlinx.coroutines.yield()
            kotlinx.coroutines.delay(50)
            assertTrue(CollectionsCodec.parse(remote.pushes.single()).single().pinToTop)
            assertNull(remote.pendingRevision())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a collections edit for a slot with no website profile stays waiting until it can be written`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(CollectionsCodec.encodeElement(mine) as JsonArray)
            remote.hasProfile = false
            val collections = state(dir, this, remote)
            collections.setPinned("c1", true)
            kotlinx.coroutines.yield()
            kotlinx.coroutines.delay(50)
            assertTrue(remote.pushes.isEmpty())
            assertNotNull(remote.pendingRevision())

            // A sync still completes, and the mark stays while there's nowhere to write it.
            collections.sync(remote)
            assertNotNull(remote.pendingRevision())
            assertTrue(collections.collections.single().pinToTop)

            // Once the website has a profile in the slot, the next sync writes it and clears the mark.
            remote.hasProfile = true
            collections.sync(remote)
            assertTrue(CollectionsCodec.parse(remote.pushes.single()).single().pinToTop)
            assertNull(remote.pendingRevision())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `what a sync read is agreed only once it is applied`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(CollectionsCodec.encodeElement(mine) as JsonArray)
            val collections = state(dir, this, remote)
            collections.sync(remote)
            assertEquals(1, remote.agreed)

            // Changed here while the list was read: it isn't applied, so it isn't agreed either.
            remote.onPull = { remote.markPending() }
            collections.sync(remote)
            assertEquals(1, remote.agreed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `removing every folder on the website removes them here instead of putting them back`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(JsonArray(emptyList()))
            remote.base = CollectionsCodec.encodeElement(mine) as JsonArray
            val collections = state(dir, this, remote)
            collections.sync(remote)
            assertTrue(collections.collections.isEmpty())
            assertTrue(CollectionsStore.inProfile(dir).load().isEmpty())
            assertTrue(remote.pushes.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an empty website this computer never agreed on folders with is given ours`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(JsonArray(emptyList()))
            val collections = state(dir, this, remote)
            collections.sync(remote)
            assertEquals(mine, collections.collections)
            assertEquals(mine, CollectionsCodec.parse(remote.pushes.single()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `folders that can't be read here aren't taken for removed ones`() = runBlocking {
        val dir = Files.createTempDirectory("collections-sync").toFile()
        try {
            CollectionsStore.inProfile(dir).save(mine)
            val remote = PendingRemote(JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("?"))))
            remote.base = CollectionsCodec.encodeElement(mine) as JsonArray
            val collections = state(dir, this, remote)
            collections.sync(remote)
            assertEquals(mine, collections.collections)
        } finally {
            dir.deleteRecursively()
        }
    }
}
