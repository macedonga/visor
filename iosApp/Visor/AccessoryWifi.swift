import AccessorySetupKit
import NetworkExtension
import UIKit
import VisorCore

/// The glasses' own network, joined as an accessory's: on iOS 18 the picker asks once for each pair's network, and later
/// imports join it without asking. Before iOS 18, without the entitlement, or when this fails, the import joins as before.
final class AccessoryWifiJoin: NSObject, AccessoryWifi {
    /// Whether this copy may join networks itself. A copy a person signs carries their account's provisioning profile,
    /// which grants Hotspot Configuration only to a paid account; the App Store's build carries no profile, and has it.
    static var entitled: Bool {
        guard let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision") else { return true }
        guard let data = try? Data(contentsOf: url),
              let start = data.range(of: Data("<?xml".utf8)),
              let end = data.range(of: Data("</plist>".utf8), in: start.lowerBound..<data.endIndex),
              let profile = try? PropertyListSerialization.propertyList(from: data.subdata(in: start.lowerBound..<end.upperBound), format: nil) as? [String: Any],
              let entitlements = profile["Entitlements"] as? [String: Any]
        else { return false }
        return entitlements["com.apple.developer.networking.HotspotConfiguration"] as? Bool == true
    }

    private var session: AnyObject?
    private var active = false
    private var waiting: [(Bool) -> Void] = []
    private var picking: (ssid: String, passphrase: String, reply: AccessoryReply)?

    func join(ssid: String, passphrase: String, name: String, ask: Bool, reply: AccessoryReply) {
        guard #available(iOS 18.0, *) else {
            reply.failed(why: "AccessorySetupKit needs iOS 18")
            return
        }
        DispatchQueue.main.async {
            self.whenActive { session in
                guard let session else {
                    reply.failed(why: "no accessory session")
                    return
                }
                if let accessory = session.accessories.first(where: { $0.ssid == ssid }) {
                    self.hotspot(accessory, passphrase: passphrase, reply: reply)
                    return
                }
                guard ask else {
                    reply.failed(why: "iOS does not keep this network yet")
                    return
                }
                let descriptor = ASDiscoveryDescriptor()
                descriptor.ssid = ssid
                self.picking = (ssid, passphrase, reply)
                session.showPicker(for: [ASPickerDisplayItem(name: name, productImage: glassesPicture(), descriptor: descriptor)]) { error in
                    if let error, let asked = self.picking {
                        self.picking = nil
                        asked.reply.failed(why: "picker: \(error.localizedDescription)")
                    }
                }
            }
        }
    }

    /// Runs [then] with the session once iOS has activated it, or with nil when it cannot.
    @available(iOS 18.0, *)
    private func whenActive(_ then: @escaping (ASAccessorySession?) -> Void) {
        if active, let session = session as? ASAccessorySession {
            then(session)
            return
        }
        waiting.append { ok in then(ok ? self.session as? ASAccessorySession : nil) }
        guard session == nil else { return }
        let made = ASAccessorySession()
        session = made
        made.activate(on: .main) { [weak self] event in self?.handle(event) }
    }

    @available(iOS 18.0, *)
    private func handle(_ event: ASAccessoryEvent) {
        switch event.eventType {
        case .activated:
            active = true
            let ready = waiting
            waiting = []
            ready.forEach { $0(true) }
        case .accessoryAdded:
            // The picker's choice; it comes before the picker goes.
            if let accessory = event.accessory, let asked = picking, accessory.ssid == asked.ssid {
                picking = nil
                hotspot(accessory, passphrase: asked.passphrase, reply: asked.reply)
            }
        case .pickerDidDismiss:
            if let asked = picking {
                picking = nil
                asked.reply.failed(why: "the picker closed with no choice")
            }
        case .invalidated:
            active = false
            session = nil
            let failed = waiting
            waiting = []
            failed.forEach { $0(false) }
            if let asked = picking {
                picking = nil
                asked.reply.failed(why: "the accessory session ended")
            }
        default:
            break
        }
    }

    @available(iOS 18.0, *)
    private func hotspot(_ accessory: ASAccessory, passphrase: String, reply: AccessoryReply) {
        NEHotspotConfigurationManager.shared.joinAccessoryHotspot(accessory, passphrase: passphrase) { error in
            DispatchQueue.main.async {
                // On the network already counts as joined.
                if let error = error as NSError?, !(error.domain == NEHotspotConfigurationErrorDomain && error.code == NEHotspotConfigurationError.alreadyAssociated.rawValue) {
                    reply.failed(why: "\(error.domain) \(error.code)")
                } else {
                    reply.joined()
                }
            }
        }
    }
}

/// A plain drawing of a pair of glasses, for the picker.
private func glassesPicture() -> UIImage {
    let symbol = UIImage(systemName: "eyeglasses", withConfiguration: UIImage.SymbolConfiguration(pointSize: 160, weight: .light))
    return symbol?.withTintColor(.systemGray, renderingMode: .alwaysOriginal) ?? UIImage()
}
