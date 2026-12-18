package com.fetch.desktop.servers

import com.fetch.tv.domain.filterrows.FilterRow
import com.fetch.desktop.FilterRowFilters
import com.fetch.tv.domain.filterrows.FilterRowSource
import com.fetch.tv.domain.filterrows.FilterRowsFile
import com.fetch.desktop.RowSort
import com.fetch.desktop.RowWatched
import com.fetch.desktop.filterRowsFile
import com.fetch.tv.data.mediaserver.client.ServerAccount
import com.fetch.tv.data.mediaserver.client.ServerKind
import com.fetch.tv.data.mediaserver.client.ServerLib
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** The desktop's own files for media servers: the accounts and the filter rows over their libraries. */
class ServersStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val filters = FilterRowFilters(
        genre = "Sci-Fi & Fantasy", yearFrom = 1999, yearTo = 2011, watched = RowWatched.UNWATCHED,
        minRating = 7.0, sort = RowSort.RATING, descending = true
    )

    @Test
    fun `store round-trips with owner-only permissions`() {
        val file = File(tmp.root, "sub/servers.json")
        val store = ServersStore(file)
        assertEquals(emptyList<ServerAccount>(), store.load())
        val accounts = listOf(
            ServerAccount("a", ServerKind.JELLYFIN, "Den", "http://den", "s", "u", "bob", "tok", listOf(ServerLib("1", "Movies", "movie", selected = false))),
            ServerAccount("b", ServerKind.PLEX, "Plexy", "https://p", "m", "42", "bob", "tok2", enabled = false)
        )
        store.save(accounts)
        assertEquals(accounts, ServersStore(file).load())
        assertFalse(File(file.parentFile, "servers.json.tmp").exists())
        runCatching { Files.getPosixFilePermissions(file.toPath()) }.getOrNull()?.let {
            assertEquals(PosixFilePermissions.fromString("rw-------"), it)
        }
        file.writeText("not json")
        assertEquals(emptyList<ServerAccount>(), store.load())
    }

    @Test
    fun `filter rows are saved and read back`() {
        val store = filterRowsFile(Files.createTempDirectory("fr").toFile())
        val rows = listOf(
            FilterRow("a", "Unwatched sci-fi", FilterRowSource.ServerLibrary("acc-1", "lib-m"), filters),
            FilterRow("b", "Horror", FilterRowSource.AddonCatalog("com.linvo.cinemeta", "movie", "top"), FilterRowFilters(genre = "Horror"))
        )
        store.save(FilterRowsFile(rows))
        assertEquals(rows, store.load().rows)
        assertTrue(store.load().rows[1].source is FilterRowSource.AddonCatalog)
        assertNull(FilterRowFilters().genre)
    }
}
