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
function provStatus(id){
  if(typeof PROV_OKT!=="undefined"&&PROV_OKT[id])return "✓ worked";
  const e=(typeof PROV_SERR!=="undefined"&&PROV_SERR[id])||(typeof PROV_ERR!=="undefined"&&PROV_ERR[id])||"";
  return e?("⚠ "+String(e).replace(/\s+/g," ").slice(0,70)):"not used yet";
}
function renderSources(){
  const list=$("#provList");if(!list)return;
  applyProviderDefaults();
  renderProvStat();
  list.innerHTML=PROVS.map(p=>swRow("data-prov",p.id,p.pname,(p.vtype?p.vtype+" · ":"")+(p.upDisabled?"flagged broken upstream · ":"")+provStatus(p.id),!OFF.has(p.id))).join("");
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
const LIVE_URL="https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8";
// Live TV combines two public lists: Free-TV and iptv-org (grouped by country; the adult list is never used).
const LIVE_URLS=[LIVE_URL,"https://iptv-org.github.io/iptv/index.country.m3u"];
// AnyFilm TV: its channel list is fetched live (stream links are short-lived, so channels open through its embed player).
async function loadAnyfilm(){
  const base="https://anyfilmtv.pages.dev";
  let list=[];
  try{const j=JSON.parse(await getFast(base+"/api/public/channels",15000));list=Array.isArray(j)?j:(j.channels||[])}catch(e){}
  if(!list.length){const j=JSON.parse(await getFast(base+"/api/channels",15000));list=Array.isArray(j)?j:[]}
  const ok=/^https?:/i;
  return {ok:true,channels:list.filter(c=>c&&c.id!=null&&c.name&&guardVerdict({title:String(c.name),genres:[c.category,c.group],logo:c.logo})!==2).map(c=>({
    name:String(c.name),group:"India",logo:ok.test(c.logo||"")?c.logo:"",headers:{},
    url:ok.test(c.embed||"")?c.embed:base+"/embed/"+encodeURIComponent(c.id)
  }))};
}

// Channels added by hand (always listed first, under the region in "group").
const EXTRA_CHANNELS=[
  {name:"Sony MAX",group:"India",logo:"https://commons.wikimedia.org/wiki/Special:FilePath/SONY_MAX_Logo_2022.png",type:"m3u8",headers:{},url:"https://drk6xq0vhn.gpcdn.net/hls/set_max_m4fb8dz2wp6kr9s_720/index.m3u8"}
];
const CATS=["All","News","Sports","Entertainment","Movies","Other"];
// The list is grouped by country only, so categories are guessed from channel names.
const CAT_RX=[["Sports",/sport|cricket|football|futbol|golf|racing/i],
  ["News",/news|ndtv|aaj ?tak|abp|republic|india today|india tv|times now|wion|sansad|24\b|cnn|bbc world|al ?jazeera|france ?24|dw\b/i],
  ["Movies",/movie|cinema|cine|film/i],
  ["Entertainment",/entertain|music|comedy|drama|kids|national|bharati|series|life/i]];
const catOf=n=>(CAT_RX.find(x=>x[1].test(n))||["Other"])[0];
let ALL=[],CHANNELS=[],CAT="All",SHOW_MAX=200,LOADING=false;
let REGION=loadJson("liveRegion","India");
const liveMsg=t=>{$("#liveMsg").textContent=t||""};
const channelAllowed=c=>{const n=c.name+" "+c.group;
  if(guardVerdict({title:c.name,group:c.group,logo:c.logo})===2)return false;
  return !STRICT||!/\b(18\+|adults?)(?![a-z0-9])/i.test(n)};

$("#setPanel h2").insertAdjacentHTML("afterend",'<div class="set-group"><div class="set-title">Live TV</div><div class="cardbox"><div class="set-row"><div class="set-row-text"><b>Region</b></div><select id="liveRegion" aria-label="Live TV region"></select></div></div></div>');
function fillRegions(){
  const all=[...new Set([REGION,...ALL.map(c=>c.group).filter(Boolean)])].sort((a,b)=>a==="India"?-1:b==="India"?1:a.localeCompare(b));
  $("#liveRegion").innerHTML=all.map(g=>`<option${g===REGION?" selected":""}>${esc(g)}</option>`).join("");
}
$("#liveRegion").onchange=e=>{REGION=e.target.value;saveJson("liveRegion",REGION);SHOW_MAX=200;renderChannels()};

async function loadChannels(){
  if(ALL.length||LOADING)return;
  LOADING=true;liveMsg("Loading channels…");
  try{
    const rs=await Promise.allSettled([loadAnyfilm(),...LIVE_URLS.map(u=>provCall("loadPlaylist",u,""))]);
    const seen=new Set(),merged=[];let lastErr="";
    for(const c of EXTRA_CHANNELS){merged.push(c);seen.add(c.url.split("?")[0].toLowerCase());seen.add(c.group+"|"+nrm(c.name))}
    for(const x of rs){
      if(x.status!=="fulfilled"||!x.value||!x.value.ok){lastErr=lastErr||(x.status==="fulfilled"?String(x.value&&x.value.error||"failed"):String(x.reason&&x.reason.message||x.reason));continue}
      for(const c of x.value.channels||[]){
        // restricted channels never enter the list, so they cannot show up in any region or search
        if(guardVerdict({title:c.name,group:c.group,logo:c.logo})===2)continue;
        const k1=String(c.url||"").split("?")[0].toLowerCase(),k2=(c.group||"")+"|"+nrm(c.name);
        if(seen.has(k1)||seen.has(k2))continue;
        seen.add(k1);seen.add(k2);merged.push(c);
      }
    }
    if(!merged.length)throw new Error(lastErr||"no channels found");
    ALL=merged;
    liveMsg("");fillRegions();renderChannels();
  }catch(e){liveMsg("Couldn't load channels: "+e.message+". Reopen this tab to retry.")}
  LOADING=false;
}
function openLive(){fillRegions();renderChannels();loadChannels()}
function renderChannels(){
  $("#catTabs").innerHTML=CATS.map(c=>`<button class="sn${c===CAT?" on":""}" data-cat="${c}">${c}</button>`).join("");
  $("#liveFilters").hidden=!ALL.length;
  const q=$("#chQ").value.trim().toLowerCase();
  CHANNELS=ALL.filter(c=>c.group===REGION&&(CAT==="All"||catOf(c.name)===CAT)&&c.name.toLowerCase().includes(q)&&channelAllowed(c));
  $("#chList").innerHTML=CHANNELS.slice(0,SHOW_MAX).map((c,i)=>`<button class="ch" data-i="${i}">${/^https?:/i.test(c.logo)?`<img loading="lazy" src="${esc(c.logo)}" alt="" onerror="this.remove()">`:""}<span>${esc(c.name)}</span></button>`).join("")||(ALL.length?'<div class="msg">No channels here.</div>':"");
  $("#chMore").hidden=CHANNELS.length<=SHOW_MAX;
}
$("#catTabs").onclick=e=>{const c=e.target.dataset.cat;if(c){CAT=c;SHOW_MAX=200;renderChannels()}};
$("#chQ").oninput=()=>{SHOW_MAX=200;renderChannels()};
$("#chMore").onclick=()=>{SHOW_MAX+=200;renderChannels()};
$("#chList").onclick=async e=>{
  const b=e.target.closest(".ch");if(!b)return;
  const c=CHANNELS[b.dataset.i];if(!c)return;
  if(!(window.Android&&Android.playNative)){liveMsg("Playback needs the Android app.");return}
  const embed=/youtube\.com|youtu\.be|twitch\.tv|anyfilmtv\.pages\.dev/i.test(c.url);
  let type=c.type;
  if(!type&&!embed){
    liveMsg("Opening "+c.name+"…");
    try{const r=await provCall("streamType",c.url,JSON.stringify(c.headers));if(!r.ok)throw new Error(r.error);type=r.type;liveMsg("")}
    catch(err){liveMsg("Couldn't open "+c.name+": "+err.message);return}
  }
  Android.playNative(JSON.stringify({live:true,embed,title:c.name,baseTitle:c.name,path:"",movie:false,se:0,ep:0,epList:[],dubs:[],dubVers:[],dub:0,
    startPos:0,base:"",sources:[{url:c.url,type,q:0,headers:c.headers,provider:"Live TV",name:c.name}],subs:[]}));
};
