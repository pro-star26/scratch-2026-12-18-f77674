// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "FocusLock",
    platforms: [.macOS(.v13)],
    products: [
        .library(name: "FocusLockCore", targets: ["FocusLockCore"]),
        .executable(name: "focuslockd", targets: ["focuslockd"]),
        .executable(name: "focuslockwatchdog", targets: ["focuslockwatchdog"]),
        .executable(name: "FocusLockApp", targets: ["FocusLockApp"]),
        .executable(name: "focuslockctl", targets: ["focuslockctl"]),
    ],
    targets: [
        // Stage 1: all the logic (timer, trusted clock, schedules, password, state).
        // No UI and no root needed, so it is fully unit-testable.
        .target(name: "FocusLockCore"),

        // Stage 3: root LaunchDaemon that enforces locks and owns the XPC service.
        .executableTarget(name: "focuslockd", dependencies: ["FocusLockCore"]),

        // Stage 4: second root service that revives the daemon (and is revived by it).
        .executableTarget(name: "focuslockwatchdog", dependencies: ["FocusLockCore"]),

        // Stage 2: menu-bar app + full-screen overlay.
        .executableTarget(name: "FocusLockApp", dependencies: ["FocusLockCore"]),

        // Small command-line client so you can drive the daemon in a VM without the GUI.
        .executableTarget(name: "focuslockctl", dependencies: ["FocusLockCore"]),

        .testTarget(name: "FocusLockCoreTests", dependencies: ["FocusLockCore"]),
    ]
)
