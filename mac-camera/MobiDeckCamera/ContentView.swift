import SwiftUI

struct ContentView: View {
    @ObservedObject var manager: ExtensionManager
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 12) {
                Image(systemName: "video.fill")
                    .font(.system(size: 28))
                    .foregroundStyle(.tint)
                VStack(alignment: .leading, spacing: 2) {
                    Text("MobiDeck Camera").font(.title2.weight(.semibold))
                    Text("Use your phone as this Mac’s webcam").foregroundStyle(.secondary)
                }
            }

            GroupBox {
                HStack(alignment: .top, spacing: 10) {
                    Circle()
                        .fill(statusColor)
                        .frame(width: 10, height: 10)
                        .padding(.top, 5)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(manager.status.title).font(.headline)
                        Text(manager.status.detail)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                .padding(6)
            }

            HStack {
                Button("Install camera") { manager.install() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(manager.busy || manager.status == .active)
                Button("Uninstall") { manager.uninstall() }
                    .disabled(manager.busy || manager.status == .notInstalled)
                Spacer()
                if manager.busy { ProgressView().controlSize(.small) }
                Button("Refresh") { manager.refresh() }
                    .disabled(manager.busy)
            }

            Divider()

            VStack(alignment: .leading, spacing: 6) {
                Text("How it works").font(.headline)
                Text("After installing, pick “MobiDeck Camera” as the camera in FaceTime, Zoom, Meet or Photo Booth. "
                     + "Video only flows while MobiDeck is running on this Mac and your phone is in Webcam mode; "
                     + "otherwise the camera shows a placeholder.")
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text("This app must be in the Applications folder to install the camera.")
                    .font(.footnote)
                    .foregroundStyle(.tertiary)
            }
            Spacer(minLength: 0)
        }
        .padding(22)
        .onAppear { manager.refresh() }
        .onChange(of: scenePhase) { phase in
            if phase == .active { manager.refresh() }
        }
    }

    private var statusColor: Color {
        switch manager.status {
        case .active: return .green
        case .needsApproval, .willCompleteAfterReboot: return .orange
        case .failed: return .red
        case .checking, .notInstalled: return .gray
        }
    }
}
