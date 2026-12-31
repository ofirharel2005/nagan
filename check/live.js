// what is really published now: the file every device downloads is there, whole, and is the one that was released.  node live.js
const c=require("crypto"),fs=require("fs"),R="https://raw.githubusercontent.com/ofirharel2005/nagan/main/";
const sh=(u)=>require("child_process").execFileSync("curl",["-sSfL","--retry","3","--max-time","90",u],{maxBuffer:2e8});
let bad=0;const say=(ok,t)=>{if(!ok)bad++;console.log(ok?"ok ":"BAD",t)};
try{const v=JSON.parse(sh(R+"version.json?t="+Date.now()));console.log("released version",v.version);
 for(const[n,f]of[["screens",v.android.code],["android app",v.android.app],["windows",v.windows.code]])try{const b=sh(R+f.file);say(c.createHash("sha256").update(b).digest("hex")==f.sha256,n+" "+f.file);
  if(n=="screens"){for(const m of b.toString().matchAll(/<script>([\s\S]*?)<\/script>/g))new Function(m[1]);say(b.toString().includes(`content="${v.version}"`),"its version number")}}catch(e){say(false,n+" "+String(e.message).slice(0,120))}
 try{const b=sh(R+v.back.file);say(c.createHash("sha256").update(b).digest("hex")==v.back.sha256&&v.back.version<v.version,"the version to go back to, "+v.back.version)}catch(e){say(false,"the version to go back to")}
 for(const f of["anime","names","rates","genres"])try{JSON.parse(sh(R+"data/"+f+".json"));say(true,f+".json")}catch(e){say(false,f+".json "+String(e.message).slice(0,80))}
}catch(e){say(false,"version.json "+String(e.message).slice(0,120))}
console.log("BAD",bad);process.exit(bad?1:0);
