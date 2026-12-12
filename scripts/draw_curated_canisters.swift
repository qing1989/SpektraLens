// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors.
// Run from the project root with swift scripts/draw_curated_canisters.swift on macOS.
import AppKit

struct Stock: Decodable {
    let family, mark, coat, accent, series: String
}
struct Manifest: Decodable {
    let stocks: [String: Stock]
}
func color(_ value: String) -> NSColor {
    let n = Int(value.dropFirst(), radix: 16)!
    return NSColor(srgbRed: CGFloat(n >> 16) / 255, green: CGFloat((n >> 8) & 255) / 255,
                   blue: CGFloat(n & 255) / 255, alpha: 1)
}
func band(_ rect: NSRect, _ radius: CGFloat, _ colors: [NSColor], vertical: Bool = false) {
    let shape = NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius)
    NSGradient(colors: colors)!.draw(in: shape, angle: vertical ? 90 : 0)
}
func label(_ string: String, _ y: CGFloat, _ size: CGFloat, _ ink: NSColor, bold: Bool = true) {
    let font = bold ? "HelveticaNeue-CondensedBold" : "HelveticaNeue-Medium"
    var attrs: [NSAttributedString.Key: Any] = [.foregroundColor: ink]
    var points = size
    repeat {
        attrs[.font] = NSFont(name: font, size: points) ?? NSFont.boldSystemFont(ofSize: points)
        points -= 1
    } while string.size(withAttributes: attrs).width > 167
    let metrics = string.size(withAttributes: attrs)
    string.draw(at: NSPoint(x: 46, y: y - metrics.height / 2), withAttributes: attrs)
}
func draw(_ id: String, _ stock: Stock) throws {
    let image = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 258, pixelsHigh: 360,
        bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
        colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: image)!
    let steel = [8, 24, 42, 82, 47, 21, 14, 21, 32, 25, 7].map {
        NSColor(white: CGFloat($0) / 255, alpha: 1)
    }
    band(NSRect(x: 78, y: 300, width: 102, height: 58), 5, steel)
    band(NSRect(x: 81, y: 354, width: 96, height: 4), 2, steel.reversed())
    band(NSRect(x: 1, y: 9, width: 256, height: 292), 9, steel)
    let coat = color(stock.coat)
    let paper = color("#E8E6E2")
    let ink = color("#1B1923")
    coat.setFill()
    NSRect(x: 9, y: 136, width: 240, height: 159).fill()
    paper.setFill()
    NSRect(x: 9, y: 20, width: 240, height: 116).fill()
    color(stock.accent).setFill()
    NSRect(x: 9, y: 136, width: 240, height: 8).fill()
    let kodak = id.hasPrefix("kodak_")
    let dark = stock.series == "monochrome" || !kodak
    label(kodak ? "Kodak" : id.hasPrefix("ilford") ? "ILFORD" : "FUJIFILM", 245, 24,
          kodak ? color(dark ? "#FFD456" : "#8F2219") : .white, bold: false)
    let model = ["ilford_ortho_plus_80": "ORTHO PLUS", "fujifilm_400": "COLOR",
                 "kodak_tmax_p3200": "T-Max"][id] ?? stock.family
    label(model, 192, 57, dark ? .white : ink)
    label(stock.mark, 97, 60, ink)
    let footer = ["cine": "MOTION PICTURE FILM", "reversal": "COLOR REVERSAL FILM",
                  "monochrome": "BLACK & WHITE FILM"][stock.series] ?? "COLOR NEGATIVE FILM"
    label(footer, 53, 15, ink)
    let shade: [CGFloat] = [0.86, 0.34, 0.10, 0.02, -0.10, -0.19, -0.07, 0, 0, 0, 0, 0.01, 0.03, 0.07, 0.16, 0.38, 0.85]
    band(NSRect(x: 9, y: 20, width: 240, height: 275), 0,
         shade.map { NSColor(white: $0 < 0 ? 1 : 0, alpha: abs($0)) })
    for y in [2, 285] {
        let rect = NSRect(x: 7, y: y, width: 244, height: 29)
        band(rect, 6, steel)
        band(rect, 6, [.black, .clear, .clear, NSColor(white: 1, alpha: 0.12), .black], vertical: true)
    }
    NSGraphicsContext.restoreGraphicsState()
    try image.representation(using: .png, properties: [:])!.write(
        to: URL(fileURLWithPath: "android/canisters/\(id).png"), options: .atomic)
}
let data = try Data(contentsOf: URL(fileURLWithPath: "android/app/src/main/assets/film_icons/manifest.json"))
let manifest = try JSONDecoder().decode(Manifest.self, from: data)
for (id, stock) in manifest.stocks {
    if FileManager.default.fileExists(atPath: "android/profiles-curated/\(id).json") {
        try draw(id, stock)
    }
}
