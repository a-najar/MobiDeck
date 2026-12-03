// mobideck-login-helper: start at login for the MobiDeck desktop app (phase 6 LOGIN-SWITCH).
//
// The JVM app cannot call ServiceManagement, so it runs this tiny CLI, embedded at
// <App>.app/Contents/MacOS/mobideck-login-helper by scripts/mac/embed-login-helper.sh. Living in
// Contents/MacOS makes Bundle.main the app itself, so SMAppService finds the app's LaunchAgent plist
// (Contents/Library/LaunchAgents/<plist>) and attributes the login item to the app.
//
// Kotlin side: desktop/server/.../settings/SmAppServiceLoginItem.kt (it parses what this prints).
//
//   mobideck-login-helper status <plist>       prints enabled | notRegistered | requiresApproval | notFound
//   mobideck-login-helper register <plist>     registers the agent (exit 1 + message on stderr when refused)
//   mobideck-login-helper unregister <plist>   unregisters it (also fine when it was not registered)
//   mobideck-login-helper open-settings        opens System Settings > General > Login Items
//   mobideck-login-helper launch [app args…]   the agent's program: asks LaunchServices to open the app
//                                              (in the background, with the arguments, e.g. --at-login)
//                                              and exits. The app is then not a process of the launchd
//                                              job, so unregistering the job never terminates it, and
//                                              a running app is not started twice.
//   mobideck-login-helper legacy-status        SMAppService.mainApp's status (the Electron app registered
//                                              "open at login" that way under the stable bundle ID)
//   mobideck-login-helper legacy-unregister    removes that .mainApp login item (fine when there is none)
//   mobideck-login-helper --help               this text (touches nothing)
//
// Exit codes: 0 ok, 1 refused by macOS, 64 usage, 69 macOS older than 13.

import AppKit
import Foundation
import ServiceManagement

let usage = """
usage: mobideck-login-helper status|register|unregister <plist-name>
       mobideck-login-helper launch [app arguments…]
       mobideck-login-helper legacy-status|legacy-unregister
       mobideck-login-helper open-settings
"""

func fail(_ message: String, _ code: Int32) -> Never {
    FileHandle.standardError.write((message + "\n").data(using: .utf8)!)
    exit(code)
}

let args = Array(CommandLine.arguments.dropFirst())
guard let command = args.first, command != "--help", command != "-h" else {
    print(usage)
    exit(args.isEmpty ? 64 : 0)
}

@available(macOS 13.0, *)
func word(_ status: SMAppService.Status) -> String {
    switch status {
    case .enabled: return "enabled"
    case .requiresApproval: return "requiresApproval"
    case .notFound: return "notFound"
    case .notRegistered: return "notRegistered"
    @unknown default: return "notRegistered"
    }
}

@available(macOS 13.0, *)
func agent() -> SMAppService {
    guard args.count == 2, !args[1].isEmpty, !args[1].contains("/") else { fail(usage, 64) }
    return SMAppService.agent(plistName: args[1])
}

/// Opens the enclosing app through LaunchServices (not as a child of this process) and waits until it
/// has started. Refuses when this helper is not inside an .app (a build folder): nothing is opened.
func launchApp(_ arguments: [String]) -> Never {
    let app = Bundle.main.bundleURL
    guard app.pathExtension == "app" else { fail("launch: not inside an app bundle (\(app.path))", 64) }
    let configuration = NSWorkspace.OpenConfiguration()
    configuration.arguments = arguments
    configuration.activates = false
    configuration.addsToRecentItems = false
    configuration.promptsUserIfNeeded = false
    let done = DispatchSemaphore(value: 0)
    var failure: Error?
    NSWorkspace.shared.openApplication(at: app, configuration: configuration) { _, error in
        failure = error
        done.signal()
    }
    if done.wait(timeout: .now() + 120) == .timedOut { exit(0) } // still starting: launchd needs nothing more from us
    if let failure = failure { fail(failure.localizedDescription, 1) }
    exit(0)
}

@available(macOS 13.0, *)
func unregister(_ service: SMAppService) {
    guard service.status != .notRegistered && service.status != .notFound else { return }
    let done = DispatchSemaphore(value: 0)
    var failure: Error?
    service.unregister { error in
        failure = error
        done.signal()
    }
    if done.wait(timeout: .now() + 8) == .timedOut { fail("Unregistering did not finish in time.", 1) }
    if let failure = failure { fail(failure.localizedDescription, 1) }
}

@available(macOS 13.0, *)
func run(_ command: String) -> Never {
    switch command {
    case "status":
        print(word(agent().status))
    case "register":
        let service = agent()
        do {
            try service.register()
        } catch {
            // Already registered is success; anything else (an unsigned app, a refused job) is reported.
            if service.status != .enabled && service.status != .requiresApproval {
                fail(error.localizedDescription, 1)
            }
        }
        print(word(service.status))
    case "unregister":
        let service = agent()
        unregister(service)
        print(word(service.status))
    case "legacy-status":
        guard args.count == 1 else { fail(usage, 64) }
        print(word(SMAppService.mainApp.status))
    case "legacy-unregister":
        guard args.count == 1 else { fail(usage, 64) }
        unregister(SMAppService.mainApp)
        print(word(SMAppService.mainApp.status))
    case "open-settings":
        SMAppService.openSystemSettingsLoginItems()
    default:
        fail(usage, 64)
    }
    exit(0)
}

if command == "launch" {
    launchApp(Array(args.dropFirst())) // any macOS: the per-user fallback never runs it, but it is harmless
} else if #available(macOS 13.0, *) {
    run(command)
} else {
    fail("Start at login through ServiceManagement needs macOS 13 or later.", 69)
}
