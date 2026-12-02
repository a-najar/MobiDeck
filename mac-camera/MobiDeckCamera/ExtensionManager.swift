import Foundation
import SystemExtensions

/// Installs, uninstalls and reports the state of the embedded camera system extension.
final class ExtensionManager: NSObject, ObservableObject {
    static let extensionIdentifier = "dev.youdroid.mobideck.camera.extension"

    enum Status: Equatable {
        case checking
        case notInstalled
        case needsApproval
        case active
        case willCompleteAfterReboot
        case failed(String)

        var title: String {
            switch self {
            case .checking: return "Checking…"
            case .notInstalled: return "Not installed"
            case .needsApproval: return "Needs approval"
            case .active: return "Active"
            case .willCompleteAfterReboot: return "Restart required"
            case .failed: return "Error"
            }
        }

        var detail: String {
            switch self {
            case .checking:
                return "Looking for the MobiDeck camera extension."
            case .notInstalled:
                return "Click “Install camera” to add “MobiDeck Camera” to your Mac."
            case .needsApproval:
                return "Open System Settings → General → Login Items & Extensions → Camera Extensions and allow MobiDeck Camera."
            case .active:
                return "“MobiDeck Camera” is available in FaceTime, Zoom, Meet, Photo Booth and other video apps."
            case .willCompleteAfterReboot:
                return "Restart your Mac to finish the change."
            case .failed(let message):
                return message
            }
        }
    }

    private enum Action { case activate, deactivate, query }

    @Published private(set) var status: Status = .checking
    @Published private(set) var busy = false

    private var pending: [ObjectIdentifier: Action] = [:]

    func refresh() {
        submit(OSSystemExtensionRequest.propertiesRequest(forExtensionWithIdentifier: Self.extensionIdentifier, queue: .main),
               as: .query)
    }

    func install() {
        submit(OSSystemExtensionRequest.activationRequest(forExtensionWithIdentifier: Self.extensionIdentifier, queue: .main),
               as: .activate)
    }

    func uninstall() {
        submit(OSSystemExtensionRequest.deactivationRequest(forExtensionWithIdentifier: Self.extensionIdentifier, queue: .main),
               as: .deactivate)
    }

    private func submit(_ request: OSSystemExtensionRequest, as action: Action) {
        if action != .query { busy = true }
        request.delegate = self
        pending[ObjectIdentifier(request)] = action
        OSSystemExtensionManager.shared.submitRequest(request)
    }

    private func finish(_ request: OSSystemExtensionRequest) -> Action? {
        let action = pending.removeValue(forKey: ObjectIdentifier(request))
        if action != .query { busy = pending.values.contains { $0 != .query } }
        return action
    }
}

extension ExtensionManager: OSSystemExtensionRequestDelegate {
    func request(_ request: OSSystemExtensionRequest,
                 actionForReplacingExtension existing: OSSystemExtensionProperties,
                 withExtension ext: OSSystemExtensionProperties) -> OSSystemExtensionRequest.ReplacementAction {
        .replace
    }

    func requestNeedsUserApproval(_ request: OSSystemExtensionRequest) {
        status = .needsApproval
    }

    func request(_ request: OSSystemExtensionRequest, didFinishWithResult result: OSSystemExtensionRequest.Result) {
        let action = finish(request)
        if result == .willCompleteAfterReboot {
            status = .willCompleteAfterReboot
            return
        }
        switch action {
        case .activate: status = .active
        case .deactivate: status = .notInstalled
        default: break
        }
    }

    func request(_ request: OSSystemExtensionRequest, didFailWithError error: Error) {
        let action = finish(request)
        let nsError = error as NSError
        if action == .query {
            status = .notInstalled
            return
        }
        if nsError.domain == OSSystemExtensionErrorDomain,
           nsError.code == OSSystemExtensionError.Code.extensionNotFound.rawValue, action == .deactivate {
            status = .notInstalled
            return
        }
        var message = error.localizedDescription
        if nsError.domain == OSSystemExtensionErrorDomain,
           nsError.code == OSSystemExtensionError.Code.unsupportedParentBundleLocation.rawValue {
            message = "Move “MobiDeck Camera” to the Applications folder, open it from there, and try again."
        }
        status = .failed(message)
    }

    func request(_ request: OSSystemExtensionRequest, foundProperties properties: [OSSystemExtensionProperties]) {
        _ = finish(request)
        let live = properties.filter { !$0.isUninstalling }
        if live.contains(where: { $0.isEnabled }) {
            status = .active
        } else if live.contains(where: { $0.isAwaitingUserApproval }) {
            status = .needsApproval
        } else {
            status = .notInstalled
        }
    }
}
