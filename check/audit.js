// every screen on every device: errors, things that go off the screen, broken words, Back.  node audit.js page.html [outdir]
const{device,settle,World,nap}=require("./drive.js"),fs=require("fs");
(async()=>{const[,,page,out="/tmp/audit"]=process.argv;fs.mkdirSync(out,{recursive:true});let bad=0;
 await Promise.all(["tv","phone","pc"].map(async(kind,n)=>{const w=World({port:9300+n*4+Math.floor(Math.random()*20)*12,mbps:80});w.page=page;w.coll=true;await w.start();const dir="/tmp/w_audit_"+kind,d=await device(w,kind,dir),p=d.p;
  const cons=[];p.on("console",m=>{if(m.type()=="error"&&!/Failed to load resource|net::ERR/.test(m.text()))cons.push(m.text().slice(0,160))});
  await d.go();await nap(400);await settle(d,{track:"abcd1234abcd1234"});await p.evaluate(()=>sessionStorage.setItem("who","1"));await d.go();await nap(5000);
  const S={
   home:()=>home("home"),live:()=>home("live"),vod:()=>home("vod"),series:()=>home("series"),
   cat:async()=>{home("series");await new Promise(r=>setTimeout(r,1500));document.querySelector('[data-k="cat:all"]').click()},
   mine:()=>home("mine"),marvel:()=>home("marvel"),search:()=>home("search"),
   results:async()=>{home("search");await new Promise(r=>setTimeout(r,500));const q=document.querySelector("main input");q.value="אבא";q.dispatchEvent(new Event("input",{bubbles:true}))},
   show:async()=>{home("home");open("show",{item:norm("series",(await fullList("series"))[111])})},
   film:async()=>{home("home");open("film",{item:norm("vod",(await fullList("vod"))[41])})},
   next:async()=>{home("home");open("film",{item:norm("vod",(await fullList("vod"))[41])});await new Promise(r=>setTimeout(r,4000));const b=document.querySelector(".morebox");if(!b)throw new Error("no continuation box");b.click()},
   ratings:async()=>{home("home");open("ratings",{item:norm("series",(await fullList("series"))[111])})},
   recap:async()=>{home("home");const b=norm("series",(await fullList("series"))[111]);const items=Array.from({length:8},(_,n)=>({key:`ep:${b.id}:${n}`,kind:"ep",id:String(n),ext:"mkv",name:"פרק "+(n+1),s:1,n:n+1,parent:b}));open("recap",{items,index:4})},
   spin:()=>{home("mine");open("spin",{})},account:()=>open("account"),who:()=>open("who"),prof:()=>open("prof",{id:"main"}),bgs:()=>open("bgs",{id:"main"}),chars:()=>open("chars",{id:"main"})};
  for(const[name,f]of Object.entries(S)){d.errs.length=0;cons.length=0;let e="";await p.evaluate(()=>{while(document.querySelector("dialog[open]"))document.querySelector("dialog[open]").close()});
   try{await p.evaluate(f)}catch(x){e=x.message.split("\n")[0].slice(0,120)}await nap(name=="next"||name=="home"?3500:3000);
   const r=await p.evaluate(()=>{const v=[],m=document.querySelector("main"),t=m.innerText;if(t.trim().length<3&&!m.querySelector("img,input"))v.push("empty screen");
     for(const x of["undefined","NaN","[object","null","משהו השתבש","לא הצלחתי"])if(new RegExp("(^|\\s)"+x.replace("[","\\[")).test(t))v.push("says "+x);
     if(m.scrollWidth-m.clientWidth>2)v.push("sideways "+(m.scrollWidth-m.clientWidth));
     if(/טוען…/.test(t))v.push("still loading");
     let off=0,who="";for(const b of m.querySelectorAll("button,input,select,h1,h2")){const q=b.getBoundingClientRect(),s=getComputedStyle(b);if(!q.width||!q.height||s.visibility=="hidden"||s.position=="fixed")continue;if(b.closest(".rail,.row,.cats,.genres,[class*=rail],[class*=row],dialog"))continue;let pr=b.parentElement,sc=false;while(pr&&pr!=m){if(/(auto|scroll)/.test(getComputedStyle(pr).overflowX))sc=true;pr=pr.parentElement}if(sc)continue;if(q.left<-3||q.right>innerWidth+3){off++;who=who||(b.className+":"+b.textContent.slice(0,20))}}if(off)v.push("off screen "+off+" "+who);
     if(document.documentElement.classList.contains("tv")&&!m.contains(document.activeElement)&&!document.activeElement?.closest("nav,dialog"))v.push("nothing in focus");return v});
   await p.screenshot({path:`${out}/${kind}_${name}.png`});
   const all=[e,...r,...new Set(d.errs),...new Set(cons)].filter(Boolean);if(all.length){bad++;console.log(kind,name,all.join(" | "))}
   }
  await d.c.close();w.stop();fs.rmSync(dir,{recursive:true,force:true})}));
 console.log("BAD",bad);process.exit(0)})();
