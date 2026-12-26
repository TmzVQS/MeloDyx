// Plus utilisé : depuis la 1.3.24 l'icône vient de l'image fournie (fond sombre, note rose), recadrée pour iOS.
// Dessine l'icône de MeloDyx dans le style des icônes d'Apple (dégradé doux, symbole blanc épais et centré),
// avec les couleurs de MeloDyx (rose → framboise) : swift tools/make-icon.swift chemin.png
import AppKit

let size: CGFloat = 1024
let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size), pixelsHigh: Int(size), bitsPerSample: 8,
                           samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.saveGraphicsState()
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
let full = NSRect(x: 0, y: 0, width: size, height: size)

// Fond plein (iOS arrondit lui-même) : dégradé en diagonale, plus clair en haut
NSGradient(colors: [NSColor(red: 0.99, green: 0.47, blue: 0.56, alpha: 1),
                    NSColor(red: 0.96, green: 0.33, blue: 0.45, alpha: 1),
                    NSColor(red: 0.82, green: 0.16, blue: 0.29, alpha: 1)],
           atLocations: [0, 0.45, 1], colorSpace: .deviceRGB)!.draw(in: full, angle: -65)
// Halo lumineux en haut à gauche, pour la profondeur
NSGradient(colors: [NSColor(white: 1, alpha: 0.22), NSColor(white: 1, alpha: 0)])!
    .draw(fromCenter: NSPoint(x: size * 0.3, y: size * 0.85), radius: 0,
          toCenter: NSPoint(x: size * 0.3, y: size * 0.85), radius: size * 0.75, options: [])

// Symbole : deux croches liées (la poutre penchée), tracé épais aux angles arrondis
func symbol() -> NSBezierPath {
    let p = NSBezierPath()
    let stem: CGFloat = 46, head: CGFloat = 104
    let lx: CGFloat = 398, rx: CGFloat = 690          // bord droit des tiges
    let lHeadY: CGFloat = 330, rHeadY: CGFloat = 384  // centre des têtes
    let lTop: CGFloat = 742, rTop: CGFloat = 800      // haut de la poutre (côté gauche/droit)
    let beam: CGFloat = 108
    // Poutre
    let b = NSBezierPath()
    b.move(to: NSPoint(x: lx - stem, y: lTop - beam)); b.line(to: NSPoint(x: rx, y: rTop - beam))
    b.line(to: NSPoint(x: rx, y: rTop)); b.line(to: NSPoint(x: lx - stem, y: lTop)); b.close()
    p.append(b)
    // Tiges
    p.append(NSBezierPath(rect: NSRect(x: lx - stem, y: lHeadY, width: stem, height: lTop - lHeadY - beam / 2)))
    p.append(NSBezierPath(rect: NSRect(x: rx - stem, y: rHeadY, width: stem, height: rTop - rHeadY - beam / 2)))
    // Têtes (ovales penchées)
    for (x, y) in [(lx, lHeadY), (rx, rHeadY)] {
        let h = NSBezierPath(ovalIn: NSRect(x: -head * 1.22, y: -head * 0.86, width: head * 2.44, height: head * 1.72))
        var t = AffineTransform(translationByX: x - head * 1.12, byY: y - head * 0.18)
        t.rotate(byDegrees: 24)
        h.transform(using: t)
        p.append(h)
    }
    return p
}

let shadow = NSShadow()
shadow.shadowColor = NSColor(red: 0.45, green: 0.02, blue: 0.12, alpha: 0.35)
shadow.shadowOffset = NSSize(width: 0, height: -14)
shadow.shadowBlurRadius = 36
NSGraphicsContext.saveGraphicsState()
shadow.set()
NSColor.white.setFill()
let s = symbol()
s.windingRule = .nonZero
// Centrer optiquement
let bounds = s.bounds
s.transform(using: AffineTransform(translationByX: (size - bounds.width) / 2 - bounds.minX + 6,
                                    byY: (size - bounds.height) / 2 - bounds.minY - 4))
s.fill()
NSGraphicsContext.restoreGraphicsState()
// Effet verre : le symbole s'éclaircit vers le haut et se teinte très légèrement de rose en bas
NSGraphicsContext.saveGraphicsState()
s.addClip()
NSGradient(colors: [NSColor(white: 1, alpha: 0), NSColor(red: 1, green: 0.86, blue: 0.89, alpha: 0.55)])!
    .draw(in: s.bounds, angle: -90)
NSGraphicsContext.restoreGraphicsState()

NSGraphicsContext.restoreGraphicsState()
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
print("✓", CommandLine.arguments[1])
