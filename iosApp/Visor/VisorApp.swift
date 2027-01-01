import SwiftUI
import VisorCore

@main
struct VisorApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var barsHidden = false

    var body: some Scene {
        WindowGroup {
            // A computer's code read by the Camera app comes as visor://link/?c=…
            Screens().ignoresSafeArea().onOpenURL { AppLifeKt.appOpened(url: $0.absoluteString) }
                .statusBarHidden(barsHidden)
                .persistentSystemOverlays(barsHidden ? .hidden : .automatic)
                .onAppear { MainViewControllerKt.onBarsHidden(change: { barsHidden = $0.boolValue }) }
        }
    }
}

/// The link starts as iOS launches Visor, before any screen: also when iOS relaunches it in the background for the glasses.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // Without it, as on iOS 17 or a copy signed by a free account, the import joins the glasses' network as before.
        if #available(iOS 18.0, *), AccessoryWifiJoin.entitled {
            AccessoryWifiKt.useAccessoryWifi(join: AccessoryWifiJoin())
        }
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) { AppleModelsKt.useAppleModel(model: AppleIntelligence()) }
        #endif
        AppLifeKt.appLaunched(byBluetooth: launchOptions?[.bluetoothCentrals] != nil)
        return true
    }
}

/// Every screen is the shared Kotlin's, drawn by Compose in one view controller.
private struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
