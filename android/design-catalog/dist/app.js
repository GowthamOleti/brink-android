import { catalog, categories } from './catalog.js';
const $ = (q, root=document) => root.querySelector(q);
const all = (q, root=document) => [...root.querySelectorAll(q)];
const esc = s => String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
let category = 'all', pinnedOnly = false, inspected = null;
let pins = new Set();
try { pins = new Set(JSON.parse(localStorage.getItem('brink-m3-pins') || '[]')); } catch {}
const button = (text, cls='filled', extra='') => `<button class="button ${cls}" ${extra}>${text}</button>`;
const icon = (text='▷', cls='', extra='') => `<button class="icon-button ${cls}" aria-label="${text==='▷'?'Play preview':text==='♡'?'Toggle like':'Preview action'}" ${extra}>${text}</button>`;
const group = (multi=false, segmented=false) => `<div class="group ${segmented?'segmented':''}" data-group="${multi?'multi':'single'}">${['All','Unplayed','Saved'].map((v,i)=>`<button aria-pressed="${i===0}">${v}</button>`).join('')}</div>`;
function preview(c) {
 const v=c.variant;
 switch(c.kind) {
 case 'button': return v==='sizes'?`${button('Small','tonal small expressive')}${button('Play','filled expressive')}`:button(v==='text'?'Show more':v==='outlined'?'Export backup':v==='tonal'?'Add to queue':'Play latest',`${v} expressive`);
 case 'toggle': return button('Following','tonal expressive','aria-pressed="true" data-toggle');
 case 'group': return group(v==='multi',v!=='connected');
 case 'split': return `<div class="split">${button('▷ Play latest','filled expressive')}${button('⌄','filled expressive','data-menu-toggle aria-label="Related play actions"')}</div>`;
 case 'icons': return v==='toggle'?icon('♡','tonal expressive','data-toggle aria-pressed="false"'):v==='filled'?icon('▷','large expressive','data-play'):icon(v==='tonal'?'◷':v==='outlined'?'▷':'⋮',`${v==='plain'?'plain':v} expressive`,'data-toggle aria-pressed="false"');
 case 'fab': return `<button class="fab ${v==='extended'?'extended':''}" ${v==='small'?'style="width:40px;height:40px;border-radius:12px"':v==='large'?'style="width:80px;height:80px;border-radius:25px"':''} aria-label="Create playlist">${v==='extended'?'<span>＋</span> New playlist':'＋'}</button>`;
 case 'chip': return v==='row'?`<div class="chip-scroll">${['Bookmark','Transcript','Chapters','Up Next','Download'].map(t=>`<button class="chip" data-action>${t}</button>`).join('')}</div>`:v==='input'?`<button class="chip" data-remove-chip aria-label="Remove Technology">Technology <span>×</span></button>`:v==='filter'?`<button class="chip" aria-pressed="true" data-toggle>✓ In progress</button>`:v==='suggestion'?`<button class="chip chip-round" data-action>Try science ↗</button>`:`<button class="chip ${v==='elevated'?'elevated':''}" data-action>▤ Transcript</button>`;
 case 'checkbox': return `<label class="control-row"><input class="native-toggle" type="checkbox" ${v==='tri'?'data-indeterminate':''} aria-label="Select episode"><span>${v==='tri'?'Partially selected':'Select episode'}</span></label>`;
 case 'radio': return `<div style="display:grid;gap:14px"><label class="control-row"><input class="native-toggle" type="radio" name="radio-${c.id}-${Math.random()}" checked data-radio>Wi-Fi only</label><label class="control-row"><input class="native-toggle" type="radio" name="radio-${c.id}-${Math.random()}" data-radio>Any network</label></div>`;
 case 'switch': return `<div class="control-row"><span>Haptic feedback</span><button role="switch" aria-label="Haptic feedback" aria-checked="true" class="switch" data-switch></button></div>`;
 case 'appbar': return `<div class="appbar ${['large','medium','flexible'].includes(v)?'large':''}">${v==='center'?'<span>‹</span>':''}<strong ${v==='center'?'style="text-align:center"':''}>${v==='bottom'?'＋　　♡　　⋮':v==='flexible'?'Your library<small>Everything worth returning to</small>':'Library'}</strong>${['small','center'].includes(v)?'<span>⌕</span>':''}</div>`;
 case 'navigation': return v.includes('rail')?`<div class="demo-rail" data-nav>${['⌂','≋','▣','⌕'].map((x,i)=>`<button aria-label="${['Home','Up Next','Library','Search'][i]}" aria-selected="${i===0}">${x}</button>`).join('')}</div>`:`<div class="demo-nav ${v==='short'?'expressive':''}" data-nav>${['Home','Up Next','Library','Search'].map((x,i)=>`<button aria-selected="${i===0}"><span>${['⌂','≋','▣','⌕'][i]}</span>${x}</button>`).join('')}</div>`;
 case 'drawer': return `<div class="drawer" data-nav><strong>Brink</strong>${['⌂　Home','▣　Library','⌕　Search'].map((x,i)=>`<button aria-selected="${i===0}">${x}</button>`).join('')}</div>`;
 case 'tabs': return `<div class="demo-tabs" data-nav>${['Episodes','In progress','Liked'].map((x,i)=>`<button aria-selected="${i===0}">${x}</button>`).join('')}</div>`;
 case 'toolbar': return `<div class="toolbar" style="${v==='vertical'?'flex-direction:column':''}">${['♡','▤','↗','⋮'].map(x=>`<button data-toggle aria-pressed="false" aria-label="${x}">${x}</button>`).join('')}</div>`;
 case 'card': return `<div class="demo-card ${v}"><div class="cover-art">✳</div><h4>A good idea stays with you.</h4><p>Keep your next listen close.</p></div>`;
 case 'list': return `<div class="demo-list ${v==='segmented'?'rounded':''}">${(v==='segmented'?['Playback','Downloads','Haptics']:['The art of paying attention']).map(t=>`<div class="list-row"><div class="cover ${v==='episode'?'art':''}">${v==='episode'?'b':'◈'}</div><div class="list-copy"><strong>${t}</strong>${v==='single'?'':`<small>${v==='episode'?'Brink conversations · 32 min':'Choose what works for you'}</small>`}</div>${icon('▷','small outlined','data-play')}</div>`).join('')}</div>`;
 case 'divider': return v==='vertical'?'<div class="vertical-divider"><span>‹</span><hr><span>▷</span><hr><span>›</span></div>':'<div class="divider-demo"><span>Episode one</span><hr><span>Episode two</span></div>';
 case 'carousel': return '<div class="carousel"><button data-action aria-label="First artwork">✳</button><button data-action aria-label="Second artwork">◉</button><button data-action aria-label="Third artwork">◇</button></div>';
 case 'sheet': return v==='modal'?button('Open bottom sheet','tonal','data-open-sheet'):'<div class="sheet-demo"><div class="drag-handle"></div><strong>Episode actions</strong><p>Swipe or expand to see more</p><button class="menu-item" data-open-sheet>▷ Play next</button></div>';
 case 'dialog': return button(v==='basic'?'Open basic dialog':'Replace library?','outlined','data-open-dialog');
 case 'scaffold': return '<div style="width:100%;max-width:235px;background:var(--panel);border:1px solid var(--line);border-radius:12px;overflow:hidden"><div class="appbar">‹　 Library　 ⋮</div><div class="skeleton" style="padding:18px"><span></span><span></span><span></span></div><div style="background:var(--soft);padding:10px;text-align:center;font-size:11px">Fixed controls</div></div>';
 case 'badge': return `<div class="badge-wrap">≋<span class="badge ${v==='dot'?'dot':''}">${v==='dot'?'':'12'}</span></div>`;
 case 'progress': return v==='linear'||v==='indeterminate'?`<div class="progress-track ${v==='indeterminate'?'indeterminate':''}"><span></span></div>`:v==='shape'?'<div class="loading-shape" aria-label="Illustrative loading animation"></div>':v.startsWith('wave')?`<div class="wave" ${v==='wave-circle'?'style="font-size:70px"':''} aria-label="Illustrative wavy progress">${v==='wave-circle'?'◌':'∿∿∿∿∿'}</div>`:`<div class="progress-circle ${v==='spin'?'spin':''}" aria-label="Progress preview"></div>`;
 case 'snackbar': return '<div class="snack"><span>Moment bookmarked</span><button data-action>UNDO</button></div>';
 case 'tooltip': return `<div class="tooltip-target">${icon('◷','tonal')}<div class="tooltip-label">${v==='rich'?'Pause playback after a set time':'Sleep timer'}</div></div>`;
 case 'field': return `<div class="field ${v==='filled'?'filled':''}"><label>Playlist name</label><input class="input" type="text" placeholder="A little curiosity" aria-label="Playlist name">${v==='supporting'?'<span class="supporting">Give this collection a name you’ll remember.</span>':''}</div>`;
 case 'search': return `<div class="search" style="flex:none;width:100%;border-radius:${v==='expanded'?'10':'25'}px"><span>⌕</span><input aria-label="Demo podcast search" placeholder="Search podcasts"><span>◉</span></div>`;
 case 'menu': return v==='exposed'?'<select aria-label="Playback quality"><option>Balanced</option><option>High quality</option><option>Data saver</option></select>':'<div class="demo-menu"><button class="menu-item" data-action>▷　Play next</button><button class="menu-item" data-action>＋　Add to playlist</button><button class="menu-item" data-action>⇩　Download</button></div>';
 case 'slider': return v==='range'?'<div class="range-pair"><label class="supporting">Minimum duration<input type="range" min="0" max="60" value="10" aria-label="Minimum duration"></label><label class="supporting">Maximum duration<input type="range" min="0" max="60" value="45" aria-label="Maximum duration"></label></div>':`<div class="slider-wrap"><div class="slider-value">${v==='stepped'?'40':'32'}%</div><input type="range" min="0" max="100" value="${v==='stepped'?'40':'32'}" step="${v==='stepped'?'20':'1'}" aria-label="Preview slider" data-range><div class="slider-labels"><span>0:00</span><span>45:00</span></div></div>`;
 case 'date': return `<div class="calendar" data-calendar="${v}"><strong>November 2026</strong>${['M','T','W','T','F','S','S'].map(x=>`<span>${x}</span>`).join('')}${Array.from({length:28},(_,i)=>`<button aria-label="November ${i+1}" aria-pressed="${i===7}">${i+1}</button>`).join('')}</div>`;
 case 'time': return v==='dial'?'<div class="progress-circle" style="width:115px;height:115px;background:var(--tint);border:0;display:grid;place-items:center"><input type="time" value="10:30" aria-label="Preview time" style="width:90px;border:0;background:transparent;color:var(--ink);font:inherit;font-size:13px"></div>':'<div class="time-digits"><input type="number" min="0" max="23" value="10" aria-label="Hour"><span>:</span><input type="number" min="0" max="59" value="30" aria-label="Minute"></div>';
 case 'typography': return '<div class="sample-typography"><strong>Stay curious.</strong><span>Google Sans · Material text roles</span></div>';
 case 'shapes': return '<div class="shape-samples"><i></i><i></i><i></i><i></i></div>';
 case 'motion': return `<div style="display:grid;justify-items:center;gap:10px">${icon('▷','large expressive','data-play')}<span class="supporting">Press for a web shape study</span></div>`;
 case 'haptics': return `<div class="gesture-demo"><span>⌁</span><p>Press · Selection · Confirm<br><span class="supporting">Actual feedback lives on the phone.</span></p></div>`;
 case 'surface': return '<div style="display:flex;gap:8px"><div class="demo-card" style="width:80px;height:80px">01</div><div class="demo-card elevated" style="width:80px;height:80px">02</div></div>';
 case 'refresh': return icon('↻','tonal','data-refresh');
 case 'transport': return `<div style="display:flex;align-items:center;gap:9px">${icon('1×','tonal small','data-action')}${icon('↶','plain small','data-action')}${icon('▷','large expressive','data-play')}${icon('↷','plain small','data-action')}${icon('◷','tonal small','data-open-dialog')}</div>`;
 case 'miniplayer': return `<div class="mini-player"><div class="cover art">b</div><div class="list-copy"><strong>The art of paying attention</strong><small>Brink conversations</small></div>${icon('▷','expressive','data-play')}</div>`;
 case 'grid': return '<div style="display:grid;grid-template-columns:repeat(3,1fr);gap:8px;width:210px">'+['✳','◉','◇','◈','☼','◎'].map((x,i)=>`<button class="cover" style="width:100%;height:58px;border:0;background:${['#263b30','#bbcead','#504e42'][i%3]};color:${i%3===1?'#213325':'#fff'}" data-action aria-label="Podcast ${i+1}">${x}</button>`).join('')+'</div>';
 case 'showheader': return '<div style="text-align:center;width:100%;padding:12px;background:linear-gradient(#9ebc9277,transparent);border-radius:12px"><div class="cover art" style="margin:auto;width:64px;height:64px;font-size:29px">b</div><strong style="display:block;font-size:14px;margin:10px 0 3px">Brink conversations</strong><span class="supporting">Ideas worth returning to</span></div>';
 default: return button('Try component','tonal');
 }
}
function renderCategories(){ $('#categories').innerHTML=categories.map(([id,label,symbol])=>`<button class="category ${category===id?'active':''}" data-category="${id}"><span class="category-icon">${symbol}</span><span>${label}</span><span>${id==='all'?catalog.length:catalog.filter(c=>c.category===id).length}</span></button>`).join(''); }
function render(){
 const q=$('#search').value.trim().toLowerCase(), status=$('#status').value;
 const items=catalog.filter(c=>(category==='all'||c.category===category)&&(!pinnedOnly||pins.has(c.id))&&(status!=='expressive'||c.expressive)&&(status!=='app'||c.app)&&(!q||`${c.id} ${c.name} ${c.api} ${c.usage} ${c.category}`.toLowerCase().includes(q)));
 $('#total-count').textContent=catalog.length;$('#result-count').textContent=`${items.length} ${items.length===1?'study':'studies'}`;$('#pin-count').textContent=pins.size;$('#family-heading').textContent=pinnedOnly?'Pinned components':category==='all'?'All components':category;
 $('#catalog').innerHTML=items.map(c=>`<article class="component" id="${c.id}" data-id="${c.id}"><div class="card-top"><span>${c.id}</span><button class="pin" data-pin="${c.id}" aria-label="${pins.has(c.id)?'Unpin':'Pin'} ${esc(c.name)}" aria-pressed="${pins.has(c.id)}">${pins.has(c.id)?'◆':'◇'}</button></div><div class="preview">${preview(c)}</div><div class="card-bottom"><div class="card-title"><h3>${esc(c.name)}</h3>${c.expressive?'<span class="expressive-tag">Expressive</span>':''}</div><code class="api" title="${esc(c.api)}">${esc(c.api)}</code><div class="card-actions"><button class="reference-button" data-copy="${c.id}">Copy ID ↗</button><button class="details-button" data-details="${c.id}">API & code →</button></div></div></article>`).join('');
 $('#empty').hidden=items.length>0;renderCategories();all('[data-indeterminate]').forEach(e=>e.indeterminate=true);
}
function toast(text){const el=$('#toast');el.textContent=text;el.classList.add('visible');clearTimeout(toast.timer);toast.timer=setTimeout(()=>el.classList.remove('visible'),2400);}
async function copy(text){try{await navigator.clipboard.writeText(text);toast('Copied to clipboard');}catch{const area=document.createElement('textarea');area.value=text;area.style.position='fixed';area.style.opacity='0';document.body.append(area);area.select();const ok=document.execCommand('copy');area.remove();toast(ok?'Copied to clipboard':'Copy unavailable. Select and copy the reference manually.');}}
function inspect(id){const c=catalog.find(x=>x.id===id);if(!c)return;inspected=c;$('#inspect-id').textContent=c.id;$('#inspect-name').textContent=c.name;$('#inspect-usage').textContent=c.usage;$('#inspect-api').textContent=c.api;$('#inspect-source').textContent=c.app?`android/app/src/main/java/club/cred/brink/${c.app}`:'Not yet used in Brink';$('#inspect-code').textContent=c.snippet;$('#inspect-docs').href=c.docs;$('#inspect-preview').innerHTML=preview(c);all('[data-indeterminate]',$('#inspector')).forEach(e=>e.indeterminate=true);if(!$('#inspector').open)$('#inspector').showModal();history.replaceState(null,'',`#${c.id}`);}
function reset(){category='all';pinnedOnly=false;$('#pin-filter').setAttribute('aria-pressed','false');$('#search').value='';$('#status').value='all';render();}
function openDemo(selector){const el=$(selector);if(!el.open)el.showModal();}
document.addEventListener('click',e=>{
 const b=e.target.closest('button');if(!b)return;
 if(b.dataset.category){category=b.dataset.category;render();return;}
 if(b.dataset.pin){const id=b.dataset.pin;pins.has(id)?pins.delete(id):pins.add(id);try{localStorage.setItem('brink-m3-pins',JSON.stringify([...pins]));}catch{}render();return;}
 if(b.dataset.copy){const c=catalog.find(x=>x.id===b.dataset.copy);copy(`${c.id} — ${c.name} (${c.api})`);return;}
 if(b.dataset.details){inspect(b.dataset.details);return;}
 if(b.hasAttribute('data-open-dialog')){openDemo('#demo-dialog');return;}
 if(b.hasAttribute('data-open-sheet')||b.hasAttribute('data-menu-toggle')){openDemo('#demo-sheet');return;}
 if(b.hasAttribute('data-close-demo')){b.closest('dialog').close();toast(b.textContent.trim()==='Cancel'?'Cancelled':'Demo action complete');return;}
 if(b.hasAttribute('data-toggle')){const checked=b.getAttribute('aria-pressed')==='true';b.setAttribute('aria-pressed',!checked);return;}
 if(b.hasAttribute('data-switch')){b.setAttribute('aria-checked',b.getAttribute('aria-checked')!=='true');return;}
 if(b.hasAttribute('data-play')){const playing=b.dataset.playing==='true';b.dataset.playing=String(!playing);b.textContent=playing?'▷':'Ⅱ';b.setAttribute('aria-label',playing?'Play preview':'Pause preview');return;}
 if(b.hasAttribute('data-remove-chip')){b.disabled=true;b.textContent='Removed';return;}
 const g=b.closest('[data-group]');if(g){if(g.dataset.group==='single')all('button',g).forEach(x=>x.setAttribute('aria-pressed',x===b));else b.setAttribute('aria-pressed',b.getAttribute('aria-pressed')!=='true');return;}
 const nav=b.closest('[data-nav]');if(nav){all('button',nav).forEach(x=>x.setAttribute('aria-selected',x===b));return;}
 const cal=b.closest('[data-calendar]');if(cal){if(cal.dataset.calendar!=='range')all('button',cal).forEach(x=>x.setAttribute('aria-pressed',false));b.setAttribute('aria-pressed',b.getAttribute('aria-pressed')!=='true');return;}
 if(b.hasAttribute('data-refresh')){b.animate([{transform:'rotate(0)'},{transform:'rotate(360deg)'}],{duration:500});toast('Demo collection refreshed');return;}
 if(b.hasAttribute('data-action')||b.hasAttribute('data-menu-toggle')||b.classList.contains('fab')||b.closest('.preview')&&b.classList.contains('button'))toast('Preview action selected');
});
document.addEventListener('input',e=>{if(e.target.matches('[data-range]'))e.target.closest('.slider-wrap').querySelector('.slider-value').textContent=`${e.target.value}%`;});
document.addEventListener('change',e=>{if(e.target.hasAttribute('data-radio'))all('[data-radio]',e.target.closest('.preview')).forEach(x=>x.checked=x===e.target);});
$('#search').addEventListener('input',render);$('#status').addEventListener('change',render);$('#reset').addEventListener('click',reset);$('#empty-reset').addEventListener('click',reset);
$('#pin-filter').addEventListener('click',()=>{pinnedOnly=!pinnedOnly;$('#pin-filter').setAttribute('aria-pressed',pinnedOnly);render();});
$('#theme').addEventListener('click',()=>{document.body.classList.toggle('dark');const dark=document.body.classList.contains('dark');$('#theme').setAttribute('aria-label',`Switch to ${dark?'light':'dark'} theme`);try{localStorage.setItem('brink-m3-theme',dark?'dark':'light');}catch{}});
$('#palette').addEventListener('change',()=>document.body.classList.toggle('artwork',$('#palette').value==='artwork'));
$('#close-inspector').addEventListener('click',()=>$('#inspector').close());$('#copy-reference').addEventListener('click',()=>inspected&&copy(`${inspected.id} — ${inspected.name}\nAndroid API: ${inspected.api}\n${inspected.usage}`));$('#copy-kotlin').addEventListener('click',()=>inspected&&copy(inspected.snippet));$('#copy-link').addEventListener('click',()=>inspected&&copy(`${location.origin}${location.pathname}#${inspected.id}`));
document.addEventListener('keydown',e=>{if(e.key==='/'&&!['INPUT','TEXTAREA','SELECT'].includes(document.activeElement.tagName)&&!$('dialog[open]')){e.preventDefault();$('#search').focus();}});
for(const d of all('dialog'))d.addEventListener('click',e=>{if(e.target===d){const r=d.getBoundingClientRect();if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)d.close();}});
window.addEventListener('hashchange',()=>inspect(decodeURIComponent(location.hash.slice(1))));
try{document.body.classList.toggle('dark',localStorage.getItem('brink-m3-theme')==='dark');}catch{}
render();if(location.hash)inspect(decodeURIComponent(location.hash.slice(1)));
