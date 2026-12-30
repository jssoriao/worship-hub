// swift-tools-version: 6.2
// The app's code that is not UI: the API client generated from contracts/openapi.json (WorshipHubAPI) and the session,
// token storage and calls the screens use (WorshipHubKit). Builds and tests on macOS too (`swift test`), no simulator needed.
import PackageDescription

let package = Package(
  name: "WorshipHubKit",
  platforms: [.iOS(.v26), .macOS(.v26)],
  products: [
    .library(name: "WorshipHubKit", targets: ["WorshipHubKit"]),
    .library(name: "WorshipHubAudio", targets: ["WorshipHubAudio"]),
    .library(name: "WorshipHubMusic", targets: ["WorshipHubMusic"]),
    .library(name: "WorshipHubTheme", targets: ["WorshipHubTheme"]),
  ],
  dependencies: [
    .package(url: "https://github.com/apple/swift-openapi-generator", exact: "1.14.4"),
    .package(url: "https://github.com/apple/swift-openapi-runtime", exact: "1.13.4"),
    .package(url: "https://github.com/apple/swift-openapi-urlsession", exact: "1.4.0"),
    .package(url: "https://github.com/apple/swift-http-types", exact: "1.9.0"),
  ],
  targets: [
    .target(
      name: "WorshipHubAPI",
      dependencies: [.product(name: "OpenAPIRuntime", package: "swift-openapi-runtime")],
      plugins: [.plugin(name: "OpenAPIGenerator", package: "swift-openapi-generator")]
    ),
    .target(
      name: "WorshipHubKit",
      dependencies: [
        "WorshipHubAPI",
        .product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
        .product(name: "OpenAPIURLSession", package: "swift-openapi-urlsession"),
        .product(name: "HTTPTypes", package: "swift-http-types"),
      ]
    ),
    // the stem player: AVAudioEngine only, nothing of the API
    .target(name: "WorshipHubAudio"),
    .testTarget(name: "WorshipHubAudioTests", dependencies: ["WorshipHubAudio"]),
    // chords, keys, Nashville numbers and ChordPro charts: no audio, no API
    .target(name: "WorshipHubMusic"),
    .testTarget(name: "WorshipHubMusicTests", dependencies: ["WorshipHubMusic"]),
    // the web's two themes as plain values (Dark, Light), contrast, the Appearance setting's names, the logo's path reader
    .target(name: "WorshipHubTheme"),
    .testTarget(name: "WorshipHubThemeTests", dependencies: ["WorshipHubTheme"]),
    .testTarget(
      name: "WorshipHubKitTests",
      dependencies: [
        "WorshipHubKit",
        .product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
        .product(name: "HTTPTypes", package: "swift-http-types"),
      ]
    ),
  ]
)
