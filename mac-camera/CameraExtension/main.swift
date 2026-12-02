import CoreMediaIO
import Foundation

let providerSource = MobiDeckCameraProviderSource(clientQueue: nil)
CMIOExtensionProvider.startService(provider: providerSource.provider)

CFRunLoopRun()
