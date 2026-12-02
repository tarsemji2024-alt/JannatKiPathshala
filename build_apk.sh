#!/usr/bin/env bash
set -e

echo "=== 1. Zone.Identifier फाइलें हटाई जा रही हैं ==="
find . -name "*:Zone.Identifier" -type f -delete

echo "=== 2. हल्की APK के लिए assets से पुराने Vosk मॉडल हटाए जा रहे हैं ==="
rm -rf app/src/main/assets/vosk-models

echo "=== 3. Java की जाँच ==="
if ! command -v java >/dev/null 2>&1; then
    echo "ERROR: Java नहीं मिला। पहले चलाएँ: sudo apt update && sudo apt install -y openjdk-17-jdk unzip curl"
    exit 1
fi
java -version

echo "=== 4. Android SDK (local.properties) की जाँच ==="
if [ ! -f local.properties ]; then
    SDK_DIR=""
    for d in "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$HOME/android-sdk" "$HOME/Android/Sdk" "/usr/lib/android-sdk"; do
        if [ -n "$d" ] && [ -d "$d" ]; then
            SDK_DIR="$d"
            break
        fi
    done
    if [ -z "$SDK_DIR" ]; then
        echo "ERROR: Android SDK फोल्डर नहीं मिला।"
        echo "कृपया local.properties में सही पाथ लिखें, जैसे: echo 'sdk.dir=/home/minu/android-sdk' > local.properties"
        exit 1
    fi
    echo "sdk.dir=$SDK_DIR" > local.properties
    echo "local.properties बनाया गया: sdk.dir=$SDK_DIR"
fi

download_file() {
    local url="$1"
    local out="$2"
    if command -v curl >/dev/null 2>&1; then
        curl -fL "$url" -o "$out"
    elif command -v wget >/dev/null 2>&1; then
        wget -O "$out" "$url"
    else
        echo "ERROR: curl या wget नहीं मिला। चलाएँ: sudo apt install -y curl unzip"
        exit 1
    fi
}

echo "=== 5. Gradle Wrapper (8.7) की जाँच / निर्माण ==="
if [ ! -f "./gradlew" ] || [ ! -f "gradle/wrapper/gradle-wrapper.jar" ]; then
    G_HOME="$HOME/.gradle-dist/gradle-8.7"
    if [ ! -x "$G_HOME/bin/gradle" ]; then
        echo "Gradle 8.7 डाउनलोड किया जा रहा है..."
        mkdir -p "$HOME/.gradle-dist"
        download_file "https://services.gradle.org/distributions/gradle-8.7-bin.zip" "$HOME/.gradle-dist/gradle-8.7-bin.zip"
        unzip -qo "$HOME/.gradle-dist/gradle-8.7-bin.zip" -d "$HOME/.gradle-dist"
    fi
    "$G_HOME/bin/gradle" wrapper --gradle-version 8.7
fi

sed -i 's/\r$//' gradlew
chmod +x gradlew

echo "=== 6. हल्की APK बिल्ड शुरू ==="
./gradlew clean assembleDebug

echo ""
echo "=== BUILD COMPLETE (Lite APK) ==="
ls -lh app/build/outputs/apk/debug/app-debug.apk
echo "APK फाइल यहाँ है: app/build/outputs/apk/debug/app-debug.apk"
