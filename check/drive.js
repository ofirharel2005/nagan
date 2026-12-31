let pw;for(const p of["playwright","/opt/npm-tools/node_modules/playwright"])try{pw??=require(p)}catch{}
const{chromium}=pw,World=require("./world.js"),fs=require("fs");
const nap=t=>new Promise(r=>setTimeout(r,t));
const KINDS={
 tv:{viewport:{width:960,height:540},deviceScaleFactor:2,userAgent:"Mozilla/5.0 (Linux; Android 11; AFTKA Build/RS8101; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Safari/537.36",slow:6,blink:"primaryPointerType=1,availablePointerTypes=1,primaryHoverType=1,availableHoverTypes=1",platform:"android"},
 phone:{viewport:{width:412,height:915},deviceScaleFactor:2.6,userAgent:"Mozilla/5.0 (Linux; Android 14; SM-S911B; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0.0.0 Mobile Safari/537.36",hasTouch:true,isMobile:true,slow:4,platform:"android"},
 pc:{viewport:{width:1240,height:800},deviceScaleFactor:1,slow:1,platform:"windows"}};
exports.nap=nap;exports.World=World;
exports.device=async function(w,kind,dir,o={}){
 const{slow,blink,platform,...opt}=KINDS[kind];if(!o.keep)fs.rmSync(dir,{recursive:true,force:true});
 const c=await chromium.launchPersistentContext(dir,{...opt,ignoreHTTPSErrors:true,proxy:{server:"http://127.0.0.1:"+(w.port+1)},args:["--allow-running-insecure-content","--ignore-certificate-errors","--disable-features=AutoupgradeMixedContent,LocalNetworkAccessChecks",...(blink?["--blink-settings="+blink]:[])]});
 await c.addInitScript(p=>{window.Native={about:()=>JSON.stringify({platform:p,app:51}),ready(){},update(){},play(j){window._played=j},downloads:()=>"{}",download(){},downloadDo(){}};
  window._long=[];try{new PerformanceObserver(l=>{for(const e of l.getEntries())_long.push([Math.round(e.startTime),Math.round(e.duration)])}).observe({type:"longtask",buffered:true})}catch{}},platform);
 const p=c.pages()[0]||await c.newPage(),errs=[];p.on("pageerror",e=>errs.push(e.message.slice(0,200)));
 const d={c,p,errs,slow:o.slow||slow,w};
 d.throttle=async()=>{const s=await c.newCDPSession(p);await s.send("Emulation.setCPUThrottlingRate",{rate:d.slow})};
 d.go=async()=>{await p.goto("https://app.local/",{waitUntil:"commit"});await p.waitForFunction(()=>document.querySelector("#main")||document.querySelector("main"),null,{timeout:60000})};
 /* what is on the screen now: how many pictures it has, and how many of them are there */
 d.pics=()=>p.evaluate(()=>{let n=0,ok=0;for(const c of document.querySelectorAll(".card")){const r=c.getBoundingClientRect();if(r.bottom<0||r.top>innerHeight||r.right<0||r.left>innerWidth)continue;const i=c.querySelector("img");n++;if(i&&i.complete&&i.naturalWidth)ok++}return[ok,n]});
 d.until=async(max=60000)=>{const t=Date.now();let first=0,cards=0;for(;;){const[ok,n]=await d.pics();if(n&&!cards)cards=Date.now()-t;if(ok&&!first)first=Date.now()-t;if(n&&ok==n)return{cards,first,all:Date.now()-t,n};if(Date.now()-t>max)return{cards,first,all:">"+max,n,ok};await nap(60)}};
 return d};
/* the state of a device on which the app has already been for days: ratings of the whole catalogue are ready */
exports.settle=async function(d,o={}){
 const w=d.w,day=Math.floor(Date.now()/864e5)-1,rates={};
 const names=JSON.parse(fs.readFileSync(__dirname+"/../data/names.json")),bare=t=>String(t||"").normalize("NFKD").replace(/\p{M}/gu,"").toLowerCase().replace(/ı/g,"i").replace(/&/g," and ").replace(/[^\p{L}\p{N}]+/gu,"");
 const L=w.lines;let kind="series",n=0;
 for(const l of L){if(l.startsWith("==")){kind=l.includes("סרטים")?"vod":"series";n=0;continue}const at=l.lastIndexOf(" | ");if(at<0)continue;const m=l.slice(at+3).match(/^tt(\d+)/),id=(kind=="series"?20000:50000)+n++,og=names[kind]?.[bare(l.slice(0,at))];
  const e=m?w.imdb[+m[1]]:null;rates[kind+":"+id]=[m?(e?(e[1]/10).toFixed(1):"6.1"):"",day,m?0:2,m?m[1]:""];if(og)rates[kind+":"+id][4]=og[0].join()+og[1].join()}
 await d.p.evaluate(async({rates,o})=>{
  localStorage.account=JSON.stringify({base:"http://prov.test:8080",user:"me",pass:"ok"});localStorage.tmdb='"0123456789abcdef0123456789abcdef"';if(o.omdb)localStorage.omdb='"abc"';
  if(o.track)localStorage.track=JSON.stringify({code:o.track});
  localStorage.profiles=JSON.stringify({main:{n:"אופיר",c:"#2b7fb8",at:1,born:0},ptest12345:{n:"בדיקה",c:"#d9822b",at:5,born:5}});
  localStorage.wantsSent=localStorage.hidesSent="1";
  const h={},f={};for(let k=0;k<14;k++){const id=20000+k*37,it={key:"series:"+id,kind:"series",id,name:"סדרה "+k,img:"https://image.tmdb.org/t/p/w600_and_h900_bestv2/series"+k*37+".jpg"},e={key:`ep:${id}:${id*100+10}`,kind:"ep",id:String(id*100+10),ext:"mkv",name:"פרק 1",s:1,n:1,parent:it};h[e.key]={item:e,pos:6e5,dur:24e5,at:Date.now()-k*36e5-6e5}}
  for(let k=0;k<25;k++){const id=50000+k*41;f["vod:"+id]={key:"vod:"+id,kind:"vod",id,name:"סרט "+k,img:"https://image.tmdb.org/t/p/w600_and_h900_bestv2/vod"+k*41+".jpg",ext:"mkv",fa:Date.now()-k*864e5}}
  localStorage.hist=JSON.stringify(h);localStorage.fav=JSON.stringify(f);
  const db=await new Promise((res,rej)=>{const r=indexedDB.open("hanagan",1);r.onupgradeneeded=()=>r.result.createObjectStore("lists");r.onsuccess=()=>res(r.result);r.onerror=()=>rej(r.error)});
  await new Promise(r=>{const t=db.transaction("lists","readwrite");t.objectStore("lists").put({base:"http://prov.test:8080",map:rates,v:2},"rates");t.oncomplete=r});db.close()},{rates,o});
};
exports.sum=w=>({requests:w.count,MB:Object.fromEntries(Object.entries(w.bytes).map(([k,v])=>[k,+(v/1e6).toFixed(2)])),totalMB:+(Object.values(w.bytes).reduce((a,b)=>a+b,0)/1e6).toFixed(1)});
