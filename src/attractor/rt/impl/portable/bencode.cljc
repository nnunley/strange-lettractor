(ns attractor.rt.impl.portable.bencode
  "Plain-Clojure bencode, wire-identical to let-go's native bencode namespace
   (which wraps github.com/zeebo/bencode).

   Encoding: strings and keywords (by name, with any namespace) are byte
   strings whose length counts UTF-8 bytes; integers are i<n>e; vectors,
   lists and other sequentials are lists; maps are dicts with string or
   keyword keys, sorted by their UTF-8 bytes (the last of two keys that name
   the same string wins). nil, booleans, floats and anything else throw.
   encode returns a string whose UTF-8 bytes are the encoding, so a whole
   message goes out in one write.

   Decoding: byte strings become strings, integers longs, lists vectors and
   dicts maps with string keys (unsorted keys accepted, a repeated key keeps
   its last value). Bytes come from a source, a map of two functions:
   :byte returns the next byte (0-255) or nil at end of input, and :bytes n
   returns a byte array of the next n bytes, shorter when input ends first.

   End of input mid-value follows the native decoder exactly: read-message
   returns nil (as at a clean end) unless the input ends inside a string's
   bytes, which throws \"bencode/read!: unexpected EOF\". decode, over a
   complete byte array, throws ex-info with :category :bencode-truncated for
   either kind. Malformed input throws with the native decoder's message."
  (:require [clojure.string :as str]
            [attractor.rt.error :as err]
            [attractor.rt.text :as text]))

;; ---------------------------------------------------------------------------
;; Encoding

(defn- utf8-count [s] (count (text/utf8-bytes s)))

(defn- byte-string [s] (str (utf8-count s) ":" s))

(defn- type-name [v] (if (nil? v) "nil" (str (type v))))

(defn- key-string [k]
  (cond (string? k) k
        (keyword? k) (subs (str k) 1)
        :else (throw (ex-info (str "bencode/write! map keys must be String or keyword, got " (type-name k))
                              {:category :bencode-unencodable :key k}))))

(defn- compare-utf8
  "Orders strings by their UTF-8 bytes, as Go's string comparison does."
  [a b]
  (let [x (text/utf8-bytes a) y (text/utf8-bytes b)
        n (min (count x) (count y))]
    (loop [i 0]
      (if (< i n)
        (let [c (compare (bit-and (nth x i) 255) (bit-and (nth y i) 255))]
          (if (zero? c) (recur (inc i)) c))
        (compare (count x) (count y))))))

(declare encode-into)

(defn- encode-dict [out m]
  (let [entries (reduce (fn [acc [k v]] (assoc acc (key-string k) v)) {} m)]
    (reduce (fn [out k] (encode-into (conj! out (byte-string k)) (get entries k)))
            (conj! out "d")
            (sort compare-utf8 (keys entries)))))

(defn- encode-into [out v]
  (cond (string? v) (conj! out (byte-string v))
        (keyword? v) (conj! out (byte-string (subs (str v) 1)))
        (integer? v) (conj! out (str "i" v "e"))
        (map? v) (conj! (encode-dict out v) "e")
        (sequential? v) (conj! (reduce encode-into (conj! out "l") v) "e")
        :else (throw (ex-info (str "bencode/write! cannot encode " (type-name v) " value")
                              {:category :bencode-unencodable :value v}))))

(defn encode
  "The bencoding of v as a string; its UTF-8 bytes are the wire bytes."
  [v]
  (apply str (persistent! (encode-into (transient []) v))))

;; ---------------------------------------------------------------------------
;; Decoding

(defn- end-of-input
  "kind is :boundary (the native decoder reports a clean end) or :partial
   (it ends inside a string's bytes)."
  [kind]
  (ex-info "unexpected EOF" {:category :bencode-truncated ::eof kind}))

(defn- malformed [message]
  (ex-info message {:category :bencode-malformed}))

(defn- digit-value [c] (- (int c) 48))

(defn- parse-int
  "Go's strconv.ParseInt(s, 10, bits) for bits 32 or 64, with its messages."
  [s bits]
  (let [negative? (str/starts-with? s "-")
        unsigned (if (or negative? (str/starts-with? s "+")) (subs s 1) s)
        quoted (str "strconv.ParseInt: parsing \"" s "\": ")]
    (when (or (= "" unsigned) (not (every? #(<= 48 (int %) 57) unsigned)))
      (throw (malformed (str quoted "invalid syntax"))))
    (let [magnitude (or (not-empty (str/replace unsigned #"^0+" "")) "0")
          limit (if (= 64 bits)
                  (if negative? "9223372036854775808" "9223372036854775807")
                  (if negative? "2147483648" "2147483647"))]
      (when (or (> (count magnitude) (count limit))
                (and (= (count magnitude) (count limit)) (pos? (compare magnitude limit))))
        (throw (malformed (str quoted "value out of range"))))
      ;; Accumulate on the side of the sign so the most negative value fits.
      (reduce (fn [acc c] (if negative?
                            (- (* 10 acc) (digit-value c))
                            (+ (* 10 acc) (digit-value c))))
              0 magnitude))))

(defn- read-through
  "The text of the bytes up to (not including) the delimiter byte, starting
   with first-text. End of input before the delimiter is a :boundary end."
  [source delimiter first-text]
  (let [read-byte (:byte source)]
    (loop [acc first-text]
      (let [b (read-byte)]
        (cond (nil? b) (throw (end-of-input :boundary))
              (= b delimiter) acc
              :else (recur (str acc (char b))))))))

(defn- read-byte-string
  "A byte string whose length's first digit (or sign) is the byte b."
  [source b]
  (let [n (parse-int (read-through source 58 (str (char b))) 32)]
    (when (neg? n) (throw (malformed (str "invalid negative string length: " n))))
    (if (zero? n)
      ""
      (let [bs ((:bytes source) n)]
        (cond (zero? (count bs)) (throw (end-of-input :boundary))
              (< (count bs) n) (throw (end-of-input :partial))
              :else (text/utf8-string bs))))))

(declare decode-value)

(defn- next-value
  "The value starting at the next byte; an end there is a :boundary end."
  [source]
  (let [b ((:byte source))]
    (when (nil? b) (throw (end-of-input :boundary)))
    (decode-value source b)))

(defn- decode-value [source b]
  (cond
    (= b 105) (parse-int (read-through source 101 "") 64)          ; i<n>e
    (<= 48 b 57) (read-byte-string source b)                       ; <len>:<bytes>
    (= b 108) (loop [out []]                                       ; l...e
                (let [c ((:byte source))]
                  (cond (nil? c) (throw (end-of-input :boundary))
                        (= c 101) out
                        :else (recur (conj out (decode-value source c))))))
    (= b 100) (loop [out {}]                                       ; d...e
                (let [c ((:byte source))]
                  (cond (nil? c) (throw (end-of-input :boundary))
                        (= c 101) out
                        :else (let [k (read-byte-string source c)]
                                (recur (assoc out k (next-value source)))))))
    :else (throw (malformed "Invalid input"))))

(defn read-message
  "The next value from source, or nil at end of input (including an end the
   native decoder treats as clean). Errors read \"bencode/read!: <reason>\"."
  [source]
  (err/try*
    (next-value source)
    (catch :all e
      (let [data (ex-data e)]
        (cond (= :boundary (::eof data)) nil
              (or (::eof data) (= :bencode-malformed (:category data)))
              (throw (ex-info (str "bencode/read!: " (ex-message e)) {}))
              :else (throw e))))))

(defn bytes-source
  "A source over the byte array bs."
  [bs]
  (let [position (atom 0) n (count bs)]
    {:byte (fn []
             (let [i @position]
               (when (< i n)
                 (reset! position (inc i))
                 (bit-and (nth bs i) 255))))
     :bytes (fn [k]
              (let [i @position end (min n (+ i k))]
                (reset! position end)
                (byte-array (map #(nth bs %) (range i end)))))}))

(defn decode
  "The value bencoded in the byte array bs. Input that ends mid-value throws
   ex-info with :category :bencode-truncated; malformed input throws with
   :category :bencode-malformed."
  [bs]
  (next-value (bytes-source bs)))
