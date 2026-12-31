import SwiftUI
import UIKit
import Shared

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

/// Hears from iOS of ended downloads, and tells it which orientations the app supports: landscape,
/// either way up, while the player is in fullscreen, and those of Info.plist otherwise. (SwiftUI's own view controller can't be asked to.)
final class AppDelegate: NSObject, UIApplicationDelegate {
    private static var fullscreen = false

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UIDevice.current.beginGeneratingDeviceOrientationNotifications() // without it the device's orientation may be unknown
        return true
    }

    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        if Self.fullscreen { return .landscape }
        return UIDevice.current.userInterfaceIdiom == .pad ? .all : .allButUpsideDown
    }

    /// Hears from iOS when downloads have ended while the app was suspended or gone.
    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        MainViewControllerKt.handleDownloadEvents(completion: completionHandler)
    }

    /// Turns the app to landscape for fullscreen, also when the device is held in portrait. After fullscreen
    /// an iPhone is turned back to portrait, unless it is held in landscape.
    ///
    /// An iPad ignores both, as its apps share the screen: fullscreen then keeps the window's shape,
    /// with the picture fitted into it.
    static func setFullscreen(_ on: Bool) {
        guard on != fullscreen else { return }
        fullscreen = on
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            for window in scene.windows {
                window.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
            let device = UIDevice.current
            if on || (device.userInterfaceIdiom == .phone && !device.orientation.isLandscape) {
                scene.requestGeometryUpdate(.iOS(interfaceOrientations: on ? .landscape : .portrait)) { error in
                    NSLog("The app stays in this orientation: %@", error.localizedDescription)
                }
            }
        }
    }
}
