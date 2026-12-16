import UserNotifications

/// Opens the sealed watch link in a "someone is streaming to you" push and
/// puts the sender's name on the alert. If the box can't be opened, the
/// generic alert from the relay is shown as it came.
final class NotificationService: UNNotificationServiceExtension {
    private var handler: ((UNNotificationContent) -> Void)?
    private var content: UNMutableNotificationContent?

    override func didReceive(_ request: UNNotificationRequest,
                             withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        handler = contentHandler
        let content = (request.content.mutableCopy() as? UNMutableNotificationContent) ?? UNMutableNotificationContent()
        self.content = content
        if let sealed = content.userInfo["w"] as? String,
           let stream = content.userInfo["s"] as? String,
           let handle = PushBox.handle,
           let msg = PushBox.open(sealed, handle: handle),
           // The link inside must be for the stream the relay said it was.
           let url = URL(string: msg.l), url.path == "/live/\(stream)" {
            content.title = msg.n
            content.userInfo["link"] = msg.l
        } else if content.userInfo["t"] as? String == "test",
                  let sealed = content.userInfo["w"] as? String,
                  let handle = PushBox.handle,
                  let msg = PushBox.open(sealed, handle: handle) {
            // A test alert from a contact: just their name, nothing to open.
            content.title = msg.n
        }
        content.userInfo["w"] = nil
        contentHandler(content)
    }

    override func serviceExtensionTimeWillExpire() {
        if let handler, let content { handler(content) }
    }
}
