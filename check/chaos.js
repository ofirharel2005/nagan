// every outside service failing in every way: does each screen still come, and how fast?  node chaos.js page.html [kind] [mode] [host]
const{device,settle,World,nap}=require("./drive.js");
(async()=>{require("fs").mkdirSync("/tmp/audit",{recursive:true});const[,,page,kind="tv",only,host0]=process.argv;let port=9600+Math.floor(Math.random()*150)*2,bad=0;
 const hosts=host0?[host0]:["api.themoviedb.org","image.tmdb.org","raw.githubusercontent.com","serieshubandwatchlist-default-rtdb.europe-west1.firebasedatabase.app","v3-cinemeta.strem.io","*","prov.test"];
 for(const mode of only?[only]:["down","hang","junk","cut"])for(const host of hosts){port+=2;
  const w=World({port,mbps:80});w.page=page;w.coll=true;await w.start();const dir="/tmp/w_chaos_"+port,d=await device(w,kind,dir),p=d.p;
  await d.go();await nap(400);await settle(d,{track:"abcd1234abcd1234"});await p.evaluate(()=>sessionStorage.setItem("who","1"));
  await d.go();await nap(1500);await p.evaluate(async()=>{await fullList("series");await fullList("vod");for(const k of["get_series_categories","get_vod_categories"])await api(k)});await nap(500);
  w.bad={[host]:mode};d.errs.length=0;const out=[];
  const step=async(name,act,ready,max=20000)=>{const t=Date.now();let r;try{await act();await p.waitForFunction(ready,null,{timeout:max,polling:50});r=Date.now()-t}catch(e){r="STUCK";bad++;await p.screenshot({path:`/tmp/audit/chaos_${kind}_${mode}_${host.slice(0,8)}_${name}.png`}).catch(()=>{})}if(r=="STUCK"||r>5000)out.push(name+" "+r)};
  const ev=f=>()=>p.evaluate(f),cards=()=>document.querySelectorAll("main .card").length>5;
  await step("home",()=>d.go(),cards);
  await step("series",ev(()=>{home("series")}),()=>document.querySelectorAll(".catgrid button").length>3);
  await step("cat",ev(()=>{document.querySelector('[data-k="cat:all"]').click()}),cards);
  await step("mine",ev(()=>{home("mine")}),cards);
  await step("show",ev(async()=>{home("home");const l=await fullList("series");open("show",{item:norm("series",l[111])})}),host=="prov.test"?()=>/לא הצלחתי/.test(document.querySelector("main").innerText)||document.querySelectorAll(".ecard").length>3:()=>document.querySelectorAll(".ecard").length>3&&document.querySelector(".hero button"),40000);
  await step("film",ev(async()=>{home("home");const l=await fullList("vod");open("film",{item:norm("vod",l[41])})}),()=>document.querySelector(".hero button"));
  await nap(1500);
  await step("search",ev(()=>{home("search")}),()=>document.querySelector("main input"));
  await step("find",async()=>{await p.evaluate(()=>{const q=document.querySelector("main input");q.value="אבא";q.dispatchEvent(new Event("input",{bubbles:true}))})},()=>document.querySelectorAll("main .card").length>0);
  await step("ratings",ev(async()=>{home("home");const l=await fullList("series");open("ratings",{item:norm("series",l[111])})}),()=>!document.querySelector("main .spin,main .load")&&document.querySelector("main").innerText.length>10);
  await step("account",ev(()=>{open("account")}),()=>document.querySelector("[data-k=untrack]"));
  await step("back",ev(()=>{home("home")}),cards);
  console.log(kind,mode,host.slice(0,24),out.length?out.join(" | "):"ok","hits",w.badHits||0,"errs",[...new Set(d.errs)]);if(d.errs.length)bad++;
  await d.c.close();w.stop();require("fs").rmSync(dir,{recursive:true,force:true})}
 console.log("BAD",bad);process.exit(0)})();
