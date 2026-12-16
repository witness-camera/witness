import SwiftUI

/// Under each emergency contact: whether they get instant alerts in the app
/// or only the email, with a one-tap invite for email-only contacts and a
/// test alert for paired ones.
struct ContactAlertStatusRow: View {
    let contact: EmergencyContact

    @State private var busy = false
    @State private var share: ShareItem?
    @State private var testResult: Bool?
    @State private var needsCard = false

    private struct ShareItem: Identifiable { let id = UUID(); let text: String }

    var body: some View {
        HStack(spacing: 10) {
            if contact.pushHandle != nil {
                Label("Instant alerts", systemImage: "bell.badge.fill")
                    .foregroundStyle(.green)
                Button {
                    Task { busy = true; testResult = await PushTest.send(to: contact); busy = false }
                } label: {
                    Text(testResult == true ? "Test alert sent" : "Send test alert")
                }
                .disabled(busy || testResult == true)
                if testResult == false {
                    Text("Couldn't send").foregroundStyle(.orange)
                }
            } else {
                Label("Email only", systemImage: "envelope")
                    .foregroundStyle(.secondary)
                Button("Invite to instant alerts") { Task { await invite() } }
                    .disabled(busy)
            }
            if busy { ProgressView().controlSize(.mini) }
        }
        .font(.caption)
        .buttonStyle(.borderless)
        .padding(.top, 2)
        .sheet(item: $share) { item in InviteShareSheet(items: [item.text]) }
        .sheet(isPresented: $needsCard) { MyContactCodeView() }
    }

    private func invite() async {
        guard ContactExchange.myCard?.isValid == true else { needsCard = true; return }
        busy = true
        defer { busy = false }
        guard let link = await PendingInvites.makeLink(for: contact.id) else { testResult = false; return }
        share = ShareItem(text: String(localized: "I added you as my emergency contact in Witness. Install the app, then open this link so we each get an instant alert if the other goes live: \(link.absoluteString)"))
    }
}

private struct InviteShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
