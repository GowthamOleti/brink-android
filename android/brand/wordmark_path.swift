// wordmark_path <font.ttf> <text> <weight> — prints the text's outline as SVG path data at 1000 units per em,
// baseline at y = 0, y down, plus the ink bounds. Kerning comes from CoreText's line layout.
import CoreText
import Foundation
let a = CommandLine.arguments
let url = URL(fileURLWithPath: a[1]) as CFURL
let desc = (CTFontManagerCreateFontDescriptorsFromURL(url) as! [CTFontDescriptor])[0]
let wght: UInt32 = 0x77676874
let varied = CTFontDescriptorCreateCopyWithAttributes(desc, [kCTFontVariationAttribute: [wght: Double(a[3])!]] as CFDictionary)
let font = CTFontCreateWithFontDescriptor(varied, 1000, nil)
let line = CTLineCreateWithAttributedString(NSAttributedString(string: a[2], attributes: [kCTFontAttributeName as NSAttributedString.Key: font]))
var d = ""
func f(_ v: CGFloat) -> String { String(format: "%.1f", v) }
let all = CGMutablePath()
for run in CTLineGetGlyphRuns(line) as! [CTRun] {
    let n = CTRunGetGlyphCount(run)
    var glyphs = [CGGlyph](repeating: 0, count: n), pos = [CGPoint](repeating: .zero, count: n)
    CTRunGetGlyphs(run, CFRange(location: 0, length: n), &glyphs); CTRunGetPositions(run, CFRange(location: 0, length: n), &pos)
    for i in 0..<n {
        var t = CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: pos[i].x, ty: 0)
        if let p = CTFontCreatePathForGlyph(font, glyphs[i], &t) { all.addPath(p) }
    }
}
all.applyWithBlock { e in
    let p = e.pointee.points
    switch e.pointee.type {
    case .moveToPoint: d += "M\(f(p[0].x)) \(f(p[0].y))"
    case .addLineToPoint: d += "L\(f(p[0].x)) \(f(p[0].y))"
    case .addQuadCurveToPoint: d += "Q\(f(p[0].x)) \(f(p[0].y)) \(f(p[1].x)) \(f(p[1].y))"
    case .addCurveToPoint: d += "C\(f(p[0].x)) \(f(p[0].y)) \(f(p[1].x)) \(f(p[1].y)) \(f(p[2].x)) \(f(p[2].y))"
    case .closeSubpath: d += "Z"
    @unknown default: break
    }
}
let b = all.boundingBoxOfPath
print("{\"d\": \"\(d)\", \"x0\": \(f(b.minX)), \"y0\": \(f(b.minY)), \"x1\": \(f(b.maxX)), \"y1\": \(f(b.maxY)), \"cap\": \(f(CTFontGetCapHeight(font))), \"name\": \"\(CTFontCopyFullName(font) as String)\"}")
