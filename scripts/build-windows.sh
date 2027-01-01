#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
go=${GO_BIN:-go}
signer=${OSSLSIGNCODE:-osslsigncode}
if [[ -z ${GO_BIN:-} && -x "$root/.tools/go/bin/go" ]]; then go="$root/.tools/go/bin/go"; fi
if [[ -z ${OSSLSIGNCODE:-} && -x "$root/.tools/sign/usr/bin/osslsigncode" ]]; then signer="$root/.tools/sign/usr/bin/osslsigncode"; fi
export GOCACHE=${GOCACHE:-"$root/.cache/go"}
export GOPATH=${GOPATH:-"$root/.cache/gopath"}
mkdir -p "$GOCACHE" "$GOPATH" dist build/windows
cert=${RELAY_WINDOWS_CERT:-}
key=${RELAY_WINDOWS_KEY:-}
if [[ -z $cert && -z $key ]]; then
  mkdir -p .keys
  cert="$root/.keys/myphonelink-desktop-test.pem"
  key="$root/.keys/myphonelink-desktop-test.key"
  if [[ ! -f "$key" || ! -f "$cert" ]]; then
    (
      umask 077
      if [[ ! -f "$key" ]]; then openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$key"; fi
      extensions="$root/build/windows/test-publisher.ext"
      cat > "$extensions" <<'EXTENSIONS'
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature
extendedKeyUsage=codeSigning
EXTENSIONS
      openssl x509 -new -key "$key" -subj '/CN=MyPhoneLink Desktop Test/' -sha256 \
        -not_before 20240101000000Z -days 825 -extfile "$extensions" -out "$cert"
    )
  fi
  openssl x509 -in "$cert" -outform DER -out dist/MyPhoneLink-Windows-Test-Publisher.cer
  chmod 644 dist/MyPhoneLink-Windows-Test-Publisher.cer
fi
: "${cert:?Set RELAY_WINDOWS_CERT together with RELAY_WINDOWS_KEY}"
: "${key:?Set RELAY_WINDOWS_KEY together with RELAY_WINDOWS_CERT}"
args=()
if [[ -n ${RELAY_WINDOWS_TIMESTAMP_URL:-} ]]; then args+=(-ts "$RELAY_WINDOWS_TIMESTAMP_URL"); fi
# Setup includes the native Windows executables for Intel/AMD and Arm.
if (( $# == 0 )); then set -- amd64 arm64; fi
resource_prefix="$root/pc/myphonelink_resource"
trap 'rm -f "${resource_prefix}_windows_amd64.syso" "${resource_prefix}_windows_arm64.syso"' EXIT
winres=("$go" run github.com/tc-hib/go-winres@v0.3.3)
if [[ -x "$root/.tools/bin/go-winres" ]]; then winres=("$root/.tools/bin/go-winres"); fi
icon="$root/pc/installer/MyPhoneLink.ico"
"${winres[@]}" simply --arch amd64,arm64 --out "$resource_prefix" --icon "$icon" \
  --manifest gui --product-name MyPhoneLink --file-description MyPhoneLink \
  --product-version 1.3.1 --file-version 1.3.1 --original-filename MyPhoneLink.exe
for arch in "$@"; do
  case $arch in amd64) label=x64;; arm64) label=arm64;; *) echo "Unsupported Windows architecture: $arch"; exit 1;; esac
  unsigned="build/windows/MyPhoneLink-$label.unsigned.exe"
  signed="build/windows/MyPhoneLink-$label.exe"
  GOOS=windows GOARCH="$arch" CGO_ENABLED=0 "$go" build -trimpath -ldflags="-s -w -H=windowsgui" -o "$unsigned" ./pc
  rm -f "$signed"
  "$signer" sign -certs "$cert" -key "$key" -h sha256 -n 'MyPhoneLink' "${args[@]}" -in "$unsigned" -out "$signed"
  chmod 644 "$signed"
  if [[ $cert == "$root/.keys/myphonelink-desktop-test.pem" ]]; then
    "$signer" verify -CAfile "$cert" -in "$signed"
  fi
done

if (( $# != 2 )); then exit 0; fi
for arch in amd64 arm64; do
  if [[ " $* " != *" $arch "* ]]; then exit 0; fi
done

makensis=${MAKENSIS:-makensis}
if [[ -z ${MAKENSIS:-} && -x "$root/.tools/nsis/usr/bin/makensis" ]]; then
  makensis="$root/.tools/nsis/usr/bin/makensis"
  export NSISDIR="$root/.tools/nsis/usr/share/nsis"
fi
webview2_setup=${WEBVIEW2_SETUP:-"$root/.tools/webview2/MicrosoftEdgeWebview2Setup.exe"}
if [[ ! -f "$webview2_setup" ]]; then
  echo "Set WEBVIEW2_SETUP to the Microsoft Evergreen WebView2 Runtime Bootstrapper."
  exit 1
fi

unsigned="$root/build/windows/MyPhoneLink-Windows-Setup.unsigned.exe"
signed="$root/dist/MyPhoneLink-Windows-Setup.exe"
"$makensis" -V3 \
  "-DSETUP_OUTPUT=$unsigned" \
  "-DAPP_X64=$root/build/windows/MyPhoneLink-x64.exe" \
  "-DAPP_ARM64=$root/build/windows/MyPhoneLink-arm64.exe" \
  "-DAPP_ICON=$icon" \
  "-DWEBVIEW2_SETUP=$webview2_setup" "$root/pc/installer/MyPhoneLink.nsi"
rm -f "$signed"
"$signer" sign -certs "$cert" -key "$key" -h sha256 -n 'MyPhoneLink Windows Setup' "${args[@]}" -in "$unsigned" -out "$signed"
chmod 644 "$signed"
if [[ $cert == "$root/.keys/myphonelink-desktop-test.pem" ]]; then
  "$signer" verify -CAfile "$cert" -in "$signed"
fi
