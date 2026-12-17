(ns attractor.rt.text
  "Text front: bytes, base64, SHA-256, clocks and HTTP dates.

   The implementation is split. The host half (utf8-bytes, utf8-string, sha256-hex,
   now-ms, nanotime) is the dialect's own, required under its feature key;
   a dialect without one cannot load this front. base64-* uses the
   dialect's native codec where it has one (let-go: much faster than the
   portable one) and the portable codec otherwise. parse-http-date, utc-ms
   and epoch-ms->utc-fields are plain Clojure in
   attractor.rt.impl.portable.text on every dialect.
   `implementation` names the host half."
  (:require [attractor.rt.impl.portable.text :as portable]
            #?(:lg [attractor.rt.impl.lg.text :as impl])
            ;; base64 codec: the dialect's native one where it has one,
            ;; the portable one otherwise.
            #?(:lg [attractor.rt.impl.lg.text :as codec]
               :default [attractor.rt.impl.portable.text :as codec])))

(def implementation impl/id)

(defn utf8-bytes
  "The UTF-8 bytes of a string as a byte array; a byte array passes through."
  [s-or-bytes]
  (impl/utf8-bytes s-or-bytes))

(defn utf8-string
  "The string whose UTF-8 encoding is the byte array bs."
  [bs]
  (impl/utf8-string bs))

(defn sha256-hex
  "Lowercase hex SHA-256 of the UTF-8 bytes of s."
  [s]
  (impl/sha256-hex s))

(defn now-ms
  "Milliseconds since the Unix epoch, as a long."
  []
  (impl/now-ms))

(defn nanotime
  "Monotonic nanosecond clock as a long; only differences are meaningful."
  []
  (impl/nanotime))

(defn base64-encode
  "Standard padded base64 of a byte array, or of the UTF-8 bytes of a string."
  [bytes-or-string]
  (codec/base64-encode (utf8-bytes bytes-or-string)))

(defn base64-decode
  "Byte array of standard padded base64 text. Line breaks are ignored; any
   other malformed input throws."
  [s]
  (codec/base64-decode s))

(defn parse-http-date
  "Epoch milliseconds of an RFC 7231 IMF-fixdate (Sun, 06 Nov 1994 08:49:37 GMT),
   or nil when s is not a valid one."
  [s]
  (portable/parse-http-date s))

(defn utc-ms
  "Epoch milliseconds of a UTC calendar time, or nil when it does not exist.
   A second of 60 is accepted only as 23:59:60."
  [year month day hour minute second]
  (portable/utc-ms year month day hour minute second))

(defn epoch-ms->utc-fields
  "[year month day hour minute second] in UTC for epoch milliseconds."
  [ms]
  (portable/epoch-ms->utc-fields ms))
