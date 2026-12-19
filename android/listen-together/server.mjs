// Optional self-hosted relay. Run behind HTTPS. Only public episode metadata and playback state are stored.
import {createServer} from 'node:http'
import {readFileSync} from 'node:fs'
import {randomBytes} from 'node:crypto'
import {pathToFileURL} from 'node:url'
const page=readFileSync(new URL('../app/src/main/assets/listen-together.html',import.meta.url))
const token=()=>randomBytes(24).toString('hex')
export function relay(clock=Date.now){
 const rooms=new Map()
 const prune=()=>{for(const [id,r] of rooms)if(clock()-r.updated>15000)rooms.delete(id)}
 const timer=setInterval(prune,5000).unref()
 const server=createServer(async(req,res)=>{
  const send=(code,body='',type='application/json')=>{
   res.writeHead(code,{'Content-Type':type,'Cache-Control':'no-store','Referrer-Policy':'no-referrer',
    'X-Content-Type-Options':'nosniff','X-Frame-Options':'DENY'})
   res.end(body)
  }
  prune()
  if(req.url==='/rooms'&&req.method==='POST'){
   if(rooms.size>=128)return send(503)
   const id=token(),secret=token()
   rooms.set(id,{secret,updated:clock()})
   return send(201,JSON.stringify({id,secret}))
  }
  const match=/^\/([0-9a-f]{48})\/(state)?$/.exec(req.url)
  const room=match&&rooms.get(match[1])
  if(!room)return send(404)
  if(req.method==='GET'&&room.state){
   if(!match[2])return send(200,page,'text/html; charset=utf-8')
   return send(200,JSON.stringify({...room.state,age:clock()-room.updated}))
  }
  if(req.headers.authorization!=='Bearer '+room.secret)return send(403)
  if(req.method==='DELETE'){rooms.delete(match[1]);return send(204)}
  if(req.method!=='PUT'||!match[2])return send(405)
  try{
   let body=''
   req.setEncoding('utf8')
   for await(const chunk of req){body+=chunk;if(body.length>8192)return send(413)}
   const {title,url,audioTime,playbackRate,paused}=JSON.parse(body)
   const uri=new URL(url)
   if(uri.protocol!=='https:'||uri.username||uri.password||typeof title!=='string'||title.length>256||
     (room.state&&room.state.url!==url)||!Number.isFinite(audioTime)||audioTime<0||
     !Number.isFinite(playbackRate)||playbackRate<.25||playbackRate>5||typeof paused!=='boolean')return send(400)
   room.state={title,url,audioTime,playbackRate,paused};room.updated=clock()
   send(204)
  }catch{send(400)}
 })
 server.on('close',()=>clearInterval(timer))
 return server
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href)
 relay().listen(Number(process.env.PORT||8788),'127.0.0.1')
