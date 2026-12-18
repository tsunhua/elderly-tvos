#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
MAC_DIR="$ROOT_DIR/mac-tv"
APP_NAME="酷玩 TV.app"
BUILD_APP="$MAC_DIR/build/$APP_NAME"
INSTALL_DIR="${INSTALL_DIR:-/Applications}"

rm -rf "$BUILD_APP"
mkdir -p "$BUILD_APP/Contents/MacOS" "$BUILD_APP/Contents/Resources"

echo "Compiling native Swift macOS app..."
swiftc -O -parse-as-library "$MAC_DIR/src/main.swift" \
  -framework Cocoa -framework WebKit \
  -o "$BUILD_APP/Contents/MacOS/KuwanTV" 2>/dev/null || \
swiftc -O "$MAC_DIR/src/main.swift" \
  -framework Cocoa -framework WebKit \
  -o "$BUILD_APP/Contents/MacOS/KuwanTV"

cat > "$BUILD_APP/Contents/Info.plist" << 'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key>
  <string>酷玩 TV</string>
  <key>CFBundleDisplayName</key>
  <string>酷玩 TV</string>
  <key>CFBundleIdentifier</key>
  <string>com.kuwantv.macos</string>
  <key>CFBundleVersion</key>
  <string>1.0.0</string>
  <key>CFBundleShortVersionString</key>
  <string>1.0.0</string>
  <key>CFBundleExecutable</key>
  <string>KuwanTV</string>
  <key>CFBundleIconFile</key>
  <string>AppIcon</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>LSMinimumSystemVersion</key>
  <string>12.0</string>
  <key>NSHighResolutionCapable</key>
  <true/>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key>
    <true/>
  </dict>
</dict>
</plist>
EOF

cp "$MAC_DIR/resources/server.py" "$BUILD_APP/Contents/Resources/server.py"
cp "$MAC_DIR/resources/tv.html" "$BUILD_APP/Contents/Resources/tv.html"
cp "$MAC_DIR/resources/remote.html" "$BUILD_APP/Contents/Resources/remote.html"
cp "$MAC_DIR/resources/logo.png" "$BUILD_APP/Contents/Resources/logo.png"
if [ -f "$MAC_DIR/resources/AppIcon.icns" ]; then
  cp "$MAC_DIR/resources/AppIcon.icns" "$BUILD_APP/Contents/Resources/AppIcon.icns"
fi
cp "$ROOT_DIR/hls.min.js" "$BUILD_APP/Contents/Resources/hls.min.js"
cp "$ROOT_DIR/qrcode.min.js" "$BUILD_APP/Contents/Resources/qrcode.min.js"
chmod +x "$BUILD_APP/Contents/Resources/server.py"

if [ -w "$INSTALL_DIR" ]; then
  rm -rf "$INSTALL_DIR/$APP_NAME"
  cp -R "$BUILD_APP" "$INSTALL_DIR/$APP_NAME"
  echo "Installed: $INSTALL_DIR/$APP_NAME"
else
  echo "Built: $BUILD_APP"
fi
