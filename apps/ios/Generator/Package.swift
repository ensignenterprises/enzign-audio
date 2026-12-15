// swift-tools-version: 6.0
// Pins swift-openapi-generator for `mise run ios:gen`. It has no code of its
// own: the tool runs as `swift run --package-path apps/ios/Generator swift-openapi-generator`.
import PackageDescription

let package = Package(
    name: "Generator",
    dependencies: [
        .package(url: "https://github.com/apple/swift-openapi-generator", exact: "1.14.4"),
    ]
)
