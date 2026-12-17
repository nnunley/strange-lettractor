(ns conformance.base64-portable-test
  "The portable base64 codec, run directly so it stays covered on dialects
   whose front selects a native one."
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.text :as text]
            [attractor.rt.impl.portable.text :as portable]))

(defn- unsigned [bs] (mapv #(bit-and % 255) bs))

(deftest base64-encode-matches-rfc4648-vectors
  (doseq [[plain encoded] [["" ""] ["f" "Zg=="] ["fo" "Zm8="] ["foo" "Zm9v"]
                           ["foob" "Zm9vYg=="] ["fooba" "Zm9vYmE="] ["foobar" "Zm9vYmFy"]]]
    (is (= encoded (portable/base64-encode (text/utf8-bytes plain))) plain)
    (is (= encoded (portable/base64-encode (text/utf8-bytes plain))) plain)))

(deftest base64-round-trips-non-ascii-text
  (is (= "aMOpbGxv" (portable/base64-encode (text/utf8-bytes "héllo"))))
  (is (= (vec (text/utf8-bytes "héllo")) (vec (portable/base64-decode "aMOpbGxv")))))

(deftest base64-decode-handles-high-bytes-and-padding
  (is (= [255] (unsigned (portable/base64-decode "/w=="))))
  (is (= [251 255 254] (unsigned (portable/base64-decode "+//+"))))
  (is (= [104 105] (unsigned (portable/base64-decode "aGk="))))
  (is (= [] (unsigned (portable/base64-decode "")))))

(deftest base64-decode-ignores-line-breaks
  (is (= [102 111 111 98 97 114] (unsigned (portable/base64-decode "Zm9v\r\nYmFy")))))

(deftest base64-decode-rejects-malformed-input
  (doseq [bad ["!!!!" "aGk" "aG k=" "=aGk" "a===" "aGk=aGk="]]
    (is (err/thrown-any? (portable/base64-decode bad)) bad)))
