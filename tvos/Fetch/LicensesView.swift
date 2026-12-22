import SwiftUI

/// The open-source code built into the app, its licenses, and where its source is. MPVKit's
/// libraries (mpv, FFmpeg and the rest) are LGPL and linked statically, so the LGPL texts (and
/// the GPL, which LGPL 3 builds on) ship in the app, and the source to rebuild it with a
/// changed library is offered here.
struct LicensesView: View {
    private struct Notice: Identifiable {
        let name: String
        let license: String
        let source: String
        var id: String { name }
    }

    private static let fetchSource = "https://github.com/TheShield2594/fetch"

    // Keep in step with tvos/project.yml (packages), tvos/kit (Kotlin libraries) and
    // shared/src/nativeInterop/re2 (RE2).
    private static let notices = [
        Notice(name: "MPVKit 1.1.1", license: "GNU LGPL 3.0 (its LGPL build, as its README states)", source: "https://github.com/mpvkit/MPVKit/tree/1.1.1"),
        Notice(name: "mpv", license: "GNU LGPL 2.1 or later", source: "https://github.com/mpv-player/mpv"),
        Notice(name: "FFmpeg", license: "GNU LGPL 2.1 or later", source: "https://ffmpeg.org/legal.html"),
        Notice(name: "libplacebo", license: "GNU LGPL 2.1 or later", source: "https://code.videolan.org/videolan/libplacebo"),
        Notice(name: "libass", license: "ISC License", source: "https://github.com/libass/libass"),
        Notice(name: "MoltenVK", license: "Apache License 2.0", source: "https://github.com/KhronosGroup/MoltenVK"),
        Notice(name: "Kotlin, kotlinx.coroutines, kotlinx.serialization, kotlinx-datetime", license: "Apache License 2.0", source: "https://github.com/JetBrains/kotlin"),
        Notice(name: "Ktor", license: "Apache License 2.0", source: "https://github.com/ktorio/ktor"),
        Notice(name: "RE2 (Google), for badge and auto-play patterns", license: "BSD 3-Clause License", source: "https://github.com/google/re2"),
    ]

    var body: some View {
        List {
            Section {
                Text(tr("Fetch is open source. Its source, with the build script that makes this app (tvos/build-ipa.sh), is at %@. To use a changed mpv or FFmpeg, point tvos/project.yml at your own build of MPVKit and run the script.", Self.fetchSource))
                    .focusable()
            }
            Section("The Movie Database (TMDB)") {
                Text("Fetch uses the TMDB API for movie and TV metadata, artwork, trailers, cast, production details, collections, and recommendations. This product uses the TMDB API but is not endorsed or certified by TMDB.")
                    .focusable()
            }
            Section("Built with") {
                ForEach(Self.notices) { notice in
                    VStack(alignment: .leading, spacing: 6) {
                        Text(notice.name).font(.headline)
                        Text(notice.license).foregroundStyle(.secondary)
                        Text(notice.source).font(.caption).foregroundStyle(.secondary)
                    }
                    .focusable()
                }
                Text("MPVKit also builds in the libraries mpv and FFmpeg use; its source lists each with its license.")
                    .font(.caption).foregroundStyle(.secondary)
                    .focusable()
            }
            Section("License texts") {
                NavigationLink("GNU Lesser General Public License 3.0") { LicenseText(file: "LGPL-3.0") }
                NavigationLink("GNU General Public License 3.0") { LicenseText(file: "GPL-3.0") }
                NavigationLink("GNU Lesser General Public License 2.1") { LicenseText(file: "LGPL-2.1") }
                NavigationLink("RE2 (BSD 3-Clause)") { LicenseText(file: "RE2-LICENSE") }
            }
        }
        .navigationTitle("Open-source licenses")
    }
}

/// A license bundled with the app, a paragraph at a time so the remote can scroll it.
private struct LicenseText: View {
    let file: String

    var body: some View {
        let text = Bundle.main.url(forResource: file, withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) }
            ?? tr("The license text is missing from this build.")
        let paragraphs = text.components(separatedBy: "\n\n").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        List(Array(paragraphs.enumerated()), id: \.offset) { _, paragraph in
            Text(paragraph).font(.caption).focusable()
        }
        .navigationTitle(file)
    }
}
