// Provider on/off switches, install status and M3U Live TV.
// Loaded after the main script in index.html and uses its helpers ($, esc, D, provCall, play state).

function loadJson(key,fallback){try{const v=JSON.parse(localStorage.getItem(key));return v==null?fallback:v}catch(e){return fallback}}
function saveJson(key,v){try{localStorage.setItem(key,JSON.stringify(v));return true}catch(e){return false}}

const OFF=new Set((loadJson("provOff1",[])||[]));
window.PROVIDER_OFF=OFF;
// providers the manifest flags as broken upstream are listed but start switched off (decided once per provider)
function applyProviderDefaults(){
  const seen=new Set(loadJson("provSeen1",[])||[]);let ch=false;
  PROVS.forEach(p=>{if(!seen.has(p.id)){seen.add(p.id);if(p.upDisabled)OFF.add(p.id);ch=true}});
  if(ch){saveJson("provSeen1",[...seen]);saveJson("provOff1",[...OFF])}
}

// ---- settings ----
const swRow=(attr,id,name,note,on,extra)=>`<div class="set-row"><div class="set-row-text"><b>${esc(name)}</b>${note?`<small>${esc(note)}</small>`:""}</div>${extra||""}<button class="set-switch${on?" on":""}" ${attr}="${esc(id)}" role="switch" aria-checked="${!!on}" aria-label="${esc(name)}"></button></div>`;

function renderProvStat(){
  const el=$("#provStat");if(!el)return;
  const st=(window.VegaHub&&VegaHub.installState&&VegaHub.installState())||{};
  const n=PROVS.length;
  let head,sub;
  if(st.running&&st.total){head="Installing providers…";sub=Math.min(st.done,st.total)+" / "+st.total+" modules cached"}
  else if(st.finished&&!st.failed){head=n+" providers installed";sub="Cached on this device — playback starts instantly"}
  else if(st.finished&&st.failed){head=n+" providers (some modules missing)";sub="Reconnect and reopen the app to finish installing"}
  else{head=n+" providers";sub="Preparing…"}
  el.innerHTML='<div class="set-row-text"><b>'+esc(head)+'</b><small>'+esc(sub)+'</small></div>';
}
function renderDefProvs(){
  const box=$("#defProvBox");if(!box)return;
  const cur=getDefProvs(),opts=PROVS.filter(p=>!OFF.has(p.id)).slice().sort((a,b)=>a.pname.localeCompare(b.pname));
  const rows=[0,1,2,3,4].map(i=>{
    const sel=cur[i]||"";
    const o='<option value="">— none —</option>'+opts.map(p=>`<option value="${esc(p.id)}"${p.id===sel?" selected":""}>${esc(p.pname)}</option>`).join("");
    return `<div class="set-row"><div class="set-row-text"><b>${i+1}${i===0?" · tried first":""}</b></div><select class="def-sel" data-def="${i}">${o}</select></div>`;
  }).join("");
  box.innerHTML='<div class="set-row"><div class="set-row-text"><small>Tried first, in this order, for every title. If none of them has it, the other providers are used automatically.</small></div></div>'+rows+
    '<div class="set-row"><div class="set-row-text"><b>Reset order</b><small>Castle · MovieBox Web · 1Flex · HdHub4u · MX Player</small></div><button class="def-reset" id="defReset">Reset</button></div>';
}
function renderSources(){
  const list=$("#provList");if(!list)return;
  applyProviderDefaults();
  renderProvStat();
  list.innerHTML=PROVS.map(p=>swRow("data-prov",p.id,p.pname,(p.vtype?p.vtype+" · ":"")+"stream + download"+(p.upDisabled?" · flagged broken upstream":""),!OFF.has(p.id))).join("");
  renderDefProvs();
}
window.addEventListener("vega:install",renderProvStat);
const defBox=$("#defProvBox");if(defBox){
  defBox.onchange=e=>{
    if(!e.target.classList.contains("def-sel"))return;
    const vals=[...defBox.querySelectorAll(".def-sel")].map(x=>x.value).filter(Boolean);
    setDefProvs(vals);renderDefProvs();
  };
  defBox.onclick=e=>{if(e.target.id==="defReset"){setDefProvs(DEF_FALLBACK.slice());renderDefProvs()}};
}
const providerList=$("#provList");if(providerList)providerList.onclick=e=>{
  const k=e.target.dataset.prov;if(!k)return;
  OFF.has(k)?OFF.delete(k):OFF.add(k);
  saveJson("provOff1",[...OFF]);window.PROVIDER_OFF=OFF;renderSources();
  // Refresh the catalogue immediately so enabled/disabled providers take effect
  // without requiring an app restart.
  if(typeof reset==="function")reset();
};
// ---- Live TV ----
let LISTS=loadJson("m3u1",[]);          // {id,name,url} or {id,name,text}
let LIST_ID="",CHANNELS=[],SHOWN=0,SHOW_MAX=200,LIVE_REQ=0;
const liveMsg=t=>{$("#liveMsg").textContent=t||""};
// XXX / porn / erotic channels are always dropped; generic "18+" / "adult" groups are dropped only while the lock is ON.
const channelAllowed=c=>{const n=c.name+" "+c.group;
  if(/\b(xxx|porn\w*|erotic\w*)(?![a-z0-9])/i.test(n))return false;
  return !STRICT||!/\b(18\+|adults?)(?![a-z0-9])/i.test(n)};

function openLive(){
  renderTabs();
  if(!LIST_ID&&LISTS.length)selectList(LISTS[0].id);
  else renderChannels();   // the adult-content lock may have changed
}
function renderTabs(){
  $("#m3uTabs").innerHTML=LISTS.map(l=>`<button class="sn${l.id===LIST_ID?" on":""}" data-id="${esc(l.id)}">${esc(l.name)}</button>`).join("")+
    (LIST_ID?'<button class="sn" data-reload="1">↻ Reload</button><button class="sn" data-remove="1">Remove</button>':"");
}
function clearChannels(){CHANNELS=[];$("#chList").innerHTML="";$("#liveFilters").hidden=true;$("#chMore").hidden=true}
async function selectList(id){
  const l=LISTS.find(x=>x.id===id);if(!l)return;
  const req=++LIVE_REQ;
  LIST_ID=id;clearChannels();renderTabs();liveMsg("Loading playlist…");
  try{
    const r=await provCall("loadPlaylist",l.url||"",l.text||"");
    if(req!==LIVE_REQ)return;
    if(!r.ok)throw new Error(r.error);
    useChannels(r);
  }catch(e){if(req===LIVE_REQ)liveMsg("Couldn't load "+l.name+": "+e.message)}
}
function useChannels(r){
  CHANNELS=r.channels;
  const skipped=[r.drmSkipped?r.drmSkipped+" DRM-protected":"",r.unsupportedSkipped?r.unsupportedSkipped+" unsupported":""].filter(Boolean);
  liveMsg((skipped.length?"Skipped "+skipped.join(" and ")+" channels. ":"")+(r.truncated?"Only the first 15000 channels are shown.":""));
  const groups=[...new Set(CHANNELS.map(c=>c.group).filter(Boolean))].sort();
  $("#chGroup").innerHTML='<option value="">All categories</option>'+groups.map(g=>`<option>${esc(g)}</option>`).join("");
  $("#chQ").value="";$("#liveFilters").hidden=false;SHOW_MAX=200;renderChannels();
}
function renderChannels(){
  const q=$("#chQ").value.trim().toLowerCase(),g=$("#chGroup").value;
  const hits=[];
  CHANNELS.forEach((c,i)=>{if((!g||c.group===g)&&(!q||c.name.toLowerCase().includes(q))&&channelAllowed(c))hits.push(i)});
  $("#chList").innerHTML=hits.slice(0,SHOW_MAX).map(i=>{
    const c=CHANNELS[i];
    return `<button class="ch" data-i="${i}">${/^https?:/i.test(c.logo)?`<img loading="lazy" src="${esc(c.logo)}" alt="" onerror="this.remove()">`:""}<span>${esc(c.name)}<small>${esc(c.group)}</small></span></button>`;
  }).join("")||(CHANNELS.length?'<div class="msg">No channels match.</div>':"");
  $("#chMore").hidden=hits.length<=SHOW_MAX;
}
async function addList(entry){
  const req=++LIVE_REQ;
  liveMsg("Loading playlist…");
  try{
    const r=await provCall("loadPlaylist",entry.url||"",entry.text||"");
    if(!r.ok)throw new Error(r.error);
    if(req!==LIVE_REQ)return;
    LISTS=LISTS.filter(l=>!(entry.url&&l.url===entry.url)).concat(entry);
    const saved=saveJson("m3u1",LISTS);
    LIST_ID=entry.id;clearChannels();renderTabs();useChannels(r);
    if(!saved)liveMsg("Too large to remember: this playlist will be gone after you close the app.");
    $("#m3uUrl").value="";
  }catch(e){liveMsg("Couldn't add the playlist: "+e.message)}
}
$("#m3uAdd").onclick=()=>{
  const url=$("#m3uUrl").value.trim();if(!url){liveMsg("Paste a playlist link first.");return}
  let name="Playlist";try{name=new URL(url).hostname}catch(e){}
  addList({id:String(Date.now()),name,url});
};
$("#m3uFileBtn").onclick=()=>$("#m3uFile").click();
$("#m3uFile").onchange=async e=>{
  const f=e.target.files[0];e.target.value="";if(!f)return;
  if(f.size>5*1024*1024){liveMsg("That file is over 5 MB. Add it by link instead.");return}
  addList({id:String(Date.now()),name:f.name.replace(/\.m3u8?$/i,""),text:await f.text()});
};
$("#m3uTabs").onclick=e=>{
  const t=e.target.dataset;
  if(t.id)selectList(t.id);
  else if(t.reload)selectList(LIST_ID);
  else if(t.remove&&confirm("Remove this playlist?")){
    LISTS=LISTS.filter(l=>l.id!==LIST_ID);saveJson("m3u1",LISTS);LIST_ID="";LIVE_REQ++;
    clearChannels();liveMsg("");openLive();
  }
};
$("#chQ").oninput=()=>{SHOW_MAX=200;renderChannels()};
$("#chGroup").onchange=()=>{SHOW_MAX=200;renderChannels()};
$("#chMore").onclick=()=>{SHOW_MAX+=200;renderChannels()};
$("#chList").onclick=async e=>{
  const b=e.target.closest(".ch");if(!b)return;
  const c=CHANNELS[b.dataset.i];if(!c)return;
  if(!(window.Android&&Android.playNative)){liveMsg("Playback needs the Android app.");return}
  let type=c.type;
  if(!type){
    liveMsg("Opening "+c.name+"…");
    try{const r=await provCall("streamType",c.url,JSON.stringify(c.headers));if(!r.ok)throw new Error(r.error);type=r.type;liveMsg("")}
    catch(err){liveMsg("Couldn't open "+c.name+": "+err.message);return}
  }
  Android.playNative(JSON.stringify({title:c.name,baseTitle:c.name,path:"",movie:false,se:0,ep:0,epList:[],dubs:[],dubVers:[],dub:0,
    startPos:0,base:"",sources:[{url:c.url,type,q:0,headers:c.headers,provider:"Live TV",name:c.name}],subs:[]}));
};
