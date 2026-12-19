import test from 'node:test'
import assert from 'node:assert/strict'
import {once} from 'node:events'
import {runInNewContext} from 'node:vm'
import {readFileSync} from 'node:fs'
import {relay} from './server.mjs'

test('guest projection respects pauses and speed',()=>{
 const page=readFileSync(new URL('../app/src/main/assets/listen-together.html',import.meta.url),'utf8')
 const target=runInNewContext('('+page.match(/function target[^\n]+/)[0]+')')
 const state={paused:false,playbackRate:1.5,audioTime:24}
 assert.equal(target(state,2000),27)
 assert.equal(target({...state,paused:true},2000),24)
})
test('only the host can update or close a room and stale rooms expire',async t=>{
 let now=5000
 const server=relay(()=>now).listen(0,'127.0.0.1')
 await once(server,'listening')
 t.after(()=>server.close())
 const origin='http://127.0.0.1:'+server.address().port
 const create=async()=>await (await fetch(origin+'/rooms',{method:'POST'})).json()
 for(const expire of [false,true]){
  const {id,secret}=await create()
  const link=origin+'/'+id+'/'
  const headers={Authorization:'Bearer '+secret}
  const state={title:'Brink',url:'https://example.org/audio.mp3',paused:false,playbackRate:1.2,audioTime:120}
  const put=(s,h=headers)=>fetch(link+'state',{method:'PUT',headers:h,body:JSON.stringify(s)})
  assert.equal((await put(state,{Authorization:'Bearer invalid'})).status,403)
  assert.equal((await put({...state,url:'file:///test'})).status,400)
  assert.equal((await put(state)).status,204)
  assert.equal((await put({...state,url:state.url+'2'})).status,400)
  assert.match(await (await fetch(link)).text(),/Join listening/)
  now+=900
  assert.deepEqual(await (await fetch(link+'state')).json(),{...state,age:900})
  assert.equal((await fetch(link,{method:'DELETE'})).status,403)
  if(expire)now+=15000
  else assert.equal((await fetch(link,{method:'DELETE',headers})).status,204)
  assert.equal((await fetch(link+'state')).status,404)
 }
})
