import AVFoundation
import CoreImage.CIFilterBuiltins
import SwiftUI

// Screens for adding each other as emergency contacts by QR code
// (see ContactExchange for how the exchange works).

// MARK: - Your code

/// Shows your contact card as a QR code and waits for the person who scans
/// it to send theirs back.
struct MyContactCodeView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var card = ContactExchange.myCard
    @State private var includePhone = ContactExchange.includePhone
    @State private var editing = ContactExchange.myCard?.isValid != true
    @State private var offer: ContactExchange.Offer?
    @State private var reply: ContactExchange.Card?
    @State private var showScanner = false
    @State private var note: String?

    var body: some View {
        NavigationStack {
            Group {
                if editing {
                    MyCardForm(card: $card, includePhone: $includePhone) {
                        save()
                        editing = false
                    }
                } else {
                    codeScreen
                }
            }
            .navigationTitle(editing ? String(localized: "Your contact card") : String(localized: "Add by QR code"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
            }
            .sheet(isPresented: $showScanner) { ContactScannerSheet() }
            .alert(reply.map { String(localized: "\($0.name) wants to be your contact") } ?? "",
                   isPresented: Binding(get: { reply != nil }, set: { if !$0 { reply = nil } }),
                   presenting: reply) { r in
                Button("Add \(r.name)") {
                    ContactExchange.add(r)
                    note = String(localized: "\(r.name) added to your emergency contacts")
                    reply = nil
                }
                Button("Not now", role: .cancel) { reply = nil }
            } message: { r in
                Text("\(r.email)\n\nYou scanned each other. Add them back so they get your live links and footage too?")
            }
        }
    }

    private var codeScreen: some View {
        ScrollView {
            VStack(spacing: 18) {
                if let offer, let image = QRCode.image(for: offer.url.absoluteString) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: 260)
                        .padding(14)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 18))
                        .accessibilityLabel("Your contact QR code")
                } else {
                    Text("Contact codes need the Witness relay, which isn't set up in this build.")
                        .foregroundStyle(.secondary)
                }

                if let shared = ContactExchange.sharedCard {
                    VStack(spacing: 2) {
                        Text(shared.name).font(.headline)
                        Text(shared.email).foregroundStyle(.secondary)
                        if let phone = shared.phone { Text(phone).foregroundStyle(.secondary) }
                    }
                }

                if !(card?.phone ?? "").isEmpty {
                    Toggle("Include my phone number", isOn: $includePhone)
                        .onChange(of: includePhone) { _, on in
                            ContactExchange.includePhone = on
                            refreshOffer()
                        }
                        .padding(.horizontal, 4)
                }

                if let note {
                    Label(note, systemImage: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                        .font(.subheadline.weight(.semibold))
                } else {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text("Waiting for a scan…").foregroundStyle(.secondary)
                    }
                }

                Text("Protect each other: you'll each get an instant alert if the other goes live.")
                    .font(.footnote.weight(.semibold))
                    .multilineTextAlignment(.center)
                Text("Ask them to scan this with the Witness app or their phone's camera. You'll each confirm before anyone is added.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)

                VStack(spacing: 10) {
                    Button { showScanner = true } label: {
                        Label("Scan their code instead", systemImage: "qrcode.viewfinder")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)

                    if let offer {
                        ShareLink(item: offer.url) {
                            Label("Share as a link", systemImage: "square.and.arrow.up")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.large)
                    }

                    Button("Edit my details") { editing = true }
                        .font(.subheadline)
                        .padding(.top, 4)
                }
            }
            .padding(20)
        }
        .onAppear { if offer == nil { refreshOffer() } }
        // Showing your code makes you someone's emergency contact: set up
        // in-app live alerts first so the code can carry them.
        .task {
            guard !PushRegistry.shared.isRegistered else { return }
            await PushRegistry.shared.ensureRegistered()
            if PushRegistry.shared.isRegistered, !editing { refreshOffer() }
        }
        // Checks for a reply while the code is on screen. A link shared by
        // message can be answered later: the code stays valid for its reply
        // as long as this screen is open, then a new one is made.
        .task(id: offer?.code) {
            guard let current = offer else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(2))
                if let card = try? await ContactExchange.fetchReply(current) {
                    reply = card
                    note = nil
                    refreshOffer()   // one reply per code: ready for the next person
                    return
                }
            }
        }
    }

    private func save() {
        ContactExchange.myCard = card
        ContactExchange.includePhone = includePhone
        refreshOffer()
    }

    private func refreshOffer() {
        offer = ContactExchange.sharedCard.flatMap(ContactExchange.makeOffer(for:))
    }
}

/// Your own name, email and (optionally) phone number, as shared on your code.
private struct MyCardForm: View {
    @Binding var card: ContactExchange.Card?
    @Binding var includePhone: Bool
    var onDone: () -> Void

    @State private var name = ""
    @State private var email = ""
    @State private var phone = ""

    private var draft: ContactExchange.Card {
        ContactExchange.Card(name: name.trimmingCharacters(in: .whitespaces),
                             email: email.trimmingCharacters(in: .whitespaces),
                             phone: phone.trimmingCharacters(in: .whitespaces).isEmpty ? nil : phone.trimmingCharacters(in: .whitespaces))
    }

    var body: some View {
        Form {
            Section {
                TextField("Your name", text: $name)
                    .textContentType(.name)
                TextField("Your email", text: $email)
                    .keyboardType(.emailAddress)
                    .textContentType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                TextField("Your phone (optional)", text: $phone)
                    .keyboardType(.phonePad)
                    .textContentType(.telephoneNumber)
                if !phone.trimmingCharacters(in: .whitespaces).isEmpty {
                    Toggle("Include my phone number", isOn: $includePhone)
                }
            } footer: {
                Text("This is what people get when they scan your code. Your email is where their live links and footage reach you. Your phone number is only shared if you switch it on, for location texts.")
            }
            Section {
                Button("Show my code") {
                    card = draft
                    onDone()
                }
                .disabled(!draft.isValid)
            }
        }
        .onAppear {
            name = card?.name ?? ""
            email = card?.email ?? ""
            phone = card?.phone ?? ""
        }
    }
}

// MARK: - Scanning someone's code

struct ContactScannerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var scanned: ContactExchange.Incoming?
    @State private var problem: String?
    @State private var denied = false

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if denied {
                    VStack(spacing: 12) {
                        Text("Camera access is off")
                            .font(.headline)
                        Text("Turn it on in Settings to scan contact codes, or ask them to share their code as a link.")
                            .multilineTextAlignment(.center)
                            .foregroundStyle(.secondary)
                        Button("Open Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                    }
                    .padding(30)
                } else if scanned == nil {
                    QRScannerView { text in
                        guard scanned == nil else { return }
                        if let url = URL(string: text), let incoming = ContactExchange.Incoming(url) {
                            scanned = incoming
                        } else {
                            problem = String(localized: "That isn't a Witness contact code.")
                        }
                    }
                    .ignoresSafeArea()
                    VStack {
                        Spacer()
                        RoundedRectangle(cornerRadius: 24)
                            .stroke(.white, lineWidth: 3)
                            .frame(width: 250, height: 250)
                        Spacer()
                        Text(problem ?? String(localized: "Point at the code on their Witness screen"))
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 16).padding(.vertical, 10)
                            .background(.ultraThinMaterial, in: Capsule())
                            .padding(.bottom, 40)
                    }
                }
                if let scanned {
                    AddScannedContactView(incoming: scanned) { dismiss() }
                }
            }
            .navigationTitle("Scan a contact")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
        .preferredColorScheme(.dark)
        .task {
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .notDetermined: denied = !(await AVCaptureDevice.requestAccess(for: .video))
            case .authorized: denied = false
            default: denied = true
            }
        }
    }
}

// MARK: - Adding a scanned contact

/// Shown after scanning a code in the app, or when a contact link opens
/// Witness from the Camera app or a message.
struct AddScannedContactView: View {
    let incoming: ContactExchange.Incoming
    var onFinish: () -> Void

    @State private var sendMine = true
    @State private var myName = ContactExchange.myCard?.name ?? ""
    @State private var myEmail = ContactExchange.myCard?.email ?? ""
    @State private var myPhone = ContactExchange.myCard?.phone ?? ""
    @State private var includePhone = ContactExchange.includePhone
    @State private var working = false
    @State private var done: String?
    @State private var sendFailed = false

    private var card: ContactExchange.Card { incoming.card }
    private var existing: Bool {
        EmergencyContact.load().contains { $0.email?.lowercased() == card.email.lowercased() }
    }
    private var needsMyCard: Bool { ContactExchange.myCard?.isValid != true }
    private var myDraft: ContactExchange.Card {
        ContactExchange.Card(name: myName.trimmingCharacters(in: .whitespaces),
                             email: myEmail.trimmingCharacters(in: .whitespaces),
                             phone: myPhone.trimmingCharacters(in: .whitespaces).isEmpty ? nil : myPhone.trimmingCharacters(in: .whitespaces))
    }

    var body: some View {
        Form {
            Section {
                VStack(spacing: 8) {
                    Text(card.initials)
                        .font(.title2.weight(.semibold))
                        .frame(width: 64, height: 64)
                        .background(Color(white: 0.3), in: Circle())
                    Text(card.name).font(.title3.weight(.semibold))
                    Text(card.email).foregroundStyle(.secondary)
                    if let phone = card.phone { Text(phone).foregroundStyle(.secondary) }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
            } footer: {
                if done == nil {
                    Text(existing
                         ? String(localized: "Already in your emergency contacts. Adding updates their details.")
                         : String(localized: "\(card.name) will get your live links and footage when you record."))
                }
            }

            if let done {
                Section {
                    Label(done, systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                    if sendFailed {
                        Text("Your details couldn't be sent. Ask \(card.name) to scan your code instead.")
                            .foregroundStyle(.orange)
                    }
                    Button("Done", action: onFinish)
                }
            } else {
                Section {
                    Toggle("Send \(card.name) my details too", isOn: $sendMine)
                    if sendMine && needsMyCard {
                        TextField("Your name", text: $myName).textContentType(.name)
                        TextField("Your email", text: $myEmail)
                            .keyboardType(.emailAddress)
                            .textContentType(.emailAddress)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        TextField("Your phone (optional)", text: $myPhone)
                            .keyboardType(.phonePad)
                    }
                    if sendMine && !myPhone.trimmingCharacters(in: .whitespaces).isEmpty {
                        Toggle("Include my phone number", isOn: $includePhone)
                    }
                } footer: {
                    if sendMine {
                        Text("\(card.name) is asked on their screen whether to add you back. Your details are encrypted on the way and deleted from our server within 10 minutes.")
                    }
                }

                Section {
                    Button {
                        Task { await add() }
                    } label: {
                        HStack {
                            Text(existing ? String(localized: "Update contact") : String(localized: "Add contact"))
                                .fontWeight(.semibold)
                            if working { Spacer(); ProgressView() }
                        }
                    }
                    .disabled(working || (sendMine && !myDraft.isValid))
                    Button("Cancel", action: onFinish)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(Color.black)
    }

    private func add() async {
        working = true
        let result = ContactExchange.add(card)
        var sent = false
        if sendMine {
            if needsMyCard { ContactExchange.myCard = myDraft }
            ContactExchange.includePhone = includePhone
            if !PushRegistry.shared.isRegistered { await PushRegistry.shared.ensureRegistered() }
            if let mine = ContactExchange.sharedCard {
                sent = (try? await ContactExchange.sendReply(mine, to: incoming)) != nil
                sendFailed = !sent
            }
        }
        working = false
        let base = result == .added
            ? String(localized: "\(card.name) added to your emergency contacts")
            : String(localized: "\(card.name)'s details updated")
        done = sent ? base + "\n" + String(localized: "They'll be asked to add you back.") : base
    }
}

// MARK: - Camera and QR helpers

/// A camera view that reports the first QR codes it sees.
private struct QRScannerView: UIViewRepresentable {
    var onCode: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        let session = AVCaptureSession()
        context.coordinator.session = session
        if let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
           let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) {
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            if session.canAddOutput(output) {
                session.addOutput(output)
                output.setMetadataObjectsDelegate(context.coordinator, queue: .main)
                output.metadataObjectTypes = [.qr]
            }
        }
        view.previewLayer.session = session
        view.previewLayer.videoGravity = .resizeAspectFill
        DispatchQueue.global(qos: .userInitiated).async { session.startRunning() }
        return view
    }

    func updateUIView(_ uiView: PreviewView, context: Context) {}

    static func dismantleUIView(_ uiView: PreviewView, coordinator: Coordinator) {
        let session = coordinator.session
        DispatchQueue.global(qos: .userInitiated).async { session?.stopRunning() }
    }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        var onCode: (String) -> Void
        var session: AVCaptureSession?
        private var last: String?
        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject],
                            from connection: AVCaptureConnection) {
            guard let text = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue,
                  text != last else { return }
            last = text
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            onCode(text)
        }
    }

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }
}

enum QRCode {
    static func image(for text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}
