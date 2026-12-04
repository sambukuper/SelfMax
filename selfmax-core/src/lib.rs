//! SelfMax core: V2 chat encryption primitives.
//!
//! Protocol (see V2-DESIGN.md in the repo root):
//! - Pairing string: `SMX1.` + base64url(UTF-8 phrase), no padding.
//! - Key: PBKDF2-HMAC-SHA256, 210_000 iterations, 32-byte output.
//!   Salt = SHA256("selfmax-enc-v1" || 0x00 || decimal(chatId)), so one phrase
//!   yields a different key in every chat (fixes Komet's global-salt flaw).
//! - Cipher: AES-256-GCM, random 12-byte nonce per message.
//!   AAD = header(3 bytes) || decimal(chatId), binding ciphertext to the chat.
//! - Envelope: [0x53 'S'][0x58 'X'][version 0x01][nonce 12][ciphertext || tag 16].
//! - Wire encoding: base32 (no padding) with each symbol mapped onto the
//!   32-letter lowercase Russian alphabet without "yo" (same alphabet and
//!   decorative word spacing as Komet), so ciphertext travels as an ordinary
//!   text message. The decoder ignores whitespace and case.
//! - Fail closed: encryption refuses plaintext whose wire form would exceed
//!   MAX_WIRE_CHARS instead of ever sending anything unencrypted.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use base64ct::{Base64UrlUnpadded, Encoding};
use pbkdf2::pbkdf2_hmac;
use sha2::{Digest, Sha256};
use unicode_normalization::UnicodeNormalization;

pub mod jni_bridge;

pub const MAGIC: [u8; 2] = [0x53, 0x58];
pub const VERSION: u8 = 0x01;
pub const HEADER_LEN: usize = 3;
pub const NONCE_LEN: usize = 12;
pub const TAG_LEN: usize = 16;
pub const KEY_LEN: usize = 32;
pub const KDF_ITERATIONS: u32 = 210_000;
pub const MAX_WIRE_CHARS: usize = 2000;
pub const PAIRING_PREFIX: &str = "SMX1.";

const SALT_CONTEXT: &[u8] = b"selfmax-enc-v1";

/// The 32 lowercase Russian letters without "yo", in base32 symbol order.
/// Identical to Komet's `RU_LOWERCASE_WITHOUT_YO`.
pub const ALPHABET: [char; 32] = [
    'а', 'б', 'в', 'г', 'д', 'е', 'ж', 'з', 'и', 'й', 'к', 'л', 'м', 'н', 'о', 'п', 'р', 'с', 'т',
    'у', 'ф', 'х', 'ц', 'ч', 'ш', 'щ', 'ъ', 'ы', 'ь', 'э', 'ю', 'я',
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CoreError {
    /// Envelope is too short or has a bad magic/version.
    InvalidEnvelope,
    /// AEAD verification failed: wrong key, wrong chat, or tampered data.
    DecryptFailed,
    /// Wire text contains characters outside the alphabet or bad bit length.
    InvalidWire,
    /// Pairing string has a bad prefix, bad base64, or non-UTF-8 payload.
    InvalidPairing,
    /// Plaintext would exceed the wire length cap; sending is refused.
    TooLong,
}

impl std::fmt::Display for CoreError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let msg = match self {
            CoreError::InvalidEnvelope => "invalid envelope",
            CoreError::DecryptFailed => "decryption failed",
            CoreError::InvalidWire => "invalid wire text",
            CoreError::InvalidPairing => "invalid pairing string",
            CoreError::TooLong => "message too long for encrypted sending",
        };
        f.write_str(msg)
    }
}

impl std::error::Error for CoreError {}

/// Phrase normalization before the KDF: Unicode NFC, trim, collapse every
/// whitespace run to a single space. Case is preserved.
pub fn normalize_phrase(phrase: &str) -> String {
    let nfc: String = phrase.nfc().collect();
    nfc.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn salt_for(chat_id: i64) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(SALT_CONTEXT);
    hasher.update([0u8]);
    hasher.update(chat_id.to_string().as_bytes());
    hasher.finalize().into()
}

fn aad_for(chat_id: i64) -> Vec<u8> {
    let mut aad = Vec::with_capacity(HEADER_LEN + 20);
    aad.extend_from_slice(&MAGIC);
    aad.push(VERSION);
    aad.extend_from_slice(chat_id.to_string().as_bytes());
    aad
}

/// Derive the 32-byte per-chat key from the shared phrase.
pub fn derive_key(phrase: &str, chat_id: i64) -> [u8; KEY_LEN] {
    let normalized = normalize_phrase(phrase);
    let salt = salt_for(chat_id);
    let mut key = [0u8; KEY_LEN];
    pbkdf2_hmac::<Sha256>(normalized.as_bytes(), &salt, KDF_ITERATIONS, &mut key);
    key
}

fn wire_len_for_envelope(envelope_len: usize) -> usize {
    // base32 without padding: ceil(bits / 5)
    (envelope_len * 8).div_ceil(5)
}

/// Encrypt plaintext into the binary envelope. Fails closed with
/// `CoreError::TooLong` when the wire form would exceed MAX_WIRE_CHARS.
pub fn encrypt(key: &[u8; KEY_LEN], chat_id: i64, plaintext: &[u8]) -> Result<Vec<u8>, CoreError> {
    let envelope_len = HEADER_LEN + NONCE_LEN + plaintext.len() + TAG_LEN;
    if wire_len_for_envelope(envelope_len) > MAX_WIRE_CHARS {
        return Err(CoreError::TooLong);
    }
    let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(key));
    let mut nonce_bytes = [0u8; NONCE_LEN];
    fill_random(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);
    let aad = aad_for(chat_id);
    let ciphertext = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| CoreError::DecryptFailed)?;
    let mut envelope = Vec::with_capacity(HEADER_LEN + NONCE_LEN + ciphertext.len());
    envelope.extend_from_slice(&MAGIC);
    envelope.push(VERSION);
    envelope.extend_from_slice(&nonce_bytes);
    envelope.extend_from_slice(&ciphertext);
    Ok(envelope)
}

/// Decrypt an envelope. Any mismatch of key, chat, or content is an error.
pub fn decrypt(
    key: &[u8; KEY_LEN],
    chat_id: i64,
    envelope: &[u8],
) -> Result<Vec<u8>, CoreError> {
    if envelope.len() < HEADER_LEN + NONCE_LEN + TAG_LEN
        || envelope[0] != MAGIC[0]
        || envelope[1] != MAGIC[1]
        || envelope[2] != VERSION
    {
        return Err(CoreError::InvalidEnvelope);
    }
    let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(key));
    let nonce = Nonce::from_slice(&envelope[HEADER_LEN..HEADER_LEN + NONCE_LEN]);
    let aad = aad_for(chat_id);
    cipher
        .decrypt(
            nonce,
            Payload {
                msg: &envelope[HEADER_LEN + NONCE_LEN..],
                aad: &aad,
            },
        )
        .map_err(|_| CoreError::DecryptFailed)
}

fn fill_random(buf: &mut [u8]) {
    use aes_gcm::aead::rand_core::RngCore;
    aes_gcm::aead::OsRng.fill_bytes(buf);
}

/// Encode envelope bytes as wire text: base32 symbols mapped onto ALPHABET,
/// with decorative spaces inserted exactly as Komet does (first word 4
/// letters, each following word length is 4 + (previous symbol index % 5)).
pub fn encode_wire(bytes: &[u8]) -> String {
    // Base32 (RFC 4648, no padding) as 5-bit symbol indices.
    let mut indices: Vec<usize> = Vec::with_capacity(bytes.len() * 8 / 5 + 1);
    let mut acc: u32 = 0;
    let mut bits: u32 = 0;
    for &b in bytes {
        acc = (acc << 8) | b as u32;
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            indices.push(((acc >> bits) & 0x1f) as usize);
        }
    }
    if bits > 0 {
        indices.push(((acc << (5 - bits)) & 0x1f) as usize);
    }
    let mut out = String::with_capacity(indices.len() * 2);
    let mut run = 0usize;
    let mut word_len = 4usize;
    for index in indices {
        if run == word_len {
            out.push(' ');
            run = 0;
            word_len = 4 + index % 5;
        }
        out.push(ALPHABET[index]);
        run += 1;
    }
    out
}

/// Decode wire text back to envelope bytes. Whitespace is ignored and
/// letters may be in any case. Characters outside the alphabet are an error.
pub fn decode_wire(text: &str) -> Result<Vec<u8>, CoreError> {
    let mut out = Vec::with_capacity(text.len() / 2);
    let mut acc: u32 = 0;
    let mut bits: u32 = 0;
    for raw in text.chars() {
        if raw.is_whitespace() {
            continue;
        }
        let letter = raw.to_lowercase().next().unwrap_or(raw);
        let index = ALPHABET
            .iter()
            .position(|&l| l == letter)
            .ok_or(CoreError::InvalidWire)?;
        acc = (acc << 5) | index as u32;
        bits += 5;
        if bits >= 8 {
            bits -= 8;
            out.push(((acc >> bits) & 0xff) as u8);
        }
    }
    // Leftover bits must be fewer than 5 (a partial symbol); anything more
    // means the symbol count cannot come from whole bytes.
    if bits >= 5 {
        return Err(CoreError::InvalidWire);
    }
    Ok(out)
}

/// True when the text decodes as wire text and carries our envelope header.
/// Cheap pre-filter for the receive hook before attempting decryption.
pub fn looks_encrypted(text: &str) -> bool {
    match decode_wire(text) {
        Ok(bytes) => {
            bytes.len() >= HEADER_LEN + NONCE_LEN + TAG_LEN
                && bytes[0] == MAGIC[0]
                && bytes[1] == MAGIC[1]
                && bytes[2] == VERSION
        }
        Err(_) => false,
    }
}

/// Build the pairing string for a phrase: `SMX1.` + base64url(UTF-8 phrase).
/// The string is what the QR code and the manual copy channel carry.
pub fn make_pairing(phrase: &str) -> String {
    let mut out = String::with_capacity(PAIRING_PREFIX.len() + phrase.len() * 2);
    out.push_str(PAIRING_PREFIX);
    out.push_str(&Base64UrlUnpadded::encode_string(phrase.as_bytes()));
    out
}

/// Parse a pairing string back into the phrase.
pub fn parse_pairing(pairing: &str) -> Result<String, CoreError> {
    let encoded = pairing
        .trim()
        .strip_prefix(PAIRING_PREFIX)
        .ok_or(CoreError::InvalidPairing)?;
    let bytes = Base64UrlUnpadded::decode_vec(encoded).map_err(|_| CoreError::InvalidPairing)?;
    String::from_utf8(bytes).map_err(|_| CoreError::InvalidPairing)
}

#[cfg(test)]
mod tests {
    use super::*;

    const PHRASE: &str = "correct horse battery staple";
    const CHAT: i64 = 123_456_789;

    #[test]
    fn round_trip() {
        let key = derive_key(PHRASE, CHAT);
        let envelope = encrypt(&key, CHAT, "привет, это секрет".as_bytes()).unwrap();
        assert_eq!(envelope[0], MAGIC[0]);
        assert_eq!(envelope[1], MAGIC[1]);
        assert_eq!(envelope[2], VERSION);
        let plain = decrypt(&key, CHAT, &envelope).unwrap();
        assert_eq!(plain, "привет, это секрет".as_bytes());
    }

    #[test]
    fn wrong_key_fails() {
        let key = derive_key(PHRASE, CHAT);
        let other = derive_key("a different phrase entirely", CHAT);
        let envelope = encrypt(&key, CHAT, b"secret").unwrap();
        assert_eq!(decrypt(&other, CHAT, &envelope), Err(CoreError::DecryptFailed));
    }

    #[test]
    fn tampered_ciphertext_fails() {
        let key = derive_key(PHRASE, CHAT);
        let mut envelope = encrypt(&key, CHAT, b"secret").unwrap();
        let last = envelope.len() - 1;
        envelope[last] ^= 0x01;
        assert_eq!(decrypt(&key, CHAT, &envelope), Err(CoreError::DecryptFailed));
        // A flipped nonce byte must fail too.
        let mut envelope = encrypt(&key, CHAT, b"secret").unwrap();
        envelope[HEADER_LEN] ^= 0x01;
        assert_eq!(decrypt(&key, CHAT, &envelope), Err(CoreError::DecryptFailed));
    }

    #[test]
    fn different_chat_fails() {
        // Same phrase, other chat: different salt (different key) and
        // different AAD, so both derivation and decryption must fail.
        let key_a = derive_key(PHRASE, CHAT);
        let key_b = derive_key(PHRASE, CHAT + 1);
        assert_ne!(key_a, key_b);
        let envelope = encrypt(&key_a, CHAT, b"secret").unwrap();
        assert_eq!(
            decrypt(&key_a, CHAT + 1, &envelope),
            Err(CoreError::DecryptFailed)
        );
        assert_eq!(
            decrypt(&key_b, CHAT + 1, &envelope),
            Err(CoreError::DecryptFailed)
        );
    }

    #[test]
    fn wire_round_trip() {
        let key = derive_key(PHRASE, CHAT);
        let envelope = encrypt(&key, CHAT, "текст с пробелами и 123".as_bytes()).unwrap();
        let wire = encode_wire(&envelope);
        assert!(wire.chars().all(|c| c == ' ' || ALPHABET.contains(&c)));
        assert_eq!(decode_wire(&wire).unwrap(), envelope);
        // Whitespace and case mangling must not matter.
        let mangled = wire.to_uppercase().replace(' ', "\n  ");
        assert_eq!(decode_wire(&mangled).unwrap(), envelope);
        assert!(looks_encrypted(&wire));
        assert!(!looks_encrypted("обычное русское сообщение"));
    }

    #[test]
    fn pairing_round_trip() {
        let pairing = make_pairing(PHRASE);
        assert!(pairing.starts_with(PAIRING_PREFIX));
        assert_eq!(parse_pairing(&pairing).unwrap(), PHRASE);
        let cyrillic = make_pairing("фраза из четырёх слов");
        assert_eq!(parse_pairing(&cyrillic).unwrap(), "фраза из четырёх слов");
        assert_eq!(parse_pairing("XXXX.bad"), Err(CoreError::InvalidPairing));
    }

    #[test]
    fn phrase_normalization_is_stable() {
        let a = derive_key("  фраза   с\tпробелами  ", CHAT);
        let b = derive_key("фраза с пробелами", CHAT);
        assert_eq!(a, b);
    }

    #[test]
    fn too_long_is_refused() {
        let key = derive_key(PHRASE, CHAT);
        let big = vec![b'a'; MAX_WIRE_CHARS];
        assert_eq!(encrypt(&key, CHAT, &big), Err(CoreError::TooLong));
    }

    #[test]
    fn bad_envelope_is_rejected() {
        let key = derive_key(PHRASE, CHAT);
        assert_eq!(decrypt(&key, CHAT, &[0u8; 10]), Err(CoreError::InvalidEnvelope));
        let mut bad = encrypt(&key, CHAT, b"x").unwrap();
        bad[0] = 0x00;
        assert_eq!(decrypt(&key, CHAT, &bad), Err(CoreError::InvalidEnvelope));
    }
}
