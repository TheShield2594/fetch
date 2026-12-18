import FetchShared
import SwiftUI

/// A focusable poster with its title under it, in tvOS's card style.
struct PosterCard: View {
    let name: String
    let poster: String?
    var caption: String? = nil
    var progress: Double? = nil
    var width: CGFloat = 220
    /// Its Best match starts at once: a dot in the corner, as on the Android TV.
    var ready = false
    /// The show shuffles: a shuffle badge in the corner, as on the Android TV.
    var shuffle = false
    /// Called when the card takes focus: Home's hero shows its title.
    var onFocus: (() -> Void)? = nil
    /// Called when the card loses focus: Home's hero trailer stops.
    var onBlur: (() -> Void)? = nil
    let action: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(action: action) {
                ZStack(alignment: .bottom) {
                    RemoteImage(url: poster, placeholder: name)
                        .frame(width: width, height: width * 1.5)
                        .clipped()
                    if let progress, progress > 0 {
                        ProgressView(value: progress)
                            .tint(.red)
                            .padding(10)
                    }
                }
                .overlay(alignment: .topLeading) {
                    if shuffle {
                        Image(systemName: "shuffle")
                            .font(.caption.bold())
                            .padding(8)
                            .background(.black.opacity(0.6), in: Circle())
                            .padding(10)
                            .accessibilityLabel(Text("Shuffle"))
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if ready {
                        Circle()
                            .fill(.green)
                            .frame(width: 18, height: 18)
                            .overlay(Circle().stroke(.black.opacity(0.6), lineWidth: 2))
                            .padding(12)
                            .accessibilityLabel(Text("Ready tonight"))
                    }
                }
            }
            .buttonStyle(.card)
            .accessibilityLabel(name)
            .focused($focused)
            .onChange(of: focused) { _, now in
                if now { onFocus?() } else { onBlur?() }
            }
            Text(name)
                .font(.caption)
                .lineLimit(1)
                .frame(width: width, alignment: .leading)
            if let caption {
                Text(caption)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .frame(width: width, alignment: .leading)
            }
        }
    }
}

/// An image from an addon, with the title written in while it loads or when there is none.
struct RemoteImage: View {
    let url: String?
    let placeholder: String

    var body: some View {
        AsyncImage(url: url.flatMap(URL.init(string:))) { phase in
            if let image = phase.image {
                image.resizable().aspectRatio(contentMode: .fill)
            } else {
                ZStack {
                    Color.white.opacity(0.08)
                    Text(placeholder)
                        .font(.caption)
                        .multilineTextAlignment(.center)
                        .padding(8)
                }
            }
        }
    }
}

/// A titled horizontal row of posters, as on the Android TV home screen. [title] is shown as
/// given: a catalog's or the profile's own name stays as it is; pass the app's own through `tr`.
struct PosterRow<Item, Card: View>: View {
    let title: String
    let items: [Item]
    /// A line under the title saying what the row is (Ready tonight's explainer).
    var subtitle: String? = nil
    let card: (Item) -> Card

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            VStack(alignment: .leading, spacing: 6) {
                Text(verbatim: title).font(.headline)
                if let subtitle {
                    Text(verbatim: subtitle).font(.caption).foregroundStyle(.secondary)
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 40) {
                    ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                        card(item)
                    }
                }
                .padding(.vertical, 24)
            }
        }
    }
}

/// A message in place of content, with an optional retry.
struct MessageView: View {
    let message: String
    var retry: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 20) {
            Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            if let retry {
                Button("Try again", action: retry)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(60)
    }
}
