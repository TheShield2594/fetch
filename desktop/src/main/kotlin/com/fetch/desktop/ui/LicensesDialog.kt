package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppInfo
import com.fetch.desktop.i18n.tr

/** A library in the package. [text] names its license's text among the bundled ones. */
internal data class LibraryNotice(val name: String, val license: String, val source: String, val text: String)

/** The notices the build wrote (desktop/licenses/libraries.tsv with the packaged versions), and their texts. */
internal object Licenses {
    const val GPL = "gpl-3.0"

    val libraries: List<LibraryNotice> by lazy {
        read("libraries.tsv").lines().filter { it.isNotBlank() }.map { line ->
            val (name, version, license, source, text) = line.split("\t")
            LibraryNotice(listOf(name, version).filter { it.isNotEmpty() }.joinToString(" "), license, source, text)
        }
    }

    /** A bundled text's paragraphs. */
    fun paragraphs(text: String): List<String> =
        read("$text.txt").replace("\r", "").split(Regex("\\n[ \\t]*\\n")).map { it.trim('\n') }.filter { it.isNotBlank() }

    private fun read(file: String): String =
        Licenses::class.java.getResourceAsStream("/licenses/$file")?.use { it.reader().readText() }.orEmpty()
}

/** Settings › About › Licenses & attribution, as on TV: Fetch's own license, TMDB's notice, and every library packaged. */
@Composable
internal fun LicensesDialog(onDismiss: () -> Unit) {
    // The name and the text of the license being read; null shows the list.
    var reading by remember { mutableStateOf<Pair<String, String>?>(null) }
    val current = reading
    AlertDialog(
        onDismissRequest = { if (reading != null) reading = null else onDismiss() },
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(current?.first ?: tr("Licenses & attribution"), color = FetchPalette.TextPrimary) },
        text = {
            if (current == null) NoticeList(onRead = { name, text -> reading = name to text }) else LicenseText(current.second)
        },
        confirmButton = { PrimaryButton("Close", icon = null, onClick = onDismiss) },
        dismissButton = { if (current != null) SecondaryButton("Back", onClick = { reading = null }) }
    )
}

@Composable
private fun NoticeList(onRead: (name: String, text: String) -> Unit) {
    LazyColumn(Modifier.width(720.dp).heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Notice(
                "Fetch",
                "Fetch is free software under the GNU General Public License v3.0. It is a fork of NuvioTV by the Nuvio contributors (github.com/NuvioMedia/NuvioTV), whose work makes up most of this app."
            )
            SettingsRow("GNU General Public License v3.0", AppInfo.REPO_URL, onClick = { onRead("GNU General Public License v3.0", Licenses.GPL) }) { Chevron() }
        }
        item {
            Notice(
                "The Movie Database (TMDB)",
                "Fetch uses the TMDB API for movie and TV metadata, artwork, trailers, cast, production details, collections, and recommendations. This product uses the TMDB API but is not endorsed or certified by TMDB."
            )
        }
        items(Licenses.libraries) { library ->
            SettingsRow(library.name, "${library.license} · ${library.source}", onClick = { onRead(library.name, library.text) }) { Chevron() }
        }
    }
}

/** A notice that has to be read in full, where a [SettingsRow] would cut it at a few lines. */
@Composable
private fun Notice(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(tr(title), color = FetchPalette.TextPrimary, fontSize = 16.sp)
        Text(tr(body), color = FetchPalette.TextSecondary, fontSize = 13.sp)
    }
}

@Composable
private fun LicenseText(text: String) {
    val paragraphs = remember(text) { Licenses.paragraphs(text) }
    LazyColumn(Modifier.width(720.dp).heightIn(max = 480.dp), state = rememberLazyListState(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(paragraphs) { Text(it, color = FetchPalette.TextSecondary, fontSize = 13.sp, modifier = Modifier.fillMaxWidth()) }
    }
}
