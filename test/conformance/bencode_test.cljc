(ns conformance.bencode-test
  "The portable bencode codec, run directly, and its wire identity with
   let-go's native bencode namespace (R36). The native comparison runs only
   on let-go, behind a test-local reader conditional; the corpus is every
   message shape attractor.nrepl-server and attractor.nrepl-client exchange,
   plus edge cases."
  (:require [clojure.test :refer [deftest is testing]]
            [attractor.rt.error :as err]
            [attractor.rt.net :as net]
            [attractor.rt.text :as text]
            [attractor.rt.wait :as wait]
            [attractor.rt.scope :as scope]
            [attractor.rt.impl.portable.bencode :as bencode]
            #?(:lg [bencode :as native-bencode])
            #?(:lg [net :as native-net])))

(defn- decode-text [s] (bencode/decode (text/utf8-bytes s)))

(defn- failure [f] (err/try* (f) nil (catch :all e e)))

(deftest bencode-round-trips
  (let [message {"op" "eval" "n" 42 "l" [1 "a"]}]
    (is (= "d1:lli1e1:ae1:ni42e2:op4:evale" (bencode/encode message)))
    (is (= message (decode-text (bencode/encode message))))))

(deftest bencode-rejects-truncated-input
  (doseq [raw ["d2:op4:ev" "5:hel" "d2:op" "li1e" "i42" ""]]
    (let [e (failure #(decode-text raw))]
      (is (some? e) raw)
      (is (= :bencode-truncated (:category (ex-data e))) raw))))

(deftest bencode-counts-utf8-bytes
  (is (= "6:héllo" (bencode/encode "héllo")))
  (is (= "héllo" (decode-text "6:héllo")))
  (is (= "4:😀" (bencode/encode "😀"))))

(deftest bencode-sorts-keys-by-utf8-bytes
  ;; U+1F600 (F0 9F 98 80) sorts after U+FFFF (EF BF BF) by bytes, before it
  ;; by UTF-16 code units.
  (is (= "d1:Zi0e1:ai1e2:éi2e3:￿i3e4:😀i4ee"
         (bencode/encode {"😀" 4 "￿" 3 "é" 2 "a" 1 "Z" 0}))))

(deftest bencode-encodes-keywords-lists-and-edges
  (is (= "d2:kw1:v4:ns/ki1ee" (bencode/encode {:kw :v :ns/k 1})))
  (is (= "li-7ei0e0:ledee" (bencode/encode (list -7 0 "" [] {}))))
  (is (= "i-9223372036854775808e" (bencode/encode -9223372036854775808)))
  (is (= [-7 0 "" [] {}] (decode-text "li-7ei0e0:ledee")))
  (is (= 5 (decode-text "i+5e")))
  (is (= 7 (decode-text "i007e")))
  (is (= "abc" (decode-text "03:abc")))
  (is (= {"a" 2 "b" 1} (decode-text "d1:bi1e1:ai2ee")) "unsorted keys are accepted"))

(deftest bencode-rejects-unencodable-values
  (doseq [[v message] [[nil "bencode/write! cannot encode nil value"]
                       [{"a" nil} "bencode/write! cannot encode nil value"]
                       [1.5 (str "bencode/write! cannot encode " (type 1.5) " value")]
                       [{1 2} (str "bencode/write! map keys must be String or keyword, got " (type 1))]]]
    (is (= message (ex-message (failure #(bencode/encode v)))) (pr-str v))))

(deftest bencode-malformed-input-messages
  (doseq [[raw message] [["x" "Invalid input"]
                         ["-1:" "Invalid input"]
                         ["i4x2e" "strconv.ParseInt: parsing \"4x2\": invalid syntax"]
                         ["ie" "strconv.ParseInt: parsing \"\": invalid syntax"]
                         ["i9223372036854775808e" "strconv.ParseInt: parsing \"9223372036854775808\": value out of range"]
                         ["d-1:ae" "invalid negative string length: -1"]]]
    (is (= message (ex-message (failure #(decode-text raw)))) raw)))

;; ---------------------------------------------------------------------------
;; Wire identity with let-go's native bencode (R36).

(def corpus
  "Values encoded on the wire: the nREPL shapes, then edge cases."
  [{"id" "0b9f6c1e-2f4a-4c1d-9a51-1f6f2a9d7e3b" "op" "attractor/stop"}
   {"id" "req-1" "op" "attractor/request" "payload" "{:op :events/since, :client_id \"c-1\", :cursor 0}"}
   {"id" "req-2" "op" "describe"}
   {"id" "req-1" "status" ["done"]}
   {"id" "req-2" "ops" {"describe" {} "attractor/request" {} "attractor/stop" {}} "status" ["done"]}
   {"id" "req-3" "value" "{:id \"req-3\", :value {:events [], :cursor 4}}" "status" ["done"]}
   {"id" "req-4" "value" "{:id \"req-4\", :error {:category :unknown-run, :message \"no run\"}}" "status" ["error" "done"]}
   {"status" ["error" "unknown-op" "done"]}
   {"id" "req-5" "value" (apply str (repeat 2000 "{:text \"héllo wörld 😀\"} ")) "status" ["done"]}
   {"u" "héllo" "nested" {"l" [1 [2 [3 {"x" []}]] {}] "d" {"e" {}}} "neg" -42 "zero" 0 "empty" ""}
   {"😀" 4 "￿" 3 "é" 2 "a" 1 "Z" 0}
   {:kw :v :ns/k 1}
   [9223372036854775807 -9223372036854775808 "" [] {}]
   ""
   -1])

(def malformed
  "Raw inputs: truncated at every kind of boundary, then malformed."
  ["" "d" "d2:op" "d2:op4:ev" "5:hel" "5:" "5" "i42" "i" "l" "li1e" "li1e3:ab"
   "d2:opi1e" "d1:a" "x" "i4x2e" "ie" "-1:" "d-1:ae" "i9223372036854775808e"
   "i-0e" "i+5e" "03:abc" "d1:bi1e1:ai2ee" "d1:ai1e1:ai2ee"])

#?(:lg
   (do
     (defn- loopback
       "[listener client server] over 127.0.0.1, native or through the front."
       [listen dial accept local-port]
       (let [listener (listen "127.0.0.1" 0)
             client (dial "127.0.0.1" (local-port listener))]
         [listener client (accept listener)]))

     (defn- native-pair []
       (loopback native-net/listen native-net/dial native-net/accept
                 #(:port (native-net/local-address %))))

     (defn- front-pair []
       (loopback net/listen net/dial net/accept net/local-port))

     (defn- close-all [xs close] (doseq [x xs] (close x)))

     (defn- native-encode
       "The bytes native bencode/write! puts on the wire for v."
       [v]
       (let [[l c s :as pair] (native-pair)]
         (try
           (native-bencode/write! c v)
           (native-net/close! c)
           (loop [out []]
             (if-let [chunk (native-net/read! s 65536)]
               (recur (into out (map #(bit-and % 255) chunk)))
               out))
           (finally (close-all pair native-net/close!)))))

     (defn- outcome [f]
       (err/try* [:value (f)] (catch :all e [:error (ex-message e)])))

     (defn- native-read
       "What native bencode/read! makes of raw, sent then half-closed."
       [raw]
       (let [[l c s :as pair] (native-pair)]
         (try
           (when (seq raw) (native-net/write! c raw))
           (native-net/close! c)
           (outcome #(native-bencode/read! s 2000))
           (finally (close-all pair native-net/close!)))))

     (defn- front-read
       "What rt.net/bencode-read! makes of raw, sent then half-closed."
       [raw]
       (let [[l c s :as pair] (front-pair)]
         (try
           (when (seq raw) (net/write! c raw))
           (net/close! c)
           (outcome #(net/bencode-read! s 2000))
           (finally (close-all pair net/close!)))))

     (deftest portable-encoding-is-byte-identical-to-native
       (doseq [v corpus]
         (is (= (native-encode v) (mapv #(bit-and % 255) (text/utf8-bytes (bencode/encode v))))
             (subs (pr-str v) 0 (min 80 (count (pr-str v)))))))

     (deftest front-write-is-byte-identical-to-native
       (doseq [v corpus]
         (let [[l c s :as pair] (front-pair)]
           (try
             (net/bencode-write! c v)
             (net/close! c)
             (is (= (native-encode v)
                    (loop [out []]
                      (if-let [chunk (net/read! s 65536)]
                        (recur (into out (map #(bit-and % 255) chunk)))
                        out))))
             (finally (close-all pair net/close!))))))

     (deftest portable-decoding-is-value-identical-to-native
       (doseq [v corpus
               :let [raw (text/utf8-string (byte-array (native-encode v)))
                     native (native-read raw)]]
         (is (= native (front-read raw)) (subs raw 0 (min 80 (count raw))))
         (is (= native [:value (decode-text raw)]))))

     (deftest stream-read-matches-native-on-truncated-and-malformed-input
       (doseq [raw malformed]
         (let [native (native-read raw)]
           (is (= native (front-read raw)) raw)
           (when (= :error (first native))
             (is (re-find #"^bencode/read!: " (second native)) raw)))))

     (deftest native-encode-errors-match-portable
       (doseq [v [nil true 1.5 {"a" nil} {1 2} #{1}]]
         (let [[l c s :as pair] (native-pair)]
           (try
             (is (= (outcome #(native-bencode/write! c v))
                    (outcome #(bencode/encode v)))
                 (pr-str v))
             (finally (close-all pair native-net/close!))))))))
