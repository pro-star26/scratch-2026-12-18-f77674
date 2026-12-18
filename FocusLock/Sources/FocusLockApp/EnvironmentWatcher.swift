#if os(macOS)
import AppKit
import CoreLocation
import CoreWLAN
import FocusLockCore

/// Where the Mac is: the Wi-Fi network and (when allowed) the place. The app tells the daemon, which runs as root and
/// can't ask for either. Rules use it as `when wifi "Home"` and `when near LAT LON 200m`.
final class EnvironmentWatcher: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var started = false
    private(set) var location: CLLocation?

    /// macOS only shows the network name to apps that may use Location Services.
    var wifiName: String? { CWWiFiClient.shared().interface()?.ssid() }

    func start() {
        guard !started else { return }
        started = true
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.requestAlwaysAuthorization()
        manager.startUpdatingLocation()
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        location = locations.last
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    func snapshot() -> EnvironmentReport {
        EnvironmentReport(wifi: wifiName, lat: location?.coordinate.latitude, lon: location?.coordinate.longitude)
    }
}
#endif
