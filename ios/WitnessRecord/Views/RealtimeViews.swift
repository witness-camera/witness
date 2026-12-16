import SwiftUI
import StoreKit

// Witness Realtime UI (spec: Witness_Realtime_Spec.md §8).
//
// Every view here hides itself while `RealtimeSettings.isAvailable` is false,
// i.e. until a relay URL is configured, so this code can ship before the
// service launches without anything appearing to users.

// MARK: - Realtime page and paywall

/// The Witness Realtime page: what it does, how it works, and the sign-up.
///
/// Realtime has its own page, separate from Pro's, because it is sold
/// differently: Pro is on-device features (monthly or once), Realtime is a
/// service with running costs (always monthly or yearly). It is separate from Pro.
/// Top of the paywall when it opens itself after a recording.
private struct PromptBanner: View {
    let prompt: RealtimeStatus.Prompt
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(prompt == .used ? "You've used your 10 free minutes" : "You've used 5 of your 10 free minutes")
                .font(.headline)
            Text(prompt == .used
                 ? "Realtime is off until next month. Recording and cloud upload keep working as usual."
                 : "Your next 5 minutes of Realtime are still free this month.")
                .font(.subheadline)
                .foregroundStyle(.white.opacity(0.75))
        }
        .foregroundStyle(.white)
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

struct RealtimePaywallView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var pro = ProEntitlement.shared
    @ObservedObject private var status = RealtimeStatus.shared

    private enum Plan { case yearly, monthly }
    @State private var plan: Plan = .yearly
    /// Set when opened by the free-minutes nudge after a recording.
    var prompt: RealtimeStatus.Prompt? = nil

    private let termsURL = URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!
    private let privacyURL = URL(string: "https://witnesscamera.com/privacy")!

    var body: some View {
        ZStack {
            RealtimeBackground().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Spacer(minLength: 36)
                    if let prompt { PromptBanner(prompt: prompt).padding(.bottom, 20) }
                    LiveMark(large: true).padding(.bottom, 16)

                    Text("Witness Realtime")
                        .font(.system(size: 34, weight: .bold))
                        .foregroundStyle(.white)
                        .padding(.bottom, 9)

                    Text("Even if they take the phone, the people you trust have already seen it.")
                        .font(.system(size: 21))
                        .foregroundStyle(.white.opacity(0.85))
                        .fixedSize(horizontal: false, vertical: true)

                    WatchLinkPreview()
                        .padding(.top, 26)

                    sectionTitle("Cloud upload and Realtime")
                    Text("Both get your video off the phone while you record. Cloud upload sends full-quality pieces to your own cloud, where they can be watched as they arrive. Realtime is faster: it sends smaller, lower-resolution pieces every 2 seconds through our own dedicated server, so it plays as one smooth live stream.")
                        .font(.system(size: 17))
                        .foregroundStyle(.white.opacity(0.8))
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.bottom, 18)
                    // Sign-up sits here, between the explanation and the
                    // comparison chart, so it's reachable without scrolling far.
                    purchaseSection
                        .padding(.bottom, 22)
                    CloudVsRealtimeTable()

                    sectionTitle("How it works")
                    VStack(alignment: .leading, spacing: 16) {
                        step(1, "Start recording with LIVE on, or from the Action button.")
                        step(2, "Your emergency contacts get a private watch link.")
                        step(3, "They watch live, about 3 seconds behind. Every 2 seconds of video is already off your phone.")
                    }

                    sectionTitle("What you get")
                    VStack(alignment: .leading, spacing: 18) {
                        row("dot.radiowaves.left.and.right", "Live streaming while you record.")
                        row("link", "A private watch link. No app or account needed to watch.")
                        row("lock.fill", "Encrypted on your phone. We can't see your video.")
                        row("shield.lefthalf.filled", "A protected copy for 30 days. Nobody can delete it for the first 24 hours, not even you.")
                        row("icloud.slash", "Works without Google Drive or Dropbox.")
                    }

                    sectionTitle("Why Realtime is paid")
                    VStack(alignment: .leading, spacing: 16) {
                        row("icloud", "The cloud upload is free because your video goes to your own Google Drive, Dropbox or iCloud. You already pay for that storage, so it costs us nothing.")
                        row("server.rack", "Realtime runs on our servers. Every second you stream is received, kept safe for 30 days and sent to everyone watching. That costs us money for every minute, every month.")
                        row("hand.raised.fill", "Your subscription pays for those servers. No ads, and we never sell your data. We can't even see your video.")
                        row("heart.fill", "Emergencies stay covered for everyone: 10 free minutes every month.")
                    }

                    Text(freeLine)
                        .font(.system(size: 14))
                        .foregroundStyle(.white.opacity(0.55))
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 18)

                    sectionTitle("Questions")
                    VStack(alignment: .leading, spacing: 4) {
                        faq("Why is this a subscription when Pro can be bought once?",
                            "Pro adds features that run on your phone, so once it's bought it costs us nothing more. Realtime costs us money every month it's used.")
                        faq("Does my cloud upload still happen?",
                            "Yes, unless you choose Realtime only in Settings. The full-quality copy still goes to Google Drive, Dropbox or iCloud.")
                        faq("Who can watch?",
                            "Only people who have the link. It's sent to your emergency contacts, and you can share it yourself. Up to 50 people can watch at once.")
                        faq("What happens to the video afterwards?",
                            "The stream is kept for 30 days and then deleted. Use Evidence export, or your cloud copy, to keep it for good.")
                    }

                    legalFooter.padding(.top, 26).padding(.bottom, 28)
                }
                .padding(.horizontal, 28)
            }
        }
        .preferredColorScheme(.dark)
        .overlay(alignment: .topTrailing) {
            Button { dismiss() } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(.white.opacity(0.75))
                    .frame(width: 34, height: 34)
                    .background(.white.opacity(0.1), in: Circle())
            }
            .accessibilityLabel(Text("Close"))
            .padding(.trailing, 20)
            .padding(.top, 6)
        }
        .onChange(of: pro.isRealtime) { _, on in if on { dismiss() } }
    }

    private var freeLine: String {
        let minutes = Int(status.freeSecondsRemaining / 60)
        return String(localized: "Not ready to subscribe? Everyone gets 10 free Realtime minutes a month for emergencies. You have \(minutes) left this month.")
    }

    // MARK: Purchase

    private var selectedProduct: Product? {
        switch plan {
        case .yearly: return pro.realtimeYearly ?? pro.realtimeMonthly
        case .monthly: return pro.realtimeMonthly ?? pro.realtimeYearly
        }
    }

    /// "Save 33%" from the two real store prices, so it stays right in every
    /// currency; nil if either price is missing.
    private var yearlySaving: Int? {
        guard let m = pro.realtimeMonthly?.price, let y = pro.realtimeYearly?.price, m > 0 else { return nil }
        let full = NSDecimalNumber(decimal: m * 12).doubleValue
        let paid = NSDecimalNumber(decimal: y).doubleValue
        guard full > paid else { return nil }
        return Int(((full - paid) / full * 100).rounded())
    }

    @ViewBuilder
    private var purchaseSection: some View {
        if pro.isRealtime {
            Label("Witness Realtime is active on this account.", systemImage: "checkmark.circle.fill")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.green)
        } else if pro.realtimeMonthly != nil || pro.realtimeYearly != nil {
            VStack(spacing: 10) {
                if let yearly = pro.realtimeYearly {
                    planCard(selected: plan == .yearly, title: String(localized: "Yearly"),
                             price: String(localized: "\(yearly.displayPrice) / year"),
                             note: monthlyEquivalent(yearly),
                             badge: yearlySaving.map { String(localized: "Save \($0)%") }) { plan = .yearly }
                }
                if let monthly = pro.realtimeMonthly {
                    planCard(selected: plan == .monthly, title: String(localized: "Monthly"),
                             price: String(localized: "\(monthly.displayPrice) / month"),
                             note: String(localized: "Cancel any time."),
                             badge: nil) { plan = .monthly }
                }
            }
            cta
        } else { loading }

        if !pro.isRealtime {
            Button { Task { await pro.restore() } } label: {
                Text("Restore purchases")
                    .font(.system(size: 15))
                    .foregroundStyle(.white.opacity(0.6))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 14)
            }
            .disabled(pro.isWorking)
        }
    }

    private func monthlyEquivalent(_ yearly: Product) -> String {
        let perMonth = yearly.price / 12
        let text = perMonth.formatted(yearly.priceFormatStyle)
        return String(localized: "Just \(text) a month, billed yearly.")
    }

    private var cta: some View {
        Button {
            if let product = selectedProduct { Task { await pro.purchase(product) } }
        } label: {
            Group {
                if pro.isWorking { ProgressView().tint(.black) }
                else { Text("Start Witness Realtime").font(.system(size: 18, weight: .bold)) }
            }
            .foregroundStyle(.black)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 17)
            .background(Capsule().fill(.white))
        }
        .disabled(pro.isWorking || selectedProduct == nil)
        .padding(.top, 16)
    }

    private func planCard(selected: Bool, title: String, price: String, note: String,
                          badge: String?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(alignment: .center, spacing: 14) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.system(size: 22))
                    .foregroundStyle(selected ? .red : .white.opacity(0.4))
                VStack(alignment: .leading, spacing: 3) {
                    // Side by side when it fits; badge drops below the title in
                    // longer languages so neither wraps mid-word.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 8) { planTitle(title); planBadge(badge) }
                        VStack(alignment: .leading, spacing: 4) { planTitle(title); planBadge(badge) }
                    }
                    Text(note).font(.system(size: 13)).foregroundStyle(.white.opacity(0.6))
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Text(price).font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
            }
            .padding(16)
            .background(.white.opacity(selected ? 0.10 : 0.04), in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16)
                .strokeBorder(selected ? Color.red : .white.opacity(0.15), lineWidth: selected ? 2 : 1))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func planTitle(_ title: String) -> some View {
        Text(title).font(.system(size: 17, weight: .semibold)).foregroundStyle(.white)
            .lineLimit(1).fixedSize()
    }

    @ViewBuilder private func planBadge(_ badge: String?) -> some View {
        if let badge {
            Text(badge)
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(.white)
                .lineLimit(1).fixedSize()
                .padding(.horizontal, 7).padding(.vertical, 3)
                .background(Color.red, in: Capsule())
        }
    }

    private var loading: some View {
        Group {
            if pro.storeUnavailable || pro.realtimeUnavailable {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Realtime plans couldn't be loaded from the App Store. Check your connection and try again.")
                        .font(.system(size: 15)).foregroundStyle(.orange)
                    Button("Try again") { Task { await pro.loadProducts() } }
                        .font(.system(size: 15, weight: .semibold))
                }
            } else {
                ProgressView().tint(.white).frame(maxWidth: .infinity).padding(.vertical, 16)
            }
        }
    }

    // MARK: Pieces

    private var legalFooter: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Witness Realtime auto-renews until cancelled. Payment is charged to your Apple Account. Cancel any time in your App Store account settings, at least 24 hours before the renewal date. Streams are deleted after 30 days.")
                .font(.system(size: 12))
                .foregroundStyle(.white.opacity(0.45))
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 16) {
                Link("Terms of Use", destination: termsURL)
                Link("Privacy Policy", destination: privacyURL)
            }
            .font(.system(size: 12, weight: .medium))
            .foregroundStyle(.white.opacity(0.6))
        }
    }

    private func sectionTitle(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(.system(size: 13, weight: .bold))
            .tracking(0.8)
            .textCase(.uppercase)
            .foregroundStyle(.white.opacity(0.5))
            .padding(.top, 34)
            .padding(.bottom, 16)
    }

    private func step(_ n: Int, _ text: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Text(verbatim: "\(n)")
                .font(.system(size: 15, weight: .bold))
                .foregroundStyle(.white)
                .frame(width: 28, height: 28)
                .background(Color.red, in: Circle())
            Text(text)
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(.white)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func row(_ icon: String, _ text: LocalizedStringKey) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.system(size: 19, weight: .semibold))
                .foregroundStyle(.red)
                .frame(width: 26)
            Text(text)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(.white)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func faq(_ q: LocalizedStringKey, _ a: LocalizedStringKey) -> some View {
        DisclosureGroup {
            Text(a)
                .font(.system(size: 15))
                .foregroundStyle(.white.opacity(0.7))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.top, 6)
        } label: {
            Text(q)
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(.white)
                .multilineTextAlignment(.leading)
        }
        .tint(.white.opacity(0.6))
        .padding(.vertical, 10)
    }
}

/// Side-by-side comparison of the free cloud upload and Realtime. Fair to the
/// cloud upload, which can also be watched as it arrives: Realtime's edge is
/// speed (small 720p pieces through a dedicated server), not visibility.
private struct CloudVsRealtimeTable: View {
    private struct Line: Identifiable {
        let id = UUID()
        let topic: LocalizedStringKey
        let cloud: LocalizedStringKey
        let live: LocalizedStringKey
    }

    private let lines: [Line] = [
        Line(topic: "Video leaves the phone",
             cloud: "Every 15 seconds",
             live: "Every 2 seconds"),
        Line(topic: "Quality",
             cloud: "Full quality, up to 4K",
             live: "720p, made for speed"),
        Line(topic: "Watching while you record",
             cloud: "Each piece can be opened in your cloud as it arrives",
             live: "One live stream in any browser, about 3 seconds behind"),
        Line(topic: "Sharing",
             cloud: "Share your cloud folder",
             live: "A private watch link for your emergency contacts"),
        Line(topic: "Needs a Google Drive or Dropbox account",
             cloud: "Yes",
             live: "No"),
        Line(topic: "Protection from deletion",
             cloud: "Your cloud's own settings",
             live: "Nobody can delete it for 24 hours"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Spacer().frame(maxWidth: .infinity)
                header("Cloud upload", icon: "icloud", tint: .white.opacity(0.7))
                header("Realtime", icon: "dot.radiowaves.left.and.right", tint: .red)
            }
            .padding(.bottom, 10)
            ForEach(lines) { line in
                Divider().overlay(.white.opacity(0.12))
                HStack(alignment: .top, spacing: 10) {
                    Text(line.topic)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.white.opacity(0.6))
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Text(line.cloud)
                        .font(.system(size: 13))
                        .foregroundStyle(.white.opacity(0.75))
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Text(line.live)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.vertical, 11)
                .accessibilityElement(children: .combine)
            }
        }
        .padding(14)
        .background(.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 18))
    }

    private func header(_ title: LocalizedStringKey, icon: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Image(systemName: icon).font(.system(size: 16, weight: .semibold)).foregroundStyle(tint)
            Text(title).font(.system(size: 13, weight: .bold)).foregroundStyle(.white)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The paywall's hero: a looping picture of what Realtime does. A phone
/// records (pulsing red dot, broadcast rings) and sends small locked pieces
/// every couple of seconds to three emergency contacts, who light up as each
/// piece lands. Still frame when Reduce Motion is on.
private struct WatchLinkPreview: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            TimelineView(.animation(paused: reduceMotion)) { ctx in
                let t = reduceMotion ? 0.9 : ctx.date.timeIntervalSinceReferenceDate
                GeometryReader { geo in
                    scene(t: t, size: geo.size)
                }
            }
            .frame(height: 176)
            .background(
                LinearGradient(colors: [Color(red: 0.16, green: 0.03, blue: 0.04), Color(white: 0.05)],
                               startPoint: .topLeading, endPoint: .bottomTrailing))
            .clipShape(RoundedRectangle(cornerRadius: 14))
            HStack(spacing: 10) {
                Image(systemName: "person.2.fill").foregroundStyle(.red)
                Text("Sent to your emergency contacts")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.white.opacity(0.8))
            }
            .padding(.top, 12)
        }
        .padding(14)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 20))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("Animation: your phone streams locked video pieces to your emergency contacts as you record"))
    }

    private static let period = 2.4          // one piece sent per period
    private static let flight = 1.5          // seconds a piece is in the air

    @ViewBuilder
    private func scene(t: Double, size: CGSize) -> some View {
        let phone = CGPoint(x: size.width * 0.2, y: size.height * 0.58)
        let contacts = [0.32, 0.6, 0.86].map { CGPoint(x: size.width * 0.82, y: size.height * $0) }
        ZStack {
            // Broadcast rings from the phone.
            ForEach(0..<3, id: \.self) { i in
                let p = (t / 2.4 + Double(i) / 3).truncatingRemainder(dividingBy: 1)
                Circle()
                    .stroke(Color.red.opacity(0.5 * (1 - p)), lineWidth: 1.5)
                    .frame(width: 40 + 150 * p, height: 40 + 150 * p)
                    .position(phone)
            }
            // Faint paths to each contact.
            ForEach(0..<3, id: \.self) { i in
                Path { path in
                    path.move(to: phone)
                    path.addQuadCurve(to: contacts[i], control: control(phone, contacts[i]))
                }
                .stroke(.white.opacity(0.08), style: StrokeStyle(lineWidth: 1, dash: [3, 5]))
            }
            // Pieces in flight: one per contact per period, slightly staggered.
            ForEach(0..<3, id: \.self) { i in
                let local = (t - Double(i) * 0.12).truncatingRemainder(dividingBy: Self.period)
                if local >= 0, local < Self.flight {
                    let f = easeInOut(local / Self.flight)
                    piece
                        .scaleEffect(0.8 + 0.3 * sin(f * .pi))
                        .opacity(f < 0.9 ? 1 : (1 - f) * 10)
                        .position(point(on: phone, contacts[i], f))
                }
            }
            phoneView(t: t).position(phone)
            ForEach(0..<3, id: \.self) { i in
                let local = (t - Double(i) * 0.12).truncatingRemainder(dividingBy: Self.period)
                let since = local - Self.flight          // time since the piece landed
                let glow = since >= 0 ? max(0, 1 - since / 0.8) : 0
                contactView(glow: glow, index: i).position(contacts[i])
            }
            HStack(spacing: 6) {
                LiveMark()
                Text("3 s behind live").font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.white.opacity(0.75))
            }
            .position(x: size.width * 0.5, y: 18)
        }
    }

    private var piece: some View {
        RoundedRectangle(cornerRadius: 5)
            .fill(LinearGradient(colors: [Color(red: 1, green: 0.35, blue: 0.3), .red],
                                 startPoint: .top, endPoint: .bottom))
            .frame(width: 22, height: 16)
            .overlay(Image(systemName: "lock.fill").font(.system(size: 8, weight: .bold)).foregroundStyle(.white))
            .shadow(color: .red.opacity(0.7), radius: 6)
    }

    private func phoneView(t: Double) -> some View {
        let beat = 0.5 + 0.5 * sin(t * 2 * .pi / 1.2)
        return RoundedRectangle(cornerRadius: 9)
            .fill(Color(white: 0.1))
            .frame(width: 44, height: 78)
            .overlay(RoundedRectangle(cornerRadius: 9).strokeBorder(.white.opacity(0.35), lineWidth: 1.5))
            .overlay(
                Circle().fill(.red)
                    .frame(width: 14, height: 14)
                    .shadow(color: .red, radius: 4 + 6 * beat)
                    .scaleEffect(0.9 + 0.15 * beat))
    }

    private func contactView(glow: Double, index: Int) -> some View {
        ZStack {
            Circle().fill(Color.red.opacity(0.18 + 0.5 * glow)).frame(width: 34, height: 34)
                .scaleEffect(1 + 0.18 * glow)
            Circle().fill(Color(white: 0.16)).frame(width: 30, height: 30)
            Image(systemName: "person.fill").font(.system(size: 14))
                .foregroundStyle(.white.opacity(0.55 + 0.45 * glow))
            Image(systemName: "eye.fill")
                .font(.system(size: 8, weight: .bold)).foregroundStyle(.white)
                .padding(3).background(Circle().fill(.red))
                .offset(x: 12, y: 11)
                .opacity(0.35 + 0.65 * glow)
        }
    }

    private func control(_ a: CGPoint, _ b: CGPoint) -> CGPoint {
        CGPoint(x: (a.x + b.x) / 2, y: min(a.y, b.y) - 24 + (b.y - a.y) * 0.15)
    }

    private func point(on a: CGPoint, _ b: CGPoint, _ f: Double) -> CGPoint {
        let c = control(a, b), u = 1 - f
        return CGPoint(x: u * u * a.x + 2 * u * f * c.x + f * f * b.x,
                       y: u * u * a.y + 2 * u * f * c.y + f * f * b.y)
    }

    private func easeInOut(_ x: Double) -> Double { x < 0.5 ? 2 * x * x : 1 - pow(-2 * x + 2, 2) / 2 }
}

/// Matches the Pro paywall's ambient treatment, glow placed differently so
/// the two pages read as related but distinct.
private struct RealtimeBackground: View {
    var body: some View {
        Color.black
            .overlay {
                RadialGradient(colors: [.red.opacity(0.32), .red.opacity(0.04), .clear],
                               center: .center, startRadius: 10, endRadius: 360)
                    .frame(width: 520, height: 520)
                    .blur(radius: 60)
                    .offset(CGSize(width: 90, height: -220))
            }
            .clipped()
    }
}

// MARK: - The LIVE mark

/// Realtime's own mark, distinct from Pro's aperture: a red LIVE tag.
/// `off` is still clearly red and readable — an outlined tag rather than a
/// greyed one — so it invites a tap instead of looking disabled.
struct LiveMark: View {
    var large = false
    var off = false
    var body: some View {
        HStack(spacing: large ? 7 : 5) {
            Circle().fill(off ? Color.red : .white).frame(width: large ? 9 : 6, height: large ? 9 : 6)
            Text(verbatim: "LIVE")
                .font(.system(size: large ? 16 : 12, weight: .heavy))
                .tracking(0.6)
        }
        .foregroundStyle(off ? Color.red : .white)
        .padding(.horizontal, large ? 12 : 8)
        .padding(.vertical, large ? 6 : 4)
        .background {
            RoundedRectangle(cornerRadius: 6)
                .fill(off ? Color.red.opacity(0.14) : Color.red)
        }
        .overlay {
            if off { RoundedRectangle(cornerRadius: 6).strokeBorder(Color.red, lineWidth: 1.5) }
        }
        .accessibilityLabel(Text("Live"))
    }
}

// MARK: - Record screen switch

/// Turns Realtime on or off for the next recording, starting from the mode
/// setting. Free users see their remaining minutes; when none are left, a tap
/// opens the Realtime paywall instead.
struct RealtimeRecordSwitch: View {
    @ObservedObject private var pro = ProEntitlement.shared
    @ObservedObject private var status = RealtimeStatus.shared
    @AppStorage(RealtimeSettings.uploadModeKey) private var modeRaw = ""
    @State private var on = RealtimeSettings.uploadMode.streams
    @State private var showPaywall = false
    @State private var showNoContacts = false
    @State private var showContactForm = false
    @State private var hasContacts = true

    var body: some View {
        if RealtimeSettings.isAvailable {
            VStack(spacing: 8) {
                // Same size and style as Home's "Show viewfinder" toggle:
                // label on the left, the LIVE tag where the switch sits.
                Button(action: tap) {
                    HStack {
                        Text(on ? LocalizedStringKey("Streaming live") : LocalizedStringKey("Stream live"))
                            .font(.system(size: 15, weight: .medium))
                            .foregroundStyle(.white)
                        Spacer(minLength: 8)
                        LiveMark(off: !on)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .frame(minHeight: 51)
                    .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .frame(maxWidth: 240)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityValue(Text(on ? "On" : "Off"))
                Group {
                    if pro.isRealtime {
                        Text(caption)
                    } else {
                        Button { showPaywall = true } label: {
                            Text(caption).foregroundStyle(.red)
                        }
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                // LIVE already on (from the mode setting) with nobody to
                // send the link to: keep it visible, not only in an alert.
                if on && !hasContacts {
                    Button { showContactForm = true } label: {
                        Label("No emergency contact will get the link · Add one", systemImage: "exclamationmark.triangle.fill")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(.yellow)
                    }
                }
            }
            .onAppear { sync(); hasContacts = !RealtimeSettings.contactsForLink.isEmpty }
            .onReceive(NotificationCenter.default.publisher(for: EmergencyContact.changedNotification)) { _ in
                hasContacts = !RealtimeSettings.contactsForLink.isEmpty
            }
            .sheet(isPresented: $showContactForm) { EmergencyContactForm() }
            .alert("Nobody will get your watch link", isPresented: $showNoContacts) {
                Button("Add an emergency contact") { showContactForm = true }
                Button("Stream anyway") { setOn(true) }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Realtime emails the link to your emergency contacts the moment you start. You haven't added a contact with an email address, so nobody would see the stream unless you share the link yourself.")
            }
            .onChange(of: modeRaw) { _, _ in sync() }
            .onChange(of: pro.isRealtime) { _, _ in sync() }
            .sheet(isPresented: $showPaywall) { RealtimePaywallView() }
        }
    }

    private var freeLeft: Int { Int(status.freeSecondsRemaining / 60) }

    private var caption: String {
        if pro.isRealtime { return String(localized: "Witness Realtime") }
        if freeLeft <= 0 { return String(localized: "Free minutes used · Get Realtime") }
        return String(localized: "\(freeLeft) free min left · What is Realtime?")
    }

    private func sync() {
        on = RealtimeSettings.uploadMode.streams && (pro.isRealtime || freeLeft > 0)
        RealtimeSettings.nextRecordingOverride = nil
    }

    private func tap() {
        if !pro.isRealtime && freeLeft <= 0 { showPaywall = true; return }
        // Turning it on with nobody to send the link to: say so first.
        if !on && RealtimeSettings.contactsForLink.isEmpty { showNoContacts = true; return }
        setOn(!on)
    }

    /// The switch and Settings ▸ "How recordings are sent" are one setting:
    /// turning LIVE on from cloud only makes it Realtime + cloud, turning it
    /// off makes it cloud only.
    private func setOn(_ value: Bool) {
        on = value
        let mode = RealtimeSettings.uploadMode
        if value && !mode.streams {
            modeRaw = RealtimeSettings.UploadMode.realtimeAndCloud.rawValue
        } else if !value && mode.streams {
            modeRaw = RealtimeSettings.UploadMode.cloudOnly.rawValue
        }
        RealtimeSettings.nextRecordingOverride = nil
    }
}

// MARK: - While recording

/// Small status line for the recording screen: live, behind, or stopped.
struct RealtimeRecordingBadge: View {
    @ObservedObject private var status = RealtimeStatus.shared
    var body: some View {
        if status.isLive {
            HStack(spacing: 6) {
                LiveMark()
                Circle().fill(color).frame(width: 7, height: 7)
                    .accessibilityLabel(Text(healthLabel))
            }
        } else if status.stoppedForQuota {
            Text("Free Realtime minutes used. Still recording.")
                .font(.caption2)
                .foregroundStyle(.white.opacity(0.7))
        }
    }
    private var color: Color {
        switch status.health { case .good: .green; case .slow: .yellow; case .backlog: .red }
    }
    private var healthLabel: String {
        switch status.health {
        case .good: String(localized: "Upload keeping up")
        case .slow: String(localized: "Upload a little behind")
        case .backlog: String(localized: "Poor connection, catching up")
        }
    }
}

// MARK: - Emergency contact form

/// A small pop-up form for adding one emergency contact, opened from the
/// Realtime settings and the record screen when nobody would get the link.
struct EmergencyContactForm: View {
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var email = ""
    @State private var phone = ""
    @State private var showQR = false

    /// Shown wherever a contact's email is added: Gmail and others file the
    /// alert under Updates/Promotions until the contact knows the sender.
    static var inboxTip: String {
        String(localized: "Ask your contacts to add live@witnesscamera.com to their contacts, so live alerts reach their main inbox right away.")
    }

    private var valid: Bool {
        !name.trimmingCharacters(in: .whitespaces).isEmpty && trimmedEmail.contains("@")
            && !trimmedEmail.hasPrefix("@") && !trimmedEmail.hasSuffix("@")
    }
    private var trimmedEmail: String { email.trimmingCharacters(in: .whitespaces) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $name)
                        .textContentType(.name)
                    TextField("Email", text: $email)
                        .keyboardType(.emailAddress)
                        .textContentType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Phone (optional)", text: $phone)
                        .keyboardType(.phonePad)
                        .textContentType(.telephoneNumber)
                } header: {
                    Label("Emergency contact", systemImage: "person.crop.circle.badge.plus")
                } footer: {
                    Text("They get an email with the watch link the moment you go live. \(Self.inboxTip)")
                }
                if ContactExchange.isAvailable {
                    Section {
                        Button { showQR = true } label: {
                            Label("Add by QR code instead", systemImage: "qrcode")
                        }
                    } footer: {
                        Text("With them next to you: one scan adds you to each other's emergency contacts.")
                    }
                }
            }
            .sheet(isPresented: $showQR) { MyContactCodeView() }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        var all = EmergencyContact.load()
                        all.append(EmergencyContact(id: UUID(), name: name.trimmingCharacters(in: .whitespaces),
                                                    email: trimmedEmail,
                                                    phone: phone.trimmingCharacters(in: .whitespaces)))
                        EmergencyContact.save(all)
                        dismiss()
                    }
                    .disabled(!valid)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

// MARK: - Settings

struct RealtimeSettingsSection: View {
    @ObservedObject private var pro = ProEntitlement.shared
    @ObservedObject private var status = RealtimeStatus.shared
    @AppStorage(RealtimeSettings.uploadModeKey) private var modeRaw = ""
    @AppStorage(RealtimeSettings.autoSendLinkKey) private var autoSend = true
    @AppStorage(RealtimeSettings.ProtectedMode.key) private var protectedOn = true
    @AppStorage(RealtimeSettings.ProtectedMode.lockedKey) private var protectedLocked = false
    @State private var showPaywall = false
    @State private var showStreams = false
    @State private var showContactForm = false
    @State private var hasContacts = !RealtimeSettings.contactsForLink.isEmpty

    private var mode: Binding<RealtimeSettings.UploadMode> {
        Binding(get: { RealtimeSettings.UploadMode(rawValue: modeRaw) ?? RealtimeSettings.uploadMode },
                set: { modeRaw = $0.rawValue })
    }

    var body: some View {
        if RealtimeSettings.isAvailable {
            Section {
                // First thing in the section: without a contact nobody gets
                // the watch link, so offer the form right here.
                if !hasContacts {
                    Button { showContactForm = true } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("Add an emergency contact", systemImage: "person.crop.circle.badge.plus")
                                .font(.body.weight(.semibold))
                            Text("Nobody will get the watch link when you go live, including from the Action button, until you add someone with an email address.")
                                .font(.footnote)
                                .foregroundStyle(.orange)
                        }
                    }
                    .sheet(isPresented: $showContactForm) { EmergencyContactForm() }
                }
                Picker(selection: mode) {
                    Text("Cloud only").tag(RealtimeSettings.UploadMode.cloudOnly)
                    Text("Realtime + cloud").tag(RealtimeSettings.UploadMode.realtimeAndCloud)
                    Text("Realtime only").tag(RealtimeSettings.UploadMode.realtimeOnly)
                } label: {
                    Text("How recordings are sent")
                }
                Button { showStreams = true } label: {
                    LabeledContent {
                        Text("\(SavedStreams.shared.all.count)")
                    } label: {
                        Label("Your live streams", systemImage: "play.rectangle.fill")
                    }
                }
                .sheet(isPresented: $showStreams) { PrivateLock { LiveStreamsView() } }
                Toggle(isOn: $autoSend) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Send the watch link to emergency contacts")
                        Text("Witness emails it the moment you start. The link carries the video's key, so it passes through our server for that email, never stored. For full privacy, turn this off and send links yourself from Live streams.")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                Toggle(isOn: Binding(get: { protectedOn || protectedLocked }, set: { protectedOn = $0 })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Protected mode")
                        Text(protectedLocked
                             ? "Locked on: you've made a protected recording."
                             : "Nobody can delete a stream for 24 hours, not even you. Once you record with it on, it stays on.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .disabled(protectedLocked)
                if !pro.isRealtime {
                    LabeledContent {
                        Text("\(Int(status.freeSecondsRemaining / 60)) of 10 min")
                    } label: {
                        Text("Free minutes this month")
                    }
                    Button { showPaywall = true } label: {
                        Label("Get Witness Realtime", systemImage: "dot.radiowaves.left.and.right")
                    }
                    // On the row itself: a sheet on a Form section is
                    // dropped, and the tap dismissed Settings instead.
                    .sheet(isPresented: $showPaywall) { RealtimePaywallView() }
                }
            } header: {
                Label("Witness Realtime", systemImage: "dot.radiowaves.left.and.right")
                    .onReceive(NotificationCenter.default.publisher(for: EmergencyContact.changedNotification)) { _ in
                        hasContacts = !RealtimeSettings.contactsForLink.isEmpty
                    }
            } footer: {
                Text(footer)
            }
        }
    }

    private var footer: String {
        switch mode.wrappedValue {
        case .cloudOnly:
            return String(localized: "Recordings upload to your cloud in 15-second pieces, as today. Recordings started from the Action button, widget or Siri still stream live while you have minutes.")
        case .realtimeAndCloud:
            return String(localized: "A live stream your contacts can watch, plus the full-quality copy in your cloud.")
        case .realtimeOnly:
            return String(localized: "Streams live without a cloud account. The stream is kept for 30 days and the recording stays in the app; use Evidence export to keep a permanent copy.")
        }
    }
}
