(ns conformance.json-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.json :as json]))

(deftest json-string-keys-default
  (is (= {"a" 1 "b" {"c" [1 2]}} (json/read "{\"a\":1,\"b\":{\"c\":[1,2]}}")))
  (is (= [true false nil "é"] (json/read "[true,false,null,\"\\u00e9\"]"))))

(deftest json-keywords-option
  (is (= {:a {:b [{:c 1}]}} (json/read "{\"a\":{\"b\":[{\"c\":1}]}}" :keywords? true)))
  (is (= {"a" 1} (json/read "{\"a\":1}" :keywords? false))))

(deftest json-big-int-exact
  (is (= 12345678901234567890N (json/read "12345678901234567890")))
  (is (= "12345678901234567890" (str (json/read "12345678901234567890")))))

(deftest json-whole-float
  ;; let-go reads a JSON number with no fractional part as an integer.
  (is (= 1 (json/read "1.0")))
  (is (integer? (json/read "1.0")))
  (is (= 1.5 (json/read "1.5"))))

(deftest json-writes-string-keys
  (is (= "{\"a\":1,\"b\":{\"c\":[1,2]}}" (json/write {"a" 1 "b" {"c" [1 2]}})))
  (is (= (json/write {:a 1 :b {:c [1 2]}}) (json/write {"a" 1 "b" {"c" [1 2]}}))))

(deftest json-writes-string-keys-verbatim
  ;; Callers write string-keyed maps directly (codex/transport no longer
  ;; keywordizes keys before writing), so string keys must reach the wire
  ;; exactly, at every depth.
  (doseq [[x expected] [[{"" 1} "{\"\":1}"]
                        [{"a b" 1} "{\"a b\":1}"]
                        [{"é" 1} "{\"é\":1}"]
                        [{"a/b" 1} "{\"a/b\":1}"]
                        [{"x" [{"y" nil}]} "{\"x\":[{\"y\":null}]}"]
                        [{"params" {"input" [{"text" "hi"}]}}
                         "{\"params\":{\"input\":[{\"text\":\"hi\"}]}}"]]]
    (is (= expected (json/write x)) (pr-str x))))

(deftest json-writes-scalars
  (is (= "null" (json/write nil)))
  (is (= "[1,2]" (json/write '(1 2))))
  (is (= "{\"k\":\"v\"}" (json/write {:k :v}))))

(deftest json-read-rejects-malformed-input
  (doseq [bad ["{bad" "" "[1,"]]
    (is (err/thrown-any? (json/read bad)) bad)))
