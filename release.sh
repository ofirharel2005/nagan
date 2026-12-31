#!/bin/bash
# Usage: ./release.sh "what changed" [app]
# Prepares the version number in VERSION for the update button. With "app", the Android APK is rebuilt too
# (needed only when something under android/ changed; raise versionCode first).
set -e
cd "$(dirname "$0")"; V=$(cat VERSION); mkdir -p "r/$V"
sed -i "s/name=\"ui-version\" content=\"[0-9]*\"/name=\"ui-version\" content=\"$V\"/" ui/index.html
mkdir -p pc/core/ui android/app/src/main/assets
cp ui/index.html pc/core/ui/; cp ui/index.html android/app/src/main/assets/; echo "$V" > pc/core/version
cp ui/index.html "r/$V/index.html"
if [ "$2" = app ]; then (cd android && gradle --no-daemon --console=plain -q assembleRelease); cp android/app/build/outputs/apk/release/app-release.apk "r/$V/HanaganSheli.apk"; cp "r/$V/HanaganSheli.apk" tv.apk; fi
python3 - "$V" "$1" <<'P'
import sys,json,hashlib,base64,os,re
v,notes=int(sys.argv[1]),sys.argv[2]
sha=lambda f:hashlib.sha256(open(f,'rb').read()).hexdigest()
files={os.path.relpath(os.path.join(d,f),'pc/core').replace(os.sep,'/'):base64.b64encode(open(os.path.join(d,f),'rb').read()).decode() for d,_,fs in os.walk('pc/core') for f in fs}
json.dump({'version':v,'files':files},open(f'r/{v}/pc.json','w'))
old=json.load(open('version.json')) if os.path.exists('version.json') else {}
apk=f'r/{v}/HanaganSheli.apk'
code=int(re.search(r'versionCode (\d+)',open('android/app/build.gradle').read()).group(1))
app={'version':code,'file':apk,'sha256':sha(apk)} if os.path.exists(apk) else old['android']['app']
one=lambda f:{'file':f,'sha256':sha(f)}
back=old.get('back') if old.get('version')==v else ({'version':old['version'],**old['android']['code']} if old else None)
json.dump({'version':v,'notes':notes,'back':back,'android':{'code':one(f'r/{v}/index.html'),'app':app},'windows':{'code':one(f'r/{v}/pc.json')}},open('version.json','w'),ensure_ascii=False,indent=1)
P
