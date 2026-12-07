// Dessine l'icône de MeloDyx (note blanche sur fond rose, comme sur Android) : swift tools/make-icon.swift
import AppKit

let size: CGFloat = 1024
let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size), pixelsHigh: Int(size), bitsPerSample: 8,
                           samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.saveGraphicsState()
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
// Fond plein (iOS arrondit lui-même), léger dégradé
NSGradient(colors: [NSColor(red: 0.96, green: 0.36, blue: 0.47, alpha: 1), NSColor(red: 0.84, green: 0.19, blue: 0.31, alpha: 1)])!
    .draw(in: NSRect(x: 0, y: 0, width: size, height: size), angle: -90)
// Note : même tracé que ic_launcher_foreground.xml (repère 108), agrandi et retourné (y vers le haut)
let s = size / 108 * 1.25, ox = -54 * s + size / 2, oy = -54 * s + size / 2
func p(_ x: CGFloat, _ y: CGFloat) -> NSPoint { NSPoint(x: ox + x * s, y: size - (oy + y * s)) }
let note = NSBezierPath()
note.move(to: p(46, 34)); note.line(to: p(72, 28)); note.line(to: p(72, 64))
note.appendArc(withCenter: p(64, 64), radius: 8 * s, startAngle: 0, endAngle: 360)
note.move(to: p(66, 56.3)); note.line(to: p(66, 40.2)); note.line(to: p(52, 43.5)); note.line(to: p(52, 70))
note.appendArc(withCenter: p(44, 70), radius: 8 * s, startAngle: 0, endAngle: 360)
note.move(to: p(46, 62.3)); note.close()
NSColor.white.setFill()
// Tiges et têtes de notes
let path = NSBezierPath()
path.move(to: p(46, 34)); path.line(to: p(72, 28)); path.line(to: p(72, 64)); path.line(to: p(66, 64)); path.line(to: p(66, 40.2))
path.line(to: p(52, 43.5)); path.line(to: p(52, 70)); path.line(to: p(46, 70)); path.close()
path.fill()
for c in [p(64, 64), p(44, 70)] {
    NSBezierPath(ovalIn: NSRect(x: c.x - 8 * s, y: c.y - 8 * s, width: 16 * s, height: 16 * s)).fill()
}
NSGraphicsContext.restoreGraphicsState()
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
print("✓", CommandLine.arguments[1])
