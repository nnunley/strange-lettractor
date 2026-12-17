(ns conformance.text-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.text :as text]))

(defn- unsigned [bs] (mapv #(bit-and % 255) bs))

(deftest utf8-bytes-counts-bytes-not-chars
  (is (= 6 (count (text/utf8-bytes "héllo"))))
  (is (= [104 195 169 108 108 111] (unsigned (text/utf8-bytes "héllo")))))

(deftest utf8-bytes-passes-a-byte-array-through
  (let [bs (text/utf8-bytes "héllo")]
    (is (identical? bs (text/utf8-bytes bs)))))

(deftest base64-encode-matches-rfc4648-vectors
  (doseq [[plain encoded] [["" ""] ["f" "Zg=="] ["fo" "Zm8="] ["foo" "Zm9v"]
                           ["foob" "Zm9vYg=="] ["fooba" "Zm9vYmE="] ["foobar" "Zm9vYmFy"]]]
    (is (= encoded (text/base64-encode plain)) plain)
    (is (= encoded (text/base64-encode (text/utf8-bytes plain))) plain)))

(deftest base64-round-trips-non-ascii-text
  (is (= "aMOpbGxv" (text/base64-encode "héllo")))
  (is (= (vec (text/utf8-bytes "héllo")) (vec (text/base64-decode "aMOpbGxv")))))

(deftest base64-decode-handles-high-bytes-and-padding
  (is (= [255] (unsigned (text/base64-decode "/w=="))))
  (is (= [251 255 254] (unsigned (text/base64-decode "+//+"))))
  (is (= [104 105] (unsigned (text/base64-decode "aGk="))))
  (is (= [] (unsigned (text/base64-decode "")))))

(deftest base64-decode-ignores-line-breaks
  (is (= [102 111 111 98 97 114] (unsigned (text/base64-decode "Zm9v\r\nYmFy")))))

(deftest base64-decode-rejects-malformed-input
  (doseq [bad ["!!!!" "aGk" "aG k=" "=aGk" "a===" "aGk=aGk="]]
    (is (err/thrown-any? (text/base64-decode bad)) bad)))

(deftest sha256-of-abc
  (is (= "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
         (text/sha256-hex "abc"))))

(deftest sha256-hashes-the-utf8-bytes
  (is (= "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855" (text/sha256-hex "")))
  (is (= "3c48591d8d098a4538f5e013dfcf406e948eac4d3277b10bf614e295d6068179" (text/sha256-hex "héllo"))))

(deftest clocks-are-numeric-and-ordered
  (let [a (text/now-ms) b (text/now-ms)]
    (is (integer? a))
    (is (> a 1600000000000))
    (is (<= a b)))
  (let [a (text/nanotime) b (text/nanotime)]
    (is (integer? a))
    (is (<= a b))))

(deftest parses-imf-fixdate
  (is (= 784111777000 (text/parse-http-date "Sun, 06 Nov 1994 08:49:37 GMT")))
  (is (= 4070908800000 (text/parse-http-date "Thu, 01 Jan 2099 00:00:00 GMT")))
  (is (= 951782400000 (text/parse-http-date "Tue, 29 Feb 2000 00:00:00 GMT"))))

(deftest keeps-the-leap-second
  (is (= (+ 1483228799000 1000) (text/parse-http-date "Sat, 31 Dec 2016 23:59:60 GMT"))))

(deftest rejects-what-is-not-a-valid-imf-fixdate
  (doseq [bad ["not a date" "" "Mon, 29 Feb 2100 00:00:00 GMT" "Thu, 32 Jan 2099 00:00:00 GMT"
               "Thu, 01 Jan 2099 24:00:00 GMT" "Thu, 01 Xxx 2099 00:00:00 GMT"
               "Thu, 01 Jan 2099 12:00:60 GMT" "Thu, 01 Jan 2099 00:00:00 EST"
               "Sunday, 06-Nov-94 08:49:37 GMT" "Sun Nov  6 08:49:37 1994"]]
    (is (nil? (text/parse-http-date bad)) bad)))

(deftest utc-fields-and-utc-ms-are-inverse
  (is (= [1994 11 6 8 49 37] (text/epoch-ms->utc-fields 784111777000)))
  (is (= [2000 2 29 0 0 0] (text/epoch-ms->utc-fields 951782400000)))
  (is (= [1969 12 31 23 59 59] (text/epoch-ms->utc-fields -1000)))
  (is (= 784111777000 (apply text/utc-ms (text/epoch-ms->utc-fields 784111777000))))
  (is (nil? (text/utc-ms 2100 2 29 0 0 0))))

(deftest utf8-string-decodes-bytes
  (is (= "héllo" (text/utf8-string (text/utf8-bytes "héllo"))))
  (is (= "" (text/utf8-string (byte-array [])))))

(deftest utf8-string-round-trips-astral-characters
  (is (= "λ🙂" (text/utf8-string (text/utf8-bytes "λ🙂")))))
