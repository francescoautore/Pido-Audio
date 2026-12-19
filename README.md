# Pido Audio

AudioOrdine è un’app Android per ascoltare e organizzare musica e registrazioni vocali. Analizza gli audio sul dispositivo con YAMNet e assegna una categoria modificabile. L’app conserva le copie importate in uno spazio privato e permette di rinominarle, raccoglierle in cartelle e aggiungerle alle playlist.

## Scarica per Android

[AudioOrdine.apk](./AudioOrdine.apk?raw=true)

## Compilazione

Servono Java, Python 3, `curl`, `unzip`, Android SDK Platform 35 e Android SDK Build Tools 35.0.0. Dalla radice del progetto, scarica le dipendenze in `deps/`:

```sh
mkdir -p deps
maven=https://repo.maven.apache.org/maven2
curl -fL "$maven/org/eclipse/jdt/ecj/3.37.0/ecj-3.37.0.jar" -o deps/ecj.jar
for name in tensorflow-lite tensorflow-lite-api; do
  curl -fL "$maven/org/tensorflow/$name/2.16.1/$name-2.16.1.aar" -o "deps/$name.aar"
done
cp deps/tensorflow-lite.aar deps/tflite.aar
unzip -p deps/tensorflow-lite.aar classes.jar > deps/runtime.jar
unzip -p deps/tensorflow-lite-api.aar classes.jar > deps/api.jar
```

Imposta `ANDROID_SDK_ROOT` sulla cartella dell’SDK Android e `APK_STORE_PASS` sulla password del keystore locale. La prima compilazione genera un keystore in `build/`.

```sh
export ANDROID_PLATFORM_JAR="$ANDROID_SDK_ROOT/platforms/android-35/android.jar"
export ANDROID_BUILD_TOOLS="$ANDROID_SDK_ROOT/build-tools/35.0.0"
./build-app.sh
```

L’APK generato è compatibile con Android 8.0 o successivo. Conserva il keystore e la password localmente per poter firmare gli aggiornamenti con la stessa chiave.
