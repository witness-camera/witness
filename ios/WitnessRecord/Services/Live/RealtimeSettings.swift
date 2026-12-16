import Foundation

/// Witness Realtime: how a recording is sent, who may stream, and the free
/// monthly minutes (spec: Witness_Realtime_Spec.md §8).
enum RealtimeSettings {

    // MARK: Upload mode

    enum UploadMode: String, CaseIterable, Identifiable {
        /// Today's behaviour: chunks to Drive, Dropbox or iCloud only.
        case cloudOnly
        /// Live stream to the relay, plus the full-quality copy in the cloud.
        case realtimeAndCloud
        /// Live stream only. No cloud account needed; the footage also stays
        /// in the app's library, and Evidence export makes a permanent copy.
        case realtimeOnly

        var id: String { rawValue }
        var streams: Bool { self != .cloudOnly }
    }

    static let uploadModeKey = "realtime.uploadMode"
    static let autoSendLinkKey = "realtime.autoSendLinkToContacts"

    /// The chosen mode. Until someone picks one, subscribers default to
    /// Realtime + cloud and everyone else to cloud only.
    static var uploadMode: UploadMode {
        if let raw = UserDefaults.standard.string(forKey: uploadModeKey),
           let mode = UploadMode(rawValue: raw) { return mode }
        return AppSettings.isRealtimeEntitled ? .realtimeAndCloud : .cloudOnly
    }

    /// Emergency contacts get the watch link when Realtime starts. On by
    /// default (decided 2026-11-26).
    static var autoSendLinkToContacts: Bool {
        UserDefaults.standard.object(forKey: autoSendLinkKey) as? Bool ?? true
    }

    /// Who the relay emails the watch link to: contacts with an email
    /// address. (iOS can't send a text without the user tapping Send.)
    static var contactsForLink: [String] {
        EmergencyContact.load().filter(\.hasValidEmail).compactMap(\.email)
    }

    // MARK: Relay availability

    /// The relay this build talks to, or nil when Realtime isn't available
    /// at all. Release builds read `REALTIME_RELAY_URL` from Info.plist
    /// (empty until the production relay exists); debug builds can point at
    /// a dev relay from Settings ▸ Diagnostics.
    static var relayBaseURL: URL? {
        #if DEBUG
        if let raw = UserDefaults.standard.string(forKey: LiveUploader.baseURLKey)?
            .trimmingCharacters(in: .whitespaces), !raw.isEmpty, let url = URL(string: raw) {
            return url
        }
        #endif
        guard let raw = Bundle.main.object(forInfoDictionaryKey: "REALTIME_RELAY_URL") as? String,
              !raw.isEmpty, !raw.hasPrefix("$("), let url = URL(string: raw) else { return nil }
        return url
    }

    static var isAvailable: Bool { relayBaseURL != nil }

    // MARK: Per-recording decision

    /// Set from the record screen's LIVE switch for the next recording only;
    /// nil means "use the mode setting".
    static var nextRecordingOverride: Bool?

    /// Where the current recording is going, fixed when it starts so that a
    /// settings change mid-recording can't split one recording two ways.
    private(set) static var activeRecordingStreams = false
    private(set) static var activeRecordingSkipsCloud = false

    /// Decides once, at the start of a recording.
    /// - Parameter emergency: started from the Action button, widget, Siri
    ///   or lock screen. Realtime then turns on even for free users, using
    ///   their free minutes, so a real emergency is always covered.
    static func beginRecording(emergency: Bool) {
        defer { nextRecordingOverride = nil }
        let mode = uploadMode
        var wants = nextRecordingOverride ?? mode.streams
        if emergency { wants = true }
        let allowed = isAvailable && (AppSettings.isRealtimeEntitled || FreeMinutes.remainingSeconds > 0)
        activeRecordingStreams = wants && allowed
        // Realtime-only skips the cloud only while it really is streaming;
        // if Realtime couldn't start, the cloud upload is the fallback.
        activeRecordingSkipsCloud = activeRecordingStreams && mode == .realtimeOnly && !emergencyKeepsCloud(emergency)
    }

    /// An emergency start keeps the cloud copy too whenever a cloud account
    /// is connected: belt and braces costs nothing there.
    private static func emergencyKeepsCloud(_ emergency: Bool) -> Bool {
        emergency && AppSettings.cloudAccountConnected
    }

    /// Read per chunk by the upload pipeline. Kept after the recording ends
    /// (its last chunks finalize after stop) and replaced at the next start;
    /// also requires the mode to still be Realtime only, so switching back to
    /// the cloud takes effect at once.
    static var recordingSkipsCloud: Bool {
        activeRecordingSkipsCloud && uploadMode == .realtimeOnly
    }

    // MARK: Protected mode

    /// Protected streams can't be deleted by anyone for 24 hours. On by
    /// default; can be turned off only until the first protected recording,
    /// then locked on (the relay enforces the same lock per account).
    enum ProtectedMode {
        static let key = "realtime.protectedMode"
        static let lockedKey = "realtime.protectedLocked"
        static var isLocked: Bool { UserDefaults.standard.bool(forKey: lockedKey) }
        static var isOn: Bool { isLocked || (UserDefaults.standard.object(forKey: key) as? Bool ?? true) }
        static func lock() { UserDefaults.standard.set(true, forKey: lockedKey) }
    }

    // MARK: Free minutes

    /// Every user gets 10 Realtime minutes a month (decided 2026-11-26).
    ///
    /// Counted on the device for now so the meter works offline and at once.
    /// The relay will enforce the same allowance per store account in phase 2
    /// (spec §5), so clearing app data won't reset it there.
    enum FreeMinutes {
        static let monthlyAllowanceSeconds: Double = 10 * 60
        private static let usedKey = "realtime.free.usedSeconds"
        private static let monthKey = "realtime.free.month"

        private static var currentMonth: String {
            let c = Calendar(identifier: .gregorian).dateComponents(in: .gmt, from: Date())
            return String(format: "%04d-%02d", c.year ?? 0, c.month ?? 0)
        }

        static var usedSeconds: Double {
            let d = UserDefaults.standard
            if d.string(forKey: monthKey) != currentMonth { return 0 }
            return d.double(forKey: usedKey)
        }

        static var remainingSeconds: Double { max(0, monthlyAllowanceSeconds - usedSeconds) }

        /// Adds streamed time. Subscribers aren't metered.
        /// The relay's count wins: it is per account, so it survives
        /// reinstalls and is shared by the user's devices.
        static func sync(remaining: Double) {
            let d = UserDefaults.standard
            d.set(currentMonth, forKey: monthKey)
            d.set(max(0, monthlyAllowanceSeconds - remaining), forKey: usedKey)
        }

        static func consume(_ seconds: Double) {
            guard seconds > 0, !AppSettings.isRealtimeEntitled else { return }
            let d = UserDefaults.standard
            let used = usedSeconds + seconds
            d.set(currentMonth, forKey: monthKey)
            d.set(used, forKey: usedKey)
        }
    }
}

extension AppSettings {
    static let realtimeEntitledKey = "realtimeEntitled"

    /// Mirror of the Realtime entitlement written by `ProEntitlement`, for
    /// code off the main actor (same pattern as `isProEntitled`).
    static var isRealtimeEntitled: Bool {
        UserDefaults.standard.bool(forKey: realtimeEntitledKey)
    }
}
