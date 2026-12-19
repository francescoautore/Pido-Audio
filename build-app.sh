#!/usr/bin/env bash
set -euo pipefail

platform="${ANDROID_PLATFORM_JAR:?Set ANDROID_PLATFORM_JAR to an Android 35 android.jar}"
bin="${ANDROID_BUILD_TOOLS:?Set ANDROID_BUILD_TOOLS to the Android build tools directory}"
ecj=deps/ecj.jar
out=build
mkdir -p "$out/java" "$out/dex" "$out/native"
"$bin/aapt2" compile --dir app/res -o "$out/resources.zip"
"$bin/aapt2" link -I "$platform" --manifest app/AndroidManifest.xml \
    -A app/assets -0 tflite -o "$out/resources.apk" "$out/resources.zip"
find app/src -name '*.java' -print > "$out/sources"
java -jar "$ecj" -8 -proc:none -nowarn -classpath "$platform:deps/runtime.jar:deps/api.jar" \
    -d "$out/java" @"$out/sources"
jar_files=()
while IFS= read -r -d '' class_file; do jar_files+=("$class_file"); done < <(find "$out/java" -name '*.class' -print0)
"$bin/d8" --release --min-api 26 --lib "$platform" --output "$out/dex" \
    deps/runtime.jar deps/api.jar "${jar_files[@]}"
unzip -oq deps/tflite.aar 'jni/*' -d "$out/native"
python3 - <<'PY'
from pathlib import Path
from shutil import copyfile
from zipfile import ZipFile, ZIP_DEFLATED

build = Path('build')
copyfile(build / 'resources.apk', build / 'unsigned.apk')
with ZipFile(build / 'unsigned.apk', 'a', ZIP_DEFLATED) as apk:
    for dex in (build / 'dex').glob('classes*.dex'):
        apk.write(dex, dex.name)
    for library in (build / 'native' / 'jni').glob('*/*.so'):
        apk.write(library, f'lib/{library.parent.name}/{library.name}')
PY
"$bin/zipalign" -f -P 16 4 "$out/unsigned.apk" "$out/aligned.apk"
if [[ ! -f "$out/audioordine-signing.p12" ]]; then
    keytool -genkeypair -keystore "$out/audioordine-signing.p12" -storetype PKCS12 \
        -storepass "${APK_STORE_PASS:?Set APK_STORE_PASS}" -alias audioordine -keyalg RSA \
        -keysize 3072 -validity 10000 -dname "CN=AudioOrdine"
fi
"$bin/apksigner" sign --ks "$out/audioordine-signing.p12" --ks-key-alias audioordine \
    --ks-pass env:APK_STORE_PASS --out AudioOrdine.apk "$out/aligned.apk"
"$bin/apksigner" verify --verbose AudioOrdine.apk
