import SwiftUI

/// Saved Realtime streams. The decryption key lives only in each stream's
/// watch link, and the link lives only on this phone (and with whoever it was
/// sent to), so this list is how the user gets back to a stream during its
/// 30 days.
struct SavedStream: Codable, Identifiable, Equatable {
    let id: String
    let link: URL
    let startedAt: Date
    var endedAt: Date?
    var expires: Date { startedAt.addingTimeInterval(30 * 24 * 3600) }
    var isExpired: Bool { expires < Date() }
}

@MainActor
final class SavedStreams: ObservableObject {
    static let shared = SavedStreams()
    private static let key = "realtime.savedStreams"
    @Published private(set) var all: [SavedStream] = []

    private init() {
        if let data = UserDefaults.standard.data(forKey: Self.key),
           let list = try? JSONDecoder().decode([SavedStream].self, from: data) {
            all = list.filter { !$0.isExpired }
        }
    }

    func add(id: String, link: URL) {
        all.removeAll { $0.id == id }
        all.insert(SavedStream(id: id, link: link, startedAt: Date()), at: 0)
        save()
    }

    func markEnded(link: URL) {
        guard let i = all.firstIndex(where: { $0.link == link }) else { return }
        all[i].endedAt = Date(); save()
    }

    private func save() {
        all = all.filter { !$0.isExpired }
        if let data = try? JSONEncoder().encode(all) { UserDefaults.standard.set(data, forKey: Self.key) }
    }
}

struct LiveStreamsView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var store = SavedStreams.shared

    var body: some View {
        NavigationStack {
            List {
                if store.all.isEmpty {
                    ContentUnavailableView("No live streams yet",
                        systemImage: "dot.radiowaves.left.and.right",
                        description: Text("Streams you record with LIVE on appear here and stay watchable for 30 days."))
                } else {
                    Section {
                        ForEach(store.all) { s in LiveStreamRow(stream: s) }
                    } footer: {
                        Text("Each stream is kept for 30 days. The link holds the key that unlocks the video, so only people you give it to can watch.")
                    }
                }
            }
            .navigationTitle("Live streams")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }

}

/// One saved stream: when, days left, Watch and Share.
struct LiveStreamRow: View {
    let stream: SavedStream
    @Environment(\.openURL) private var openURL
    @ObservedObject private var status = RealtimeStatus.shared
    var body: some View { row(stream) }

    private func row(_ s: SavedStream) -> some View {
        let live = status.isLive && status.viewerURL == s.link
        let days = max(0, Int(ceil(s.expires.timeIntervalSinceNow / 86400)))
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                if live { LiveMark() }
                Text(s.startedAt.formatted(date: .abbreviated, time: .shortened)).font(.headline)
                Spacer()
                Text(live ? String(localized: "Now") : String(localized: "\(days) days left"))
                    .font(.caption).foregroundStyle(.secondary)
            }
            HStack(spacing: 10) {
                Button { openURL(s.link) } label: {
                    Label(live ? "Watch live" : "Watch", systemImage: "play.fill")
                        .foregroundStyle(.white).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent).tint(.red)
                ShareLink(item: s.link) {
                    Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(.vertical, 4)
    }
}
