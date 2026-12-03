// mobideck-sysext: activates the "MobiDeck Camera" system extension embedded in the app bundle it
// lives in (`<App>.app/Contents/MacOS/mobideck-sysext`). A port of
// mac-camera/MobiDeckCamera/ExtensionManager.swift as a one-shot command-line helper, so the JVM app
// needs no native binding: :desktop:server `MacSystemExtensionActivator` runs it and parses its answer.
//
//   mobideck-sysext check      bundle + signature preflight only; never talks to sysextd
//   mobideck-sysext status     OSSystemExtensionRequest.propertiesRequest  (after the preflight)
//   mobideck-sysext activate   OSSystemExtensionRequest.activationRequest  (after the preflight)
//   mobideck-sysext --self-test  pure checks (version order, JSON), no OS calls
//
// Every answer is ONE JSON line on stdout: {"state":"…","code":"…","detail":"…"} and exit 0
// (usage errors: exit 2). States: ready, active, needs-approval, not-installed, restart-required,
// unsupported, failed. Codes say why (see `Code`); :desktop:server turns them into user-facing text.
//
// Safety: `status` / `activate` submit nothing unless the preflight passes, i.e. the helper is signed
// by a team (not ad hoc) and carries com.apple.developer.system-extension.install. With
// MOBIDECK_SYSEXT_DRY_RUN=1 they stop right after the preflight (structure checks on a dev Mac).
// `activate` returns as soon as macOS asks for the user's approval: the request carries on in
// sysextd, and the app re-checks with `status`.
//
// Build: scripts/mac/embed-camera-extension.sh (swiftc -O -swift-version 5, deployment target 13.0).

import Foundation
import Security
import SystemExtensions

// MARK: - Answers (pure)

enum Code: String {
    case adhocSignature = "adhoc-signature"
    case missingEntitlement = "missing-entitlement"
    case noExtension = "no-extension"
    case notInBundle = "not-in-bundle"
    case dryRun = "dry-run"
    case notInApplications = "not-in-applications"
    case extensionNotFound = "extension-not-found"
    case signatureInvalid = "signature-invalid"
    case validationFailed = "validation-failed"
    case forbiddenByPolicy = "forbidden-by-policy"
    case authorizationRequired = "authorization-required"
    case canceled = "canceled"
    case keptNewer = "kept-newer"
    case timeout = "timeout"
    case error = "error"
}

struct Reply {
    let state: String
    var code: Code? = nil
    var detail: String? = nil

    var json: String {
        var fields = ["\"state\":\(jsonString(state))"]
        if let code { fields.append("\"code\":\(jsonString(code.rawValue))") }
        if let detail { fields.append("\"detail\":\(jsonString(detail))") }
        return "{" + fields.joined(separator: ",") + "}"
    }
}

func jsonString(_ value: String) -> String {
    var out = "\""
    for scalar in value.unicodeScalars {
        switch scalar {
        case "\"": out += "\\\""
        case "\\": out += "\\\\"
        case "\n": out += "\\n"
        case "\r": out += "\\r"
        case "\t": out += "\\t"
        default:
            if scalar.value < 0x20 { out += String(format: "\\u%04x", scalar.value) } else { out.unicodeScalars.append(scalar) }
        }
    }
    return out + "\""
}

/// Dot-separated numeric versions ("1.10" > "1.9"); missing parts are 0, non-numeric parts compare as 0.
func compareVersions(_ a: String, _ b: String) -> Int {
    let left = a.split(separator: ".").map { Int($0) ?? 0 }
    let right = b.split(separator: ".").map { Int($0) ?? 0 }
    for i in 0..<max(left.count, right.count) {
        let l = i < left.count ? left[i] : 0
        let r = i < right.count ? right[i] : 0
        if l != r { return l < r ? -1 : 1 }
    }
    return 0
}

/// Replacement policy when another app (e.g. the Electron-era "MobiDeck Camera" host) already
/// installed the same extension: replace it unless the installed one is strictly newer
/// (CFBundleVersion first, then CFBundleShortVersionString). Never downgrade the user's camera.
func shouldReplace(existingBuild: String, existingShort: String, incomingBuild: String, incomingShort: String) -> Bool {
    let build = compareVersions(existingBuild, incomingBuild)
    if build != 0 { return build < 0 }
    return compareVersions(existingShort, incomingShort) <= 0
}

func errorCode(_ code: Int) -> Code {
    switch code {
    case OSSystemExtensionError.Code.missingEntitlement.rawValue: return .missingEntitlement
    case OSSystemExtensionError.Code.unsupportedParentBundleLocation.rawValue: return .notInApplications
    case OSSystemExtensionError.Code.extensionNotFound.rawValue: return .extensionNotFound
    case OSSystemExtensionError.Code.codeSignatureInvalid.rawValue: return .signatureInvalid
    case OSSystemExtensionError.Code.validationFailed.rawValue: return .validationFailed
    case OSSystemExtensionError.Code.forbiddenBySystemPolicy.rawValue: return .forbiddenByPolicy
    case OSSystemExtensionError.Code.authorizationRequired.rawValue: return .authorizationRequired
    case OSSystemExtensionError.Code.requestCanceled.rawValue: return .canceled
    default: return .error
    }
}

// MARK: - Preflight (reads the bundle and this process's own signature; no request)

let installEntitlement = "com.apple.developer.system-extension.install"

struct Preflight {
    let extensionId: String?
    let failure: Reply?
}

func embeddedExtensionId(in app: URL) -> String? {
    let folder = app.appendingPathComponent("Contents/Library/SystemExtensions", isDirectory: true)
    let items = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
    let extensions = items.filter { $0.pathExtension == "systemextension" }
    guard extensions.count == 1, let bundle = Bundle(url: extensions[0]) else { return nil }
    return bundle.bundleIdentifier
}

func ownSigning() -> (team: String?, entitled: Bool) {
    var code: SecCode?
    guard SecCodeCopySelf([], &code) == errSecSuccess, let code else { return (nil, false) }
    var staticCode: SecStaticCode?
    guard SecCodeCopyStaticCode(code, [], &staticCode) == errSecSuccess, let staticCode else { return (nil, false) }
    var info: CFDictionary?
    guard SecCodeCopySigningInformation(staticCode, SecCSFlags(rawValue: kSecCSSigningInformation), &info) == errSecSuccess,
          let dict = info as? [String: Any] else { return (nil, false) }
    let team = dict[kSecCodeInfoTeamIdentifier as String] as? String
    let entitlements = dict[kSecCodeInfoEntitlementsDict as String] as? [String: Any]
    return (team, (entitlements?[installEntitlement] as? Bool) == true)
}

func preflight() -> Preflight {
    let app = Bundle.main.bundleURL
    guard app.pathExtension == "app" else {
        return Preflight(extensionId: nil, failure: Reply(state: "unsupported", code: .notInBundle, detail: app.path))
    }
    guard let id = embeddedExtensionId(in: app) else {
        return Preflight(extensionId: nil, failure: Reply(state: "unsupported", code: .noExtension))
    }
    let signing = ownSigning()
    guard let team = signing.team, !team.isEmpty else {
        return Preflight(extensionId: id, failure: Reply(state: "unsupported", code: .adhocSignature))
    }
    guard signing.entitled else {
        return Preflight(extensionId: id, failure: Reply(state: "unsupported", code: .missingEntitlement, detail: team))
    }
    return Preflight(extensionId: id, failure: nil)
}

// MARK: - The request (ExtensionManager.swift, one shot)

func finish(_ reply: Reply) -> Never {
    print(reply.json)
    fflush(stdout)
    exit(0)
}

final class OneShot: NSObject, OSSystemExtensionRequestDelegate {
    private let activating: Bool
    private var keptVersion: String?

    init(activating: Bool) { self.activating = activating }

    func request(_ request: OSSystemExtensionRequest,
                 actionForReplacingExtension existing: OSSystemExtensionProperties,
                 withExtension ext: OSSystemExtensionProperties) -> OSSystemExtensionRequest.ReplacementAction {
        if shouldReplace(existingBuild: existing.bundleVersion, existingShort: existing.bundleShortVersion,
                         incomingBuild: ext.bundleVersion, incomingShort: ext.bundleShortVersion) {
            return .replace
        }
        keptVersion = existing.bundleShortVersion
        return .cancel
    }

    func requestNeedsUserApproval(_ request: OSSystemExtensionRequest) {
        finish(Reply(state: "needs-approval"))
    }

    func request(_ request: OSSystemExtensionRequest, didFinishWithResult result: OSSystemExtensionRequest.Result) {
        finish(Reply(state: result == .willCompleteAfterReboot ? "restart-required" : "active"))
    }

    func request(_ request: OSSystemExtensionRequest, didFailWithError error: Error) {
        let nsError = error as NSError
        let code = nsError.domain == OSSystemExtensionErrorDomain ? errorCode(nsError.code) : .error
        if let keptVersion, code == .canceled {
            finish(Reply(state: "failed", code: .keptNewer, detail: keptVersion))
        }
        if !activating {
            // ExtensionManager.swift: a failed query means "not installed", except a build that may not ask at all.
            if code == .missingEntitlement { finish(Reply(state: "unsupported", code: code)) }
            finish(Reply(state: "not-installed", code: code == .extensionNotFound ? nil : code, detail: nsError.localizedDescription))
        }
        finish(Reply(state: "failed", code: code, detail: nsError.localizedDescription))
    }

    func request(_ request: OSSystemExtensionRequest, foundProperties properties: [OSSystemExtensionProperties]) {
        let live = properties.filter { !$0.isUninstalling }
        if live.contains(where: { $0.isEnabled }) { finish(Reply(state: "active")) }
        if live.contains(where: { $0.isAwaitingUserApproval }) { finish(Reply(state: "needs-approval")) }
        finish(Reply(state: "not-installed"))
    }
}

// MARK: - Self-test (no OS calls)

func selfTest() -> Bool {
    var failures: [String] = []
    func expect(_ ok: Bool, _ what: String) { if !ok { failures.append(what) } }
    expect(compareVersions("1.10", "1.9") == 1, "1.10 > 1.9")
    expect(compareVersions("1", "1.0.0") == 0, "1 == 1.0.0")
    expect(compareVersions("2", "10") == -1, "2 < 10")
    expect(shouldReplace(existingBuild: "1", existingShort: "1.0", incomingBuild: "2", incomingShort: "1.0"), "newer build replaces")
    expect(shouldReplace(existingBuild: "3", existingShort: "1.0", incomingBuild: "3", incomingShort: "1.0"), "same version replaces")
    expect(!shouldReplace(existingBuild: "5", existingShort: "1.2", incomingBuild: "4", incomingShort: "1.3"), "never downgrade the build")
    expect(!shouldReplace(existingBuild: "4", existingShort: "1.3", incomingBuild: "4", incomingShort: "1.2"), "same build, older short version")
    expect(Reply(state: "failed", code: .error, detail: "a \"b\"\n").json == #"{"state":"failed","code":"error","detail":"a \"b\"\n"}"#, "json escaping")
    expect(Reply(state: "active").json == #"{"state":"active"}"#, "json minimal")
    expect(errorCode(OSSystemExtensionError.Code.unsupportedParentBundleLocation.rawValue) == .notInApplications, "error mapping")
    failures.forEach { FileHandle.standardError.write("self-test failed: \($0)\n".data(using: .utf8)!) }
    return failures.isEmpty
}

// MARK: - main

let args = CommandLine.arguments.dropFirst()
let dryRun = ProcessInfo.processInfo.environment["MOBIDECK_SYSEXT_DRY_RUN"] == "1"

switch args.first {
case "--self-test":
    let ok = selfTest()
    print(ok ? "self-test ok" : "self-test FAILED")
    exit(ok ? 0 : 1)
case "check":
    let check = preflight()
    finish(check.failure ?? Reply(state: "ready", detail: check.extensionId))
case "status", "activate":
    let activating = args.first == "activate"
    let check = preflight()
    if let failure = check.failure { finish(failure) }
    if dryRun { finish(Reply(state: "unsupported", code: .dryRun, detail: check.extensionId)) }
    let id = check.extensionId!
    let request = activating
        ? OSSystemExtensionRequest.activationRequest(forExtensionWithIdentifier: id, queue: .main)
        : OSSystemExtensionRequest.propertiesRequest(forExtensionWithIdentifier: id, queue: .main)
    let delegate = OneShot(activating: activating)
    request.delegate = delegate
    OSSystemExtensionManager.shared.submitRequest(request)
    DispatchQueue.main.asyncAfter(deadline: .now() + (activating ? 120 : 15)) {
        finish(Reply(state: activating ? "failed" : "not-installed", code: .timeout))
    }
    withExtendedLifetime(delegate) { dispatchMain() }
default:
    FileHandle.standardError.write("usage: mobideck-sysext check | status | activate | --self-test\n".data(using: .utf8)!)
    exit(2)
}
