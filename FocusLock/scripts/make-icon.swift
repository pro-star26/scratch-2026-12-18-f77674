// Draws the Dock icon: a white padlock on the suite's navy gradient (#2F4680 to #1C2547), in the macOS rounded-square
// shape with the standard padding (an 824 pt tile on a 1024 pt canvas, with a soft shadow), at every size macOS wants.
//
//   swift scripts/make-icon.swift            (from FocusLock/; writes Resources/AppIcon.icns and Resources/AppIcon.png)
//
// Needs only the command-line tools: CoreGraphics + ImageIO draw the PNGs, iconutil packs them.
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
let resources = root.appendingPathComponent("Resources")
guard FileManager.default.fileExists(atPath: resources.path) else {
    FileHandle.standardError.write(Data("Run this from the FocusLock folder (Resources/ not found).\n".utf8))
    exit(1)
}

func color(_ hex: UInt32, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
}

/// Draws the icon into a square of `px` pixels. All geometry is in a 1024 grid, scaled.
func render(_ px: Int) -> CGImage {
    let space = CGColorSpace(name: CGColorSpace.sRGB)!
    let ctx = CGContext(data: nil, width: px, height: px, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    ctx.interpolationQuality = .high
    ctx.setShouldAntialias(true)
    let s = CGFloat(px) / 1024
    ctx.scaleBy(x: s, y: s)

    // Apple's grid: the tile is 824x824, centred, corner radius about 185 (a continuous-corner look).
    let tile = CGRect(x: 100, y: 100, width: 824, height: 824)
    let tilePath = CGPath(roundedRect: tile, cornerWidth: 185, cornerHeight: 185, transform: nil)

    // Drop shadow under the tile (only visible at larger sizes, as on Apple's icons).
    ctx.saveGState()
    ctx.setShadow(offset: CGSize(width: 0, height: -10), blur: 28, color: color(0x000000, 0.35))
    ctx.addPath(tilePath)
    ctx.setFillColor(color(0x1C2547))
    ctx.fillPath()
    ctx.restoreGState()

    // Navy gradient, lighter at the top.
    ctx.saveGState()
    ctx.addPath(tilePath)
    ctx.clip()
    let gradient = CGGradient(colorsSpace: space, colors: [color(0x2F4680), color(0x1C2547)] as CFArray, locations: [0, 1])!
    ctx.drawLinearGradient(gradient, start: CGPoint(x: 512, y: tile.maxY), end: CGPoint(x: 512, y: tile.minY), options: [])
    // A faint highlight along the top edge, so the tile doesn't look flat.
    let shine = CGGradient(colorsSpace: space, colors: [color(0xFFFFFF, 0.10), color(0xFFFFFF, 0)] as CFArray, locations: [0, 1])!
    ctx.drawLinearGradient(shine, start: CGPoint(x: 512, y: tile.maxY), end: CGPoint(x: 512, y: tile.midY + 120), options: [])
    ctx.restoreGState()

    // The padlock, white, centred a little low so the shackle and body balance optically.
    let white = color(0xFFFFFF)
    let bodyRect = CGRect(x: 512 - 190, y: 250, width: 380, height: 300)
    let body = CGPath(roundedRect: bodyRect, cornerWidth: 56, cornerHeight: 56, transform: nil)

    ctx.saveGState()
    ctx.setShadow(offset: CGSize(width: 0, height: -6), blur: 14, color: color(0x000000, 0.25))
    // Shackle: a thick U whose legs go into the body.
    let shackle = CGMutablePath()
    let shackleWidth: CGFloat = 230    // centre-line distance between the legs
    let top: CGFloat = 720
    shackle.move(to: CGPoint(x: 512 - shackleWidth / 2, y: bodyRect.maxY - 10))
    shackle.addLine(to: CGPoint(x: 512 - shackleWidth / 2, y: top - shackleWidth / 2))
    shackle.addArc(center: CGPoint(x: 512, y: top - shackleWidth / 2), radius: shackleWidth / 2,
                   startAngle: .pi, endAngle: 0, clockwise: true)
    shackle.addLine(to: CGPoint(x: 512 + shackleWidth / 2, y: bodyRect.maxY - 10))
    ctx.addPath(shackle)
    ctx.setStrokeColor(white)
    ctx.setLineWidth(62)
    ctx.setLineCap(.butt)
    ctx.strokePath()
    ctx.addPath(body)
    ctx.setFillColor(white)
    ctx.fillPath()
    ctx.restoreGState()

    // Keyhole, cut in navy.
    ctx.setFillColor(color(0x24315F))
    ctx.fillEllipse(in: CGRect(x: 512 - 38, y: 405, width: 76, height: 76))
    let slot = CGMutablePath()
    slot.move(to: CGPoint(x: 512 - 22, y: 420))
    slot.addLine(to: CGPoint(x: 512 - 30, y: 318))
    slot.addLine(to: CGPoint(x: 512 + 30, y: 318))
    slot.addLine(to: CGPoint(x: 512 + 22, y: 420))
    slot.closeSubpath()
    ctx.addPath(slot)
    ctx.fillPath()

    return ctx.makeImage()!
}

func writePNG(_ image: CGImage, to url: URL) {
    let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(dest, image, nil)
    guard CGImageDestinationFinalize(dest) else { fatalError("could not write \(url.path)") }
}

let iconset = FileManager.default.temporaryDirectory.appendingPathComponent("AppIcon-\(UUID().uuidString).iconset")
try FileManager.default.createDirectory(at: iconset, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: iconset) }

// Every size iconutil expects: 16, 32, 128, 256, 512 points, each at 1x and 2x (so 16 to 1024 pixels).
for points in [16, 32, 128, 256, 512] {
    writePNG(render(points), to: iconset.appendingPathComponent("icon_\(points)x\(points).png"))
    writePNG(render(points * 2), to: iconset.appendingPathComponent("icon_\(points)x\(points)@2x.png"))
}
writePNG(render(1024), to: resources.appendingPathComponent("AppIcon.png"))

let task = Process()
task.executableURL = URL(fileURLWithPath: "/usr/bin/iconutil")
task.arguments = ["-c", "icns", iconset.path, "-o", resources.appendingPathComponent("AppIcon.icns").path]
try task.run()
task.waitUntilExit()
guard task.terminationStatus == 0 else { fatalError("iconutil failed") }
print("Wrote Resources/AppIcon.icns (16-1024 px) and Resources/AppIcon.png")
