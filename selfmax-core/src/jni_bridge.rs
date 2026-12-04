//! JNI bridge for the Java class `one.me.selfmax.Core`.
//!
//! Every native method mirrors a declaration in
//! `selfmax-core/java/one/me/selfmax/Core.java`. Error policy matches the
//! fail-closed design: fallible operations return null on any error instead
//! of throwing, so a smali/Java caller can treat null as "do not send" or
//! "not for us / cannot decrypt".

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jlong, jstring};
use jni::JNIEnv;

use crate::{decrypt, decode_wire, derive_key, encode_wire, encrypt, make_pairing, parse_pairing, KEY_LEN};

fn read_string(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(|s| s.into())
}

fn read_bytes(env: &mut JNIEnv, value: &JByteArray) -> Option<Vec<u8>> {
    env.convert_byte_array(value).ok()
}

fn write_bytes(env: &mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(array) => array.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn write_string(env: &mut JNIEnv, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn key_from(env: &mut JNIEnv, value: &JByteArray) -> Option<[u8; KEY_LEN]> {
    let bytes = read_bytes(env, value)?;
    if bytes.len() != KEY_LEN {
        return None;
    }
    let mut key = [0u8; KEY_LEN];
    key.copy_from_slice(&bytes);
    Some(key)
}

/// Java: `static native byte[] deriveKey(String phrase, long chatId)`
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_deriveKey(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
    chat_id: jlong,
) -> jbyteArray {
    let Some(phrase) = read_string(&mut env, &phrase) else {
        return std::ptr::null_mut();
    };
    let key = derive_key(&phrase, chat_id as i64);
    write_bytes(&mut env, &key)
}

/// Java: `static native byte[] encrypt(byte[] key, long chatId, byte[] plaintext)`
/// Returns the binary envelope, or null on error (including TooLong).
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_encrypt(
    mut env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    chat_id: jlong,
    plaintext: JByteArray,
) -> jbyteArray {
    let (Some(key), Some(plaintext)) = (key_from(&mut env, &key), read_bytes(&mut env, &plaintext))
    else {
        return std::ptr::null_mut();
    };
    match encrypt(&key, chat_id as i64, &plaintext) {
        Ok(envelope) => write_bytes(&mut env, &envelope),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Java: `static native byte[] decrypt(byte[] key, long chatId, byte[] envelope)`
/// Returns the plaintext, or null on any error (wrong key, wrong chat, tamper).
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_decrypt(
    mut env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    chat_id: jlong,
    envelope: JByteArray,
) -> jbyteArray {
    let (Some(key), Some(envelope)) = (key_from(&mut env, &key), read_bytes(&mut env, &envelope))
    else {
        return std::ptr::null_mut();
    };
    match decrypt(&key, chat_id as i64, &envelope) {
        Ok(plaintext) => write_bytes(&mut env, &plaintext),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Java: `static native String encodeWire(byte[] envelope)`
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_encodeWire(
    mut env: JNIEnv,
    _class: JClass,
    envelope: JByteArray,
) -> jstring {
    let Some(envelope) = read_bytes(&mut env, &envelope) else {
        return std::ptr::null_mut();
    };
    write_string(&mut env, &encode_wire(&envelope))
}

/// Java: `static native byte[] decodeWire(String wire)`
/// Returns the envelope bytes, or null when the text is not valid wire text.
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_decodeWire(
    mut env: JNIEnv,
    _class: JClass,
    wire: JString,
) -> jbyteArray {
    let Some(wire) = read_string(&mut env, &wire) else {
        return std::ptr::null_mut();
    };
    match decode_wire(&wire) {
        Ok(bytes) => write_bytes(&mut env, &bytes),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Java: `static native String makePairing(String phrase)`
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_makePairing(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
) -> jstring {
    let Some(phrase) = read_string(&mut env, &phrase) else {
        return std::ptr::null_mut();
    };
    write_string(&mut env, &make_pairing(&phrase))
}

/// Java: `static native String parsePairing(String pairing)`
/// Returns the phrase, or null when the pairing string is invalid.
#[no_mangle]
pub extern "system" fn Java_one_me_selfmax_Core_parsePairing(
    mut env: JNIEnv,
    _class: JClass,
    pairing: JString,
) -> jstring {
    let Some(pairing) = read_string(&mut env, &pairing) else {
        return std::ptr::null_mut();
    };
    match parse_pairing(&pairing) {
        Ok(phrase) => write_string(&mut env, &phrase),
        Err(_) => std::ptr::null_mut(),
    }
}
