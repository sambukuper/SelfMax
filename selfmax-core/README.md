# selfmax-core

The SelfMax V3 Rust core: a single Rust library that holds SelfMax's own
business logic, starting with the V2 chat encryption. The original MAX
interface stays native and unchanged; the plan is the architecture Discord
Phoenix uses: platform UI on top, one shared high-performance Rust core
underneath for everything we add ourselves.

## What is in here now

The V2 crypto module, implementing the protocol from `../V2-DESIGN.md`:

- Pairing string `SMX1.` + base64url(phrase), shown as QR or copied as text.
- Key derivation: PBKDF2-HMAC-SHA256, 210k iterations, salt =
  SHA256("selfmax-enc-v1" || 0x00 || decimal(chatId)), so one phrase gives a
  different key in every chat.
- AES-256-GCM with a random 12-byte nonce and the chatId bound into the AAD.
- Envelope: `[0x53][0x58][0x01][nonce 12][ciphertext + tag 16]`.
- Wire encoding: base32 mapped onto the 32-letter lowercase Russian
  alphabet without "yo" (the Komet encoding), so ciphertext travels as an
  ordinary text message; the decoder ignores whitespace and case.
- Fail closed: encryption refuses messages whose wire form would exceed
  2000 characters instead of ever sending plaintext.

Public API (`src/lib.rs`): `derive_key`, `encrypt`, `decrypt`,
`encode_wire`, `decode_wire`, `looks_encrypted`, `make_pairing`,
`parse_pairing`, `normalize_phrase`. The core is pure: no networking, no
Android dependencies, fully unit-tested on the host.

## Bridge to the app: JNI, not UniFFI

The host is a smali-patched APK. New code reaches it as a small Java class
compiled with javac and converted with d8 by the V2 pipeline, so the
working bridge is JNI:

- `src/jni_bridge.rs` exports `Java_one_me_selfmax_Core_*` for the class
  `one.me.selfmax.Core`.
- `java/one/me/selfmax/Core.java` is the matching Java wrapper
  (`System.loadLibrary("selfmax_core")`, static native methods, null on
  error instead of exceptions).

### Why not UniFFI

The architecture suggestion that kicked off V3 asks for UniFFI-generated
bindings. UniFFI generates Kotlin and Swift bindings from a `.udl` or proc
macros, which fits a project that builds its app with a Kotlin/Swift
toolchain. SelfMax has no such toolchain for new code: the app is a
decompiled APK patched in smali, and the only way in is a plain Java class
plus a `.so`. JNI with a thin hand-written Java wrapper is the bridge that
actually loads there, and it costs about one small file per side.

The Rust API is kept as plain functions over bytes, strings, and i64
precisely so a UniFFI `.udl` can be added later without reshaping the core,
for example if a future standalone SelfMax client (Komet-style) wants
generated Kotlin bindings.

## Build and test

```sh
cargo test                    # host unit tests
cargo build --release         # host rlib + cdylib
cargo ndk -t arm64-v8a -o out build --release   # Android .so (needs cargo-ndk and the NDK)
```

CI (`.github/workflows/build-core.yml`) runs `cargo test` on the host and
builds `libselfmax_core.so` for arm64-v8a, uploading it as an artifact.

## Honest scope note

This core accelerates and secures SelfMax's own added features: the V2
crypto first, more of our modules later. It does not rewrite MAX's own UI
or protocol code. That code exists only as decompiled smali in the APK
tree, renders with the platform's own views, and stays as it is; the Rust
core plugs in underneath at the points where our features hook in, exactly
like the updater and the V1 fixes plug in today.

## Not done yet

- The `.so` is not inside the APK yet. Remaining integration steps (with
  the V2 work): place `libselfmax_core.so` under
  `26.34.1-1.5.3/lib/arm64-v8a/`, compile `Core.java` with javac, convert
  with d8, baksmali into the `smali_classes4/one/me/selfmax/` tree, and
  call it from the send/receive hooks. The app only ships an arm64-v8a
  build, so one ABI is enough.
- Only arm64-v8a is built in CI, matching the APK tree.
