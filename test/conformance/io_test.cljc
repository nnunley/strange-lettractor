(ns conformance.io-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.fs :as fs]
            [attractor.rt.io :as io]
            [attractor.rt.text :as text]))

(defn- unsigned [bs] (mapv #(bit-and % 255) bs))

(defn- scratch-file [label content]
  (let [dir (str (fs/temp-dir) "/rt-io-" label "-" (System/currentTimeMillis))
        path (str dir "/f")]
    (fs/mkdirs dir)
    (fs/spit path content)
    path))

(deftest read-bytes-returns-bytes-utf8
  (let [path (scratch-file "utf8" "héllo")
        stream (io/open path :read)]
    (try
      (let [chunk (io/read-bytes stream 4096)]
        (is (= 6 (count chunk)))
        (is (= [104 195 169 108 108 111] (unsigned chunk)))
        (is (= "héllo" (text/utf8-string chunk))))
      (is (nil? (io/read-bytes stream 4096)) "EOF of a non-growing file")
      (finally (io/close! stream)))))

(deftest read-bytes-splits-a-character-across-reads
  (let [path (scratch-file "split" "é")
        stream (io/open path :read)]
    (try
      (is (= [195] (unsigned (io/read-bytes stream 1))))
      (is (= [169] (unsigned (io/read-bytes stream 1))))
      (is (nil? (io/read-bytes stream 1)))
      (finally (io/close! stream)))))

(deftest write-flush-append-and-read-back
  (let [path (scratch-file "write" "")]
    (let [out (io/open path :write)]
      (io/write! out "hé")
      (io/write! out (text/utf8-bytes "llo\n"))
      (io/flush out)
      (io/close! out))
    (let [out (io/open path :append)]
      (io/write! out "x\n")
      (io/close! out))
    (is (= "héllo\nx\n" (fs/slurp path)))))

(deftest buffer-collects-bytes
  (let [buffer (io/byte-buffer)]
    (io/buffer-write! buffer (text/utf8-bytes "h"))
    (io/buffer-write! buffer (text/utf8-bytes "é"))
    (io/buffer-write! buffer (text/utf8-bytes ""))
    (is (= "hé" (io/buffer-string buffer)))))

(deftest buffer-joins-a-character-split-across-writes
  (let [bs (text/utf8-bytes "é") buffer (io/byte-buffer)]
    (io/buffer-write! buffer (byte-array [(first bs)]))
    (io/buffer-write! buffer (byte-array [(second bs)]))
    (is (= "é" (io/buffer-string buffer)))))

(deftest buffer-read-takes-exact-bytes
  (let [buffer (io/byte-buffer)]
    (io/buffer-write! buffer (text/utf8-bytes "hé\nx"))
    (is (= [104 195] (unsigned (io/buffer-read! buffer 2))))
    (is (= [] (unsigned (io/buffer-read! buffer 0))))
    (is (= [169 10 120] (unsigned (io/buffer-read! buffer 3))))
    (is (err/thrown-any? (io/buffer-read! buffer 1)) "fewer bytes than requested")))

(deftest url-encode-is-form-encoding
  (is (= "a+b%2F%C3%A9%3F%26%3D%2B" (io/url-encode "a b/é?&=+"))))

(deftest url-decode-is-form-decoding
  (is (= "a b/é x" (io/url-decode "a%20b%2F%C3%A9+x")))
  (is (= "a+b" (io/url-decode "a%2Bb"))))
