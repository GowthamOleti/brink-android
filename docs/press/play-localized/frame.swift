import AppKit
struct Ep:Decodable{let title,body,date:String;let duration:Int}
struct Show:Decodable{let title,artist:String;let episodes:[Ep]}
struct SetData:Decodable{let loc:String;let ui,copy:[String]}
typealias C=NSColor
typealias F=CGFloat
let names=["04_Show-page","05_Player","07_Folders","05_Episode-page","02_Up-Next"]
let refs=names.map{NSImage(contentsOfFile:NSHomeDirectory()+"/Desktop/New Folder With Items/"+$0+".png")!}
let sets=try JSONDecoder().decode([SetData].self,from:Data(contentsOf:URL(fileURLWithPath:"manifest.json")))
let white=C.white,black=C.black
func rect(_ x:F,_ y:F,_ w:F,_ h:F)->NSRect{NSRect(x:x,y:y,width:w,height:h)}
func box(_ c:C,_ x:F,_ y:F,_ w:F,_ h:F,_ r:F=0){c.setFill();NSBezierPath(roundedRect:rect(x,y,w,h),xRadius:r,yRadius:r).fill()}
func draw(_ a:NSImage,_ x:F,_ y:F,_ w:F,_ h:F,_ r:F=0,_ src:NSRect = .zero){
 NSGraphicsContext.saveGraphicsState()
 NSBezierPath(roundedRect:rect(x,y,w,h),xRadius:r,yRadius:r).addClip()
 a.draw(in:rect(x,y,w,h),from:src,operation:.sourceOver,fraction:1,respectFlipped:true,hints:nil)
 NSGraphicsContext.restoreGraphicsState()
}
func label(_ s:String,_ x:F,_ y:F,_ w:F,_ size:F,_ color:C=black,_ weight:NSFont.Weight = .medium,_ lines:Int=1,_ align:NSTextAlignment = .center){
 let p=NSMutableParagraphStyle();p.alignment=align;p.lineBreakMode = .byWordWrapping
 var z=size
 while true{
 let f=NSFont.systemFont(ofSize:z,weight:weight)
 let a=NSAttributedString(string:s,attributes:[.font:f,.foregroundColor:color,.paragraphStyle:p,.kern:-z*0.025])
 let h=ceil((f.ascender-f.descender+f.leading)*F(lines)*1.09)
 let b=a.boundingRect(with:CGSize(width:w,height:1000),options:[.usesLineFragmentOrigin,.usesFontLeading])
 if (lines==1 ? a.size().width>w : b.height>h) && z>size*(size>12 ? 0.55:0.82){z-=0.2;continue}
 if size>14 && a.size().width>w {print("overflow",s)}
 a.draw(with:rect(x,y+(size-z)*0.5,w,h),options:[.usesLineFragmentOrigin,.usesFontLeading,.truncatesLastVisibleLine])
 break
 }
}
func duration(_ t:Int)->String{String(format:"%d:%02d",t/60,t%60)}
func render(_ d:SetData,_ i:Int) throws{
 let english=d.loc.hasPrefix("en-") && !d.loc.contains("_")
 let W=english ? 1440:1152,H=english ? 2560:2048
 let rep=NSBitmapImageRep(bitmapDataPlanes:nil,pixelsWide:W,pixelsHigh:H,bitsPerSample:8,samplesPerPixel:4,hasAlpha:true,isPlanar:false,colorSpaceName:.deviceRGB,bytesPerRow:0,bitsPerPixel:0)!
 let ctx=NSGraphicsContext(bitmapImageRep:rep)!
 NSGraphicsContext.saveGraphicsState()
 NSGraphicsContext.current=NSGraphicsContext(cgContext:ctx.cgContext,flipped:true)
 let cg=ctx.cgContext;cg.translateBy(x:0,y:F(H));cg.scaleBy(x:F(H)/600.0,y:-F(H)/600.0);cg.interpolationQuality = .high
 let ref=refs[i]
 let capture="captures/\(d.loc)/\(d.loc)-0\(i+1).png"
 box(white,0,0,337.5,600)
 // Render the shadow in full-canvas coordinates before clipping the device.
 let u:F = 600/2560
 cg.saveGState()
 cg.translateBy(x:10*u,y:0)
 let inset:F=37.3
 func shell(_ n:F)->NSBezierPath{
  NSBezierPath(roundedRect:rect((273+n)*u,(571+n)*u,(874-2*n)*u,(1855-2*n)*u),xRadius:(161-n)*u,yRadius:(161-n)*u)
 }
 let path=shell(0)
 for (dy,blur,alpha):(F,F,F) in [(5,10,0.20),(1,2.8,0.16)] {
  cg.saveGState()
  cg.setShadow(offset:CGSize(width:0,height: -dy*F(H)/600),blur:blur*F(H)/600,color:NSColor(white:0,alpha:alpha).cgColor)
  black.setFill();path.fill()
  cg.restoreGState()
 }
 let steel=NSGradient(colors:[C(white:0.17,alpha:1),C(white:0.72,alpha:1),white,C(white:0.34,alpha:1)])!
 for (y,h):(F,F) in [(1093,138),(1322,250)]{
  steel.draw(in:NSBezierPath(roundedRect:rect(1142*u,y*u,11*u,h*u),xRadius:1,yRadius:1),angle:0)
 }
 for (n,hex):(F,Int) in [(0,0x32333e),(2,0x888c9d),(3.5,0xc6cbda),(6,0xe6e9f3),(9,0xb3b8c9),(12,0x7b8091),(14,0x31323a),(15.5,0x040406),(18,0x000000)] {
  C(srgbRed:F(hex>>16)/255,green:F(hex>>8&255)/255,blue:F(hex&255)/255,alpha:1).setFill();shell(n).fill()
 }
 cg.saveGState();shell(inset).addClip()
 if english {
  draw(ref,0,0,337.5,600)
 }else{
  guard let raw=NSImage(contentsOfFile:capture) else {fatalError("capture")}
  draw(raw,310*u,608*u,800*u,1781*u)
  cg.saveGState()
  NSBezierPath(ovalIn:rect(687*u,635*u,46*u,46*u)).addClip()
  draw(ref,687*u,635*u,46*u,46*u,0,rect(682,2560-701,56,56))
  cg.restoreGState()
 }
 cg.restoreGState()
 cg.restoreGState()
 label(d.ui[i],12,32,313,14,.gray,.semibold)
 for (n,t) in d.copy[i].components(separatedBy:"/").enumerated(){label(t,12,54+F(n)*25,313,21.8,black,.bold)}
 NSGraphicsContext.restoreGraphicsState()
 let dir=URL(fileURLWithPath:"phone/"+d.loc);try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:true)
 try rep.representation(using:english ? .png:.jpeg,properties:[.compressionFactor:0.96])!.write(to:dir.appendingPathComponent("\(d.loc)-0\(i+1).\(english ? "png":"jpg")"))
}
for d in sets where CommandLine.arguments.count==1 || CommandLine.arguments.contains(d.loc){for i in 0...4{try autoreleasepool{try render(d,i)}}}
