// The whole outside world of the app, on this machine: the provider, TMDB, Cinemeta, the picture servers, GitHub and Firebase,
// with the real catalogue (names and numbers), real picture weights, delays, and one line of limited speed for everything.
const fs=require("fs"),http=require("http"),http2=require("http2"),path=require("path"),zlib=require("zlib");
const K=fs.mkdtempSync(require("os").tmpdir()+"/chk");require("child_process").execSync(`openssl req -x509 -newkey rsa:2048 -nodes -days 3 -subj /CN=localhost -keyout ${K}/key.pem -out ${K}/cert.pem`,{stdio:"ignore"});
const R=path.join(__dirname,"..");
module.exports=function(o={}){
 const w={page:o.page,mbps:o.mbps||40,log:[],db:{},streams:new Set(),count:{},bytes:{},lag:{prov:350,tmdb:90,cine:160,pic:45,git:120,fb:90,...o.lag},provPics:!!o.provPics,blankPics:!!o.blankPics,down:{}};
 // an invented catalogue: nothing here is anybody's real list
 const imdb={},L=[],WORDS=["אבא","בית","דרך","לילה","ים","אור","סוד","חבר","עיר","כוכב","זמן","שער"],G=["Drama","Comedy,Romance","Action,Crime","Animation,Adventure"];
 for(const[title,count,first]of[["== סדרות",3000,1e6],["== סרטים",5000,2e6]]){L.push(title);for(let n=0;n<count;n++){const y=1980+n%46,name=`${WORDS[n%12]} ${WORDS[(n*7+3)%12]} ${n} (${y})`,no=first+n;imdb[no]=[no,60+n%35,y,first==1e6?"s":"m",G[n%4],"Title "+n];L.push(name+" | "+(n%9?"tt"+no:"-"))}}
 // ---- the provider's catalogue
 let kind="series";const series=[],vod=[],byName=new Map(),plot="משפחה קטנה מגלה סוד ישן שמשנה את כל מה שידעה על עצמה, ויוצאת לדרך ארוכה כדי להבין מה באמת קרה באותו הלילה. ".repeat(3);
 const clean=n=>n.replace(/[\s"'״׳:,.\-–!?()]+/g,"").toLowerCase();
 const add=(k,name,tt)=>{const n=clean(name.replace(/\s*\(\d{4}\)\s*$/,""));if(n&&tt){const l=byName.get(k+n)||[];l.push({tt,name});byName.set(k+n,l)}};
 for(const l of L){if(l.startsWith("==")){kind=l.includes("סרטים")?"vod":"series";continue}const at=l.lastIndexOf(" | ");if(at<0)continue;
  const name=l.slice(0,at),m=l.slice(at+3).match(/^tt(\d+)/),tt=m?+m[1]:0,to=kind=="series"?series:vod,n=to.length,h=(n*7919)%99991;
  const img=w.blankPics&&n%3==0?"http://prov.test:8080/images/blank.jpg":w.provPics?`http://prov.test:8080/images/${kind}${n}.jpg`:`https://image.tmdb.org/t/p/w600_and_h900_bestv2/${kind}${n}.jpg`;
  add(kind=="series"?"tv":"movie",name,tt);if(tt&&imdb[tt])add(kind=="series"?"tv":"movie",imdb[tt][5],tt);
  if(kind=="series")to.push({num:n,name,series_id:20000+n,cover:img,plot,cast:"דנה לוי, אבי כהן, נועה בר, רון גל",director:"",genre:"",releaseDate:"",last_modified:String(1766000000-n*600),rating:"7",backdrop_path:[`https://image.tmdb.org/t/p/w1280/b${n}.jpg`],youtube_trailer:"",episode_run_time:"45",category_id:String(1+h%24)});
  else to.push({num:n,name,stream_type:"movie",stream_id:50000+n,stream_icon:img,rating:"6.5",added:String(1766000000-n*600),is_adult:"0",category_id:String(1+h%30),container_extension:"mkv",custom_sid:null,direct_source:""})}
 w.series=series;w.vod=vod;
 const cat=(n,first)=>Array.from({length:n},(_,i)=>({category_id:String(i+1),category_name:first[i]||"קטגוריה "+(i+1),parent_id:0}));
 const prov=q=>{switch(q.action){
  case undefined:return{user_info:{auth:1,status:"Active",exp_date:"1999999999",max_connections:"2"},server_info:{}};
  case"get_series_categories":return cat(24,["סדרות אנימה","קומדיה","Disney+","HBO Max","דרמה","נטפליקס"]);
  case"get_vod_categories":return cat(30,["סרטי אקשן","קומדיה","Disney+","HBO Max","דרמה","אימה"]);
  case"get_live_categories":return cat(6,["ישראל","ספורט"]);case"get_live_streams":return[];
  case"get_series":return q.category_id?series.filter(x=>x.category_id==q.category_id):series;
  case"get_vod_streams":return q.category_id?vod.filter(x=>x.category_id==q.category_id):vod;
  case"get_series_info":{const s=series[q.series_id-20000];return{info:{...s,tmdb_id:""},seasons:[],episodes:Object.fromEntries([1,2].map(a=>[a,Array.from({length:10},(_,n)=>({id:String(q.series_id*100+a*10+n),episode_num:n+1,season:a,title:"פרק "+(n+1),container_extension:"mkv",info:{plot,movie_image:s?.cover}}))]))}}
  case"get_vod_info":return{info:{plot,cast:"דנה לוי",releasedate:"2020-01-01",backdrop_path:[]},movie_data:{container_extension:"mkv"}};
  default:return[]}};
 const zeros=n=>Buffer.alloc(n),png1=Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==","base64"),
  pics=Object.fromEntries([["w185",14336],["w342",34816],["w500",63488],["w780",128000],["w1280",194560],["original",900000],["prov",97280]].map(([n,size])=>[n,Buffer.concat([png1,zeros(size-png1.length)])])),logo=png1;
 // ---- TMDB: a title's number there is its IMDb number
 const images=JSON.stringify({id:1,logos:Array.from({length:12},(_,i)=>({file_path:"/logo"+i+".png",iso_639_1:i<8?"en":"he",width:500,height:180,vote_average:5,vote_count:2,aspect_ratio:2.7})),backdrops:Array.from({length:60},(_,i)=>({file_path:"/back"+i+".jpg",iso_639_1:i%3?"en":null,width:3840,height:2160,vote_average:5.3,vote_count:12,aspect_ratio:1.778}))});
 const tmdb=u=>{const p=u.pathname.replace(/^\/3/,""),q=u.searchParams;let m;
  if(m=p.match(/^\/search\/(tv|movie)$/)){const y=q.get("first_air_date_year")||q.get("year"),l=(byName.get(m[1]+clean(q.get("query")||""))||[]).slice(0,10).map(x=>{const e=imdb[x.tt],yy=(x.name.match(/\((\d{4})\)/)||[])[1]||e?.[2]||2000,he=x.name.replace(/\s*\(\d{4}\)\s*$/,"");return{id:x.tt,name:he,title:he,original_name:e?.[5]||he,original_title:e?.[5]||he,first_air_date:yy+"-01-01",release_date:yy+"-01-01",genre_ids:[18],poster_path:"/p.jpg",backdrop_path:"/b.jpg"}}).filter(x=>!y||x.first_air_date.startsWith(y));return JSON.stringify({page:1,results:l})}
  if(/\/recommendations$/.test(p))return JSON.stringify({results:w.series.slice(100,112).concat(w.vod.slice(100,112)).map((x,n)=>{const m=x.name.match(/^(.*?)\s*\((\d{4})\)/),t=m?m[1]:x.name;return{id:900000+n+(p.startsWith("/movie")?0:100),name:t,title:t,first_air_date:(m?m[2]:"2020")+"-01-01",release_date:(m?m[2]:"2020")+"-01-01",vote_count:500,genre_ids:[18]}})});
  if(/\/images$/.test(p))return images;
  if(m=p.match(/^\/(tv|movie)\/(\d+)\/external_ids/))return JSON.stringify({id:+m[2],imdb_id:"tt"+m[2].padStart(7,"0")});
  if(m=p.match(/^\/find\/tt(\d+)/))return JSON.stringify({tv_results:[{id:+m[1]}],movie_results:[{id:+m[1]}]});
  if(/\/videos$/.test(p))return JSON.stringify({results:[{site:"YouTube",type:"Trailer",official:true,key:"abcdefgh123"}]});
  if(p=="/collection/7")return JSON.stringify({id:7,parts:[{id:1,title:"סרט ראשון",release_date:"1999-01-01"},{id:999991,title:"תור 2",release_date:"2023-05-01"},{id:999992,title:"תור 3",release_date:"2028-05-01"}]});
  if(w.coll&&(m=p.match(/^\/movie\/(\d+)$/))&&+m[1]!=999991&&+m[1]!=999992)return JSON.stringify({id:+m[1],title:"x",release_date:"2020-01-01",belongs_to_collection:{id:7},genres:[]});
  if(m=p.match(/^\/(tv|movie)\/(\d+)$/)){const e=imdb[+m[2]];return JSON.stringify({id:+m[2],name:e?.[5]||"x",title:e?.[5]||"x",overview:plot,first_air_date:"2020-01-01",last_air_date:"2022-01-01",status:"Ended",seasons:[]})}
  return JSON.stringify({results:[],cast:[],crew:[]})};
 const fbAt=p=>{let v=w.db;for(const k of p.split("/").filter(Boolean))v=v?.[k];return v??null};
 const fbPut=(p,v)=>{let v0=w.db;const ks=p.split("/").filter(Boolean);while(ks.length>1){v0=v0[ks[0]]??={};ks.shift()}if(v&&v[".sv"])v=Date.now();if(v&&typeof v=="object")for(const k in v)if(v[k]&&v[k][".sv"])v[k]=Date.now();if(v===null)delete v0[ks[0]];else v0[ks[0]]=v};
 // ---- one line for everything: each answer waits its turn on the wire, in small pieces, as on a real connection
 let q=[],going=false;const pump=()=>{if(going)return;going=true;const step=()=>{const budget=w.mbps*125000/1000*4;let left=budget;while(left>0&&q.length){const j=q.shift();if(j.dead)continue;const n=Math.min(j.b.length-j.at,8192,left);if(n>0){try{j.r.write(j.b.subarray(j.at,j.at+n))}catch{continue}j.at+=n;left-=n;w.bytes[j.host]=(w.bytes[j.host]||0)+n}if(j.at>=j.b.length){try{j.r.end()}catch{}}else q.push(j)}
   if(q.length)setTimeout(step,4);else going=false};step()};
 const send=(r,host,body,type,lag,extra={},code=200)=>{const b=Buffer.isBuffer(body)?body:Buffer.from(body);setTimeout(()=>{if(r.destroyed||r.stream?.destroyed)return;const j={r,b,at:0,host};r.on("close",()=>{j.dead=true});try{r.writeHead(code,{"content-type":type,"access-control-allow-origin":"*","access-control-allow-methods":"GET,PATCH,PUT","access-control-allow-headers":"*","content-length":b.length,...extra})}catch{return}q.push(j);pump()},lag*(.7+Math.random()*.6))};
 const gz=s=>zlib.gzipSync(s,{level:1}),J={"content-encoding":"gzip"};
 const provBusy={n:0,wait:[]};
 function handle(req,res){
  const host=(req.headers[":authority"]||req.headers.host||"").replace(/:\d+$/,""),u=new URL(req.url,"https://"+host);
  const tick=(h,what)=>{w.count[h]=(w.count[h]||0)+1;w.log.push([Date.now(),h,what||u.pathname+u.search])};
  if(req.method=="OPTIONS"){res.writeHead(204,{"access-control-allow-origin":"*","access-control-allow-methods":"GET,PATCH","access-control-allow-headers":"*","access-control-max-age":"600"});return res.end()}
  /* a service that is not well: down (error), hang (never answers), junk (a page that is not data), cut (the connection breaks) */
  {const real=host=="app.local"&&(u.pathname=="/api"||u.pathname=="/img")?new URL(u.searchParams.get("u")).hostname:host;let m=w.bad?.[real]||(host!="app.local"||u.pathname!="/")&&real!="prov.test"&&w.bad?.["*"];
   if(m&&real!="app.local"){w.badHits=(w.badHits||0)+1;if(m=="hang")return;if(m=="cut")return req.stream?req.stream.close(2):req.socket.destroy();const J={"access-control-allow-origin":"*","content-type":"text/html"};if(m=="junk"){res.writeHead(200,J);return res.end("<html>Sorry</html>")}res.writeHead(503,J);return res.end("down")}}
  if(host=="app.local"){
   if(u.pathname=="/"){res.writeHead(200,{"content-type":"text/html; charset=utf-8"});return res.end(fs.readFileSync(typeof w.page=="function"?w.page(req):w.page))}
   if(u.pathname=="/api"||u.pathname=="/img"){const t=new URL(u.searchParams.get("u"));
    if(t.hostname=="prov.test"){tick("provider",(t.searchParams.get("action")||"login")+" "+(t.searchParams.get("series_id")||t.searchParams.get("vod_id")||t.searchParams.get("category_id")||""));if(u.pathname=="/img")return send(res,"provider",pics.prov,"image/png",w.lag.prov);return send(res,"provider",gz(JSON.stringify(prov(Object.fromEntries(t.searchParams)))),"application/json",w.lag.prov,J)}
    if(t.hostname=="raw.githubusercontent.com"&&/version.json/.test(t.pathname))return send(res,"github",JSON.stringify({version:1}),"application/json",w.lag.git);
    return send(res,"other","{}","application/json",50,{},404)}
   res.writeHead(404);return res.end()}
  if(host=="prov.test"){tick("provider pictures");return send(res,"provider pictures",pics.prov,"image/png",w.lag.provPic??w.lag.prov,{"last-modified":"Mon, 01 Dec 2025 00:00:00 GMT"})}
  if(host=="api.themoviedb.org"){tick("tmdb");return send(res,"tmdb",gz(tmdb(u)),"application/json",w.lag.tmdb,J)}
  if(host=="image.tmdb.org"){const s=u.pathname.split("/")[3]||"w500",png=u.pathname.endsWith(".png"),n=s.startsWith("w600")?"prov":pics[s]?s:"w500";tick("pictures "+(png?"logo":n));return send(res,"pictures "+(png?"logo":n),png?logo:pics[n],png?"image/png":"image/png",w.lag.pic,{"cache-control":"public, max-age=31536000"})}
  if(host=="images.metahub.space"){tick("metahub");return send(res,"metahub","","image/png",w.lag.pic,{},404)}
  if(host=="v3-cinemeta.strem.io"){tick("cinemeta");const m=u.pathname.match(/meta\/(\w+)\/tt(\d+)/);if(m){const e=imdb[+m[2]];return send(res,"cinemeta",gz(JSON.stringify({meta:{id:"tt"+m[2],name:e?.[5]||"Name "+m[2],imdbRating:e?String(e[1]/10):"6.1",genres:(e?.[4]||"Drama").split(","),description:plot,videos:m[1]=="series"?Array.from({length:60},(_,i)=>({id:"tt"+m[2]+":1:"+i,name:"Episode "+i,overview:plot,released:"2020-01-01T00:00:00.000Z",season:1,episode:i})):[]}})),"application/json",w.lag.cine,{...J,"cache-control":"max-age=3600"})}return send(res,"cinemeta",'{"metas":[]}',"application/json",w.lag.cine)}
  if(host=="raw.githubusercontent.com"){tick("github");const f=/Tracker\/main\/data\/imdb/.test(u.pathname)?"":/nagan\/main\/(data\/[\w./-]+)$/.test(u.pathname)?R+"/"+u.pathname.match(/main\/(.*)$/)[1]:"";return f&&fs.existsSync(f)?send(res,"github",gz(fs.readFileSync(f)),"text/plain",w.lag.git,{...J,"cache-control":"max-age=300"}):send(res,"github","404","text/plain",w.lag.git,{},404)}
  if(/firebasedatabase/.test(host)){
   const p=u.pathname.replace(/\.json$/,"");
   if(/event-stream/.test(req.headers.accept||"")){res.writeHead(200,{"content-type":"text/event-stream","access-control-allow-origin":"*","cache-control":"no-store"});res.write("event: put\ndata: "+JSON.stringify({path:"/",data:fbAt(p)})+"\n\n");const s={res,p};w.streams.add(s);res.on("close",()=>w.streams.delete(s));return}
   tick("firebase "+req.method,p.replace(/^\/s\/[^/]+/,""));
   if(req.method=="PATCH"){let t="";req.on("data",d=>t+=d);req.on("end",()=>{const b=JSON.parse(t),news={};for(const[k,v]of Object.entries(b)){fbPut(p+"/"+k,v);for(const s of w.streams){const full=(p+"/"+k).replace(/\/+/g,"/");if(full.startsWith(s.p+"/")){(news[[...w.streams].indexOf(s)]??={s,d:{}}).d[full.slice(s.p.length+1)]=v}}}
     setTimeout(()=>{for(const{s,d}of Object.values(news))try{s.res.write("event: patch\ndata: "+JSON.stringify({path:"/",data:d})+"\n\n")}catch{}},w.lag.fb/2);
     setTimeout(()=>{res.writeHead(204,{"access-control-allow-origin":"*"});res.end()},w.lag.fb)});return}
   return send(res,"firebase",JSON.stringify(fbAt(p)),"application/json",w.lag.fb)}
  tick("other "+host);return send(res,"other","{}","application/json",80,{},404)}
 const tls=http2.createSecureServer({key:fs.readFileSync(K+"/key.pem"),cert:fs.readFileSync(K+"/cert.pem"),allowHTTP1:true},handle),plain=http.createServer(handle);
 /* the browser is given this as its proxy, so every address in the world leads here and nothing leaves the machine */
 plain.on("connect",(req,sock,head)=>{const to=require("net").connect(o.port||9443,"127.0.0.1",()=>{sock.write("HTTP/1.1 200 OK\r\n\r\n");if(head.length)to.write(head);to.pipe(sock);sock.pipe(to)});to.on("error",()=>sock.destroy());sock.on("error",()=>to.destroy())});
 for(const s of[tls,plain]){s.on("error",()=>{});s.on("sessionError",()=>{});s.on("clientError",()=>{})}
 w.start=()=>Promise.all([new Promise(r=>tls.listen(o.port||9443,r)),new Promise(r=>plain.listen((o.port||9443)+1,r))]);
 w.stop=()=>{for(const s of w.streams)try{s.res.end()}catch{}tls.close();plain.close()};
 w.reset=()=>{w.log.length=0;w.count={};w.bytes={}};w.port=o.port||9443;
 w.imdb=imdb;w.lines=L;return w};
