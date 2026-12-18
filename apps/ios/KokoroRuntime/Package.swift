// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "KokoroRuntime",
    platforms: [.iOS(.v17)],
    products: [.library(name: "KokoroRuntime", targets: ["KokoroRuntime"])],
    targets: [
        .binaryTarget(name: "onnxruntime", path: "build/onnxruntime.xcframework"),
        .target(
            name: "KokoroRuntime",
            dependencies: ["onnxruntime"],
            linkerSettings: [.linkedLibrary("c++"), .linkedFramework("Accelerate")]
        ),
    ]
)
