import LocalAuthentication
import SwiftUI

/// Optional Face ID / passcode lock in front of Cases and Live streams, so
/// someone holding the unlocked phone can't open saved evidence or the watch
/// links. Recording itself is never locked: it must start in one press.
struct PrivateLock<Content: View>: View {
    @AppStorage(PrivateLockSetting.key) private var enabled = false
    @State private var unlocked = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        if !enabled || unlocked {
            content()
        } else {
            VStack(spacing: 16) {
                Image(systemName: "lock.fill").font(.largeTitle).foregroundStyle(.secondary)
                Text("Locked").font(.headline)
                Button("Unlock") { authenticate() }
                    .buttonStyle(.borderedProminent)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(.systemBackground))
            .onAppear { authenticate() }
        }
    }

    private func authenticate() {
        let context = LAContext()
        // Passcode fallback included, so a failed Face ID never locks the
        // owner out of their own evidence.
        context.evaluatePolicy(.deviceOwnerAuthentication,
                               localizedReason: String(localized: "Unlock your saved recordings")) { ok, _ in
            if ok { Task { @MainActor in unlocked = true } }
        }
    }
}

enum PrivateLockSetting {
    static let key = "privateLock.enabled"
}
