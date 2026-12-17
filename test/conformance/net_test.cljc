(ns conformance.net-test
  "TCP and bencode framing through attractor.rt.net over 127.0.0.1.
   Listeners bind port 0 and read the OS-chosen port back with local-port.
   Every wait is bounded."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.rt.error :as err]
            [attractor.rt.net :as net]
            [attractor.rt.scope :as scope]
            [attractor.rt.text :as text]
            [attractor.rt.wait :as wait]))

(defn- failure [f] (err/try* (f) nil (catch :all e e)))

(defn- pair
  "[listener client server] connected over loopback."
  []
  (let [listener (net/listen "127.0.0.1" 0)
        client (net/dial "127.0.0.1" (net/local-port listener))]
    [listener client (net/accept listener)]))

(defn- close-all [xs] (doseq [x xs] (net/close! x)))

(defn- unsigned [bs] (mapv #(bit-and % 255) bs))

(deftest listen-on-port-zero-reports-the-bound-port
  (let [listener (net/listen "127.0.0.1" 0)]
    (try
      (is (pos-int? (net/local-port listener)))
      (is (= {:host "127.0.0.1" :port (net/local-port listener)} (net/local-address listener)))
      (finally (net/close! listener)))))

(deftest raw-bytes-round-trip-and-eof-is-nil
  (let [[_ client server :as all] (pair)]
    (try
      (net/write! client "hé")
      (net/write! client (text/utf8-bytes "llo"))
      (net/close! client)
      (let [got (loop [out []]
                  (if-let [chunk (net/read! server 4096)] (recur (into out (unsigned chunk))) out))]
        (is (= [104 195 169 108 108 111] got)))
      (is (nil? (net/read! server 4096)))
      (finally (close-all all)))))

(deftest close-unblocks-read
  (let [[_ client server :as all] (pair)]
    (try
      (let [reader (scope/future (err/try* [:value (net/read! server 16)] (catch :all e [:error (ex-message e)])))]
        (is (= ::pending (wait/deref reader 100 ::pending)) "read! blocks while nothing arrives")
        (net/close! server)
        (let [result (wait/deref reader 2000 ::still-blocked)]
          (is (not= ::still-blocked result))
          (is (or (= [:value nil] result)
                  (and (= :error (first result)) (str/includes? (second result) "closed")))
              (pr-str result))))
      (finally (close-all all)))))

(deftest dial-to-a-closed-port-throws
  (let [listener (net/listen "127.0.0.1" 0)
        port (net/local-port listener)]
    (net/close! listener)
    (let [e (failure #(net/dial "127.0.0.1" port))]
      (is (some? e))
      (is (str/includes? (str (ex-message e)) "refused")))))

(deftest accept-throws-once-the-listener-is-closed
  (let [listener (net/listen "127.0.0.1" 0)
        acceptor (scope/future (err/try* [:value (net/accept listener)] (catch :all e [:error (ex-message e)])))]
    (net/close! listener)
    (let [result (wait/deref acceptor 2000 ::still-blocked)]
      (is (= :error (first result)) (pr-str result)))))

(deftest bencode-messages-cross-the-wire
  (let [[_ client server :as all] (pair)]
    (try
      (net/bencode-write! client {"id" "1" "op" "describe"})
      (is (= {"id" "1" "op" "describe"} (net/bencode-read! server 2000)))
      (net/bencode-write! server {"id" "1" "status" ["done"] "value" "héllo"})
      (is (= {"id" "1" "status" ["done"] "value" "héllo"} (net/bencode-read! client)))
      (finally (close-all all)))))

(deftest pipelined-bytes-stay-in-order
  (let [[_ client server :as all] (pair)]
    (try
      (net/write! client "d1:ai1ee5:hellotail")
      (is (= {"a" 1} (net/bencode-read! server 2000)))
      (is (= "hello" (net/bencode-read! server 2000)))
      (is (= "tail" (text/utf8-string (net/read! server 4096))) "raw read! sees bytes bencode left over")
      (net/close! client)
      (is (nil? (net/bencode-read! server 2000)) "clean EOF is nil")
      (finally (close-all all)))))

(deftest bencode-read-times-out-and-the-connection-stays-usable
  (let [[_ client server :as all] (pair)]
    (try
      (let [started (text/now-ms)
            e (failure #(net/bencode-read! server 100))
            elapsed (- (text/now-ms) started)]
        (is (= "bencode/read! timeout after 100ms" (ex-message e)))
        (is (nil? (:category (ex-data e))) "no category: nrepl-client classifies it as :transport-error")
        (is (<= 90 elapsed 1500) (str elapsed " ms")))
      (testing "a value partly read when the timeout fires is dropped, as natively"
        (net/write! client "d2:op")
        (is (some? (failure #(net/bencode-read! server 100))))
        (net/write! client "8:describei7e")
        (is (= "describe" (net/bencode-read! server 2000)))
        (is (= 7 (net/bencode-read! server 2000))))
      (testing "bytes that arrive after a timeout are read next"
        (is (some? (failure #(net/bencode-read! server 50))))
        (net/write! client "i5e")
        (is (= 5 (net/bencode-read! server 2000))))
      (finally (close-all all)))))

(deftest a-timed-out-read-does-not-hold-the-scope-open
  (let [[listener client server] (pair)
        s (scope/open)]
    (try
      (is (some? (failure #(net/bencode-read! server 50))))
      (finally
        (net/close! server)
        (let [started (text/now-ms)]
          (scope/close! s 3000)
          (is (< (- (text/now-ms) started) 2000))
          (is (zero? (scope/live s))))
        (close-all [client listener])))))

(deftest bencode-read-on-a-closed-connection-names-bencode
  (let [[_ client server :as all] (pair)]
    (try
      (let [reader (scope/future (err/try* [:value (net/bencode-read! server)]
                                           (catch :all e [:error (ex-message e)])))]
        (is (= ::pending (wait/deref reader 100 ::pending)))
        (net/close! server)
        (let [[kind message] (wait/deref reader 2000 [::still-blocked])]
          (is (= :error kind))
          (is (str/starts-with? (str message) "bencode/read!: ") message)))
      (finally (close-all all)))))

(defn- live-drains
  "Polls (scope/live s) until it is zero, at most bound-ms; true if it did."
  [s bound-ms]
  (let [until (+ (text/now-ms) bound-ms)]
    (loop []
      (cond (zero? (scope/live s)) true
            (> (text/now-ms) until) false
            :else (do (scope/sleep 20) (recur))))))

(deftest a-blocked-read-does-not-observe-scope-close
  ;; Pinned let-go behaviour: read! does not stop when its scope is closed;
  ;; close! waits for it until its timeout, and closing the connection ends it.
  (let [[listener client server] (pair)
        s (scope/open)
        reader (scope/future (err/try* [:value (net/read! server 16)] (catch :all e [:error])))]
    (try
      (scope/sleep 50)
      (let [started (text/now-ms)]
        (scope/close! s 300)
        (is (<= 250 (- (text/now-ms) started)) "close! waited for the blocked read")
        (is (= 1 (scope/live s)))
        (is (= ::pending (wait/deref reader 50 ::pending)) "the read is still blocked"))
      (net/close! server)
      (is (not= ::still-blocked (wait/deref reader 2000 ::still-blocked)))
      (is (live-drains s 2000))
      (finally (close-all [server client listener])))))

(deftest a-timed-out-read-holds-its-scope-until-the-connection-closes
  ;; Pinned let-go behaviour: the native read a timeout leaves pending is a
  ;; task of the scope current at the read, so close the connection after a
  ;; timed-out read.
  (let [[listener client server] (pair)
        s (scope/open)]
    (try
      (is (some? (failure #(net/bencode-read! server 50))))
      (let [started (text/now-ms)]
        (scope/close! s 300)
        (is (<= 250 (- (text/now-ms) started)) "close! waited for the pending read")
        (is (= 1 (scope/live s))))
      (net/close! server)
      (is (live-drains s 2000))
      (finally (close-all [server client listener])))))
